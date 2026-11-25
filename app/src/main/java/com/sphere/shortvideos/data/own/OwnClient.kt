package com.sphere.shortvideos.data.own

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.sphere.shortvideos.BuildConfig
import com.sphere.shortvideos.helper.EventData
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.isDebugMode
import com.sphere.shortvideos.logError
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume

internal class OwnEnvironment private constructor(
    val name: String,
    val baseUrl: HttpUrl,
    val packageName: String,
    val responseSecret: String,
) {
    companion object {
        private val TEST = OwnEnvironment(
            name = "TEST",
            baseUrl = "https://totest-vvcj-cms-api-test.playapp365.com/".toHttpUrl(),
            packageName = "com.drama.sphere.test",
            responseSecret = "6qpcutfLyunLdmpzYnjw4syj1DUubiqjkBjrZ5qVEcX5cxXhpR",
        )
        private val PRODUCTION = OwnEnvironment(
            name = "PRODUCTION",
            baseUrl = "https://dnbw.dramasphere.link/".toHttpUrl(),
            packageName = "com.drama.sphere",
            responseSecret = "IL844gwui1uTZd9VOeBCvyssZrLaUubp08KI9whOsTFFBlo0Rs",
        )

        fun forDebugMode(debugMode: Boolean) = if (debugMode) TEST else PRODUCTION
    }
}

internal data class OwnIdentity(val deviceId: String, val distinctId: String)

class OwnClient internal constructor(
    private val environment: OwnEnvironment,
    private val http: OkHttpClient,
    private val identity: () -> OwnIdentity,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val logsResponses: Boolean = false,
) {
    /** API1: Lists the available editions of self-owned dramas. */
    suspend fun editions(query: EditionListQuery = EditionListQuery()): OwnResult<OwnPage<DramaEdition>> {
        require(query.page >= 1 && query.pageSize in 1..300)
        val languages = csv(query.languages, 10)
        val url = route("api/sapp/pgra")
            .addQueryParameter("pexci", query.page.toString())
            .addQueryParameter("pres", query.pageSize.toString())
            .addQueryParameter("lveh", languages)
            .addQueryParameter("gidea", query.includeFirstEpisode.toString())
            .addQueryParameter("nlib", query.includeTags.toString())
        if (query.dramaCodes.isNotEmpty()) url.addQueryParameter("selec", csv(query.dramaCodes))
        return execute(request(url), editionPageType)
    }

    /** API2: Fetches one edition and its episodes. */
    suspend fun editionDetail(query: EditionDetailQuery): OwnResult<EditionDetail> {
        val url = route("api/sapp/gfly")
        when (val edition = query.edition) {
            is EditionLookup.ById -> {
                require(edition.editionId.isNotBlank())
                url.addQueryParameter("djoin", edition.editionId)
            }
            is EditionLookup.ByDrama -> {
                require(edition.dramaCode.isNotBlank())
                requireLanguage(edition.language)
                url.addQueryParameter("ssupe", edition.dramaCode)
                    .addQueryParameter("lveh", edition.language)
            }
        }
        url.addQueryParameter("gdef", query.includePlayback.toString())
        val timestamp = nowMillis()
        if (query.forceRestrictedEdition) {
            val token = "$timestamp${environment.packageName}".encodeUtf8().md5().hex().takeLast(7)
            url.addQueryParameter("fski", token)
        }
        val request = request(url, timestamp = timestamp)
        if (query.usePanglePlayer) request.header("X-Psky", "PANGLE")
        return execute(request, editionDetailType)
    }

    /** API7: Fetches the tag catalog and localized dimensions. */
    suspend fun tags(query: DramaTagsQuery = DramaTagsQuery()): OwnResult<DramaTags> {
        val url = route("api/tnegat/tspeec")
            .addQueryParameter("lphone", csv(query.languages, 10))
            .addQueryParameter("nlib", query.includeDimensions.toString())
        if (query.sources.isNotEmpty()) url.addQueryParameter("ssoftw", csv(query.sources))
        return execute(request(url), tagsType)
    }

    /** API13: Fetches a separate recommendation page per resource code. */
    suspend fun recommendations(query: RecommendationQuery): OwnResult<List<RecommendationGroup>> {
        requireLanguage(query.language)
        require(query.page >= 1 && query.pageSize >= 1)
        require(query.resourceCodes.size in 1..5 && query.resourceCodes.all { it.isNotBlank() })
        if (logsResponses) logError("OwnApi recommendations request=${gson.toJson(query)}")
        return execute(request(route("api/rcan/cpati/pgra"), body = query), recommendationsType)
    }

    /** API14: Lists the editions matching a tag within a dimension. */
    suspend fun taggedEditions(query: TaggedEditionsQuery): OwnResult<OwnPage<DramaEdition>> {
        requireLanguage(query.language)
        require(query.page >= 1 && query.pageSize in 1..300)
        require(query.dimensionCode.isNotBlank() && query.tagCode.isNotBlank())
        return execute(request(route("api/sapp/punive"), body = query), editionPageType)
    }

    private fun route(path: String) = environment.baseUrl.newBuilder().addPathSegments(path)

    private fun request(url: HttpUrl.Builder, body: Any? = null, timestamp: Long = nowMillis()): Request.Builder {
        val ids = identity()
        return Request.Builder()
            .url(url.build())
            .header("X-Acig-Vstri", BuildConfig.VERSION_NAME)
            .header("X-Ppro", environment.packageName)
            .header("X-Drepea-Ilie", ids.deviceId)
            .header("X-Dessay-Ilie", ids.distinctId)
            .header("X-Rdiamo-Ilie", UUID.randomUUID().toString())
            .header("X-Drepea-Tlock", "ANDROID")
            .header("X-Cresi-Vstri", "V2")
            .header("X-Twest", timestamp.toString())
            .apply { if (body != null) post(gson.toJson(body).toRequestBody(jsonMediaType)) }
    }

    private suspend fun <T : Any> execute(
        request: Request.Builder,
        type: TypeToken<T>,
    ): OwnResult<T> = suspendCancellableCoroutine { continuation ->
        val httpRequest = request.build()
        val path = httpRequest.url.encodedPath
        val call = http.newCall(httpRequest)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (logsResponses && !call.isCanceled()) logFailure(path, e)
                continuation.resume(OwnResult.Failure(OwnResult.Kind.NETWORK, cause = e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (logsResponses) {
                            logError("OwnApi ${environment.name} ${httpRequest.method} $path HTTP ${it.code}")
                        }
                        if (it.isSuccessful) {
                            val onDecoded: ((String) -> Unit)? =
                                if (logsResponses) ({ json -> logBody(path, "decoded", json) }) else null
                            OwnResponse.decode(
                                it.body?.string().orEmpty(),
                                it.header(OwnResponse.KEY_HEADER),
                                environment.responseSecret,
                                type,
                                onDecoded,
                            )
                        } else {
                            if (logsResponses) {
                                try {
                                    logBody(path, "HTTP error", it.peekBody(MAX_LOG_CHARS.toLong()).string())
                                } catch (error: IOException) {
                                    logFailure(path, error)
                                }
                            }
                            OwnResult.Failure(OwnResult.Kind.HTTP, code = it.code)
                        }
                    }
                } catch (error: IOException) {
                    OwnResult.Failure(OwnResult.Kind.NETWORK, cause = error)
                }
                if (logsResponses && result is OwnResult.Failure && !call.isCanceled()) {
                    logError("OwnApi $path failure=${result.kind} code=${result.code}")
                    result.cause?.let { logFailure(path, it) }
                }
                continuation.resume(result)
            }
        })
    }

    private fun logBody(path: String, stage: String, body: String) {
        val preview = body.take(MAX_LOG_CHARS)
        val truncated = if (preview.length < body.length) " (truncated)" else ""
        logError("OwnApi $path $stage chars=${body.length}$truncated")
        preview.chunked(LOG_CHUNK_CHARS).forEachIndexed { index, chunk ->
            logError("OwnApi $path $stage part=${index + 1} $chunk")
        }
    }

    private fun logFailure(path: String, error: Throwable) {
        logError("OwnApi $path ${error.javaClass.simpleName}: ${error.message}")
    }

    private fun requireLanguage(language: String) {
        require(language.isNotBlank() && ',' !in language) { "Expected one language code" }
    }

    private fun csv(values: List<String>, maxSize: Int = Int.MAX_VALUE): String {
        require(values.size in 1..maxSize && values.all { it.isNotBlank() && ',' !in it })
        return values.joinToString(",")
    }

    companion object {
        private const val MAX_LOG_CHARS = 12_000
        private const val LOG_CHUNK_CHARS = 900
        private val gson = Gson()
        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
        private val editionPageType = object : TypeToken<OwnPage<DramaEdition>>() {}
        private val editionDetailType = TypeToken.get(EditionDetail::class.java)
        private val tagsType = TypeToken.get(DramaTags::class.java)
        private val recommendationsType = object : TypeToken<List<RecommendationGroup>>() {}

        val shared: OwnClient by lazy {
            val useTestEnvironment = isDebugMode
            OwnClient(
                environment = OwnEnvironment.forDebugMode(useTestEnvironment),
                http = OkHttpClient.Builder().followRedirects(false).build(),
                identity = { OwnIdentity(MMKVRepository.androidIdStr, EventData.distinctId) },
                logsResponses = useTestEnvironment,
            )
        }
    }
}
