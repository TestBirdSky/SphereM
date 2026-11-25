package com.sphere.shortvideos.data.own

import com.google.gson.JsonParser
import com.sphere.shortvideos.BuildConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class OwnClientTest {
    @Test
    fun selectsMatchingHostPackageAndResponseKey() = runBlocking {
        val test = client(OwnEnvironment.forDebugMode(true)) { request ->
            assertEquals("totest-vvcj-cms-api-test.playapp365.com", request.url.host)
            assertEquals("com.drama.sphere.test", request.header("X-Ppro"))
            response(request, TEST_FIXTURE)
        }
        val production = client(OwnEnvironment.forDebugMode(false)) { request ->
            assertEquals("dnbw.dramasphere.link", request.url.host)
            assertEquals("com.drama.sphere", request.header("X-Ppro"))
            response(request, PRODUCTION_FIXTURE)
        }
        for (service in listOf(test, production)) {
            val result = service.editions() as OwnResult.Success
            assertEquals("\u6210\u529f", result.message)
            val page = requireNotNull(result.data)
            assertEquals("90001", page.items.single().dramaCode)
            assertEquals(3, page.totalItems)
            assertEquals(2, page.totalPages)
        }
    }

    @Test
    fun mapsGetRequestsAndKeepsRequestIdsSeparate() = runBlocking {
        val requests = mutableListOf<Request>()
        val service = client { request ->
            requests += request
            val payload = when (request.url.encodedPath) {
                "/api/sapp/pgra" -> """{"laspe":"","tvehic":"","tlong":0}"""
                "/api/sapp/gfly" -> """{"bday":[],"esto":[null,{"efact":"ep1","psha":[{"Dislan":60.5}]}]}"""
                "/api/tnegat/tspeec" -> """{"gwor":["T1"],"skne":[{"lveh":"en","tburn":[{"cnov":"PLOT","tfigur":null}]}]}"""
                else -> error("Unexpected route")
            }
            response(request, encrypted("""{"sshelt":1,"dlay":$payload}"""))
        }
        val editions = service.editions(EditionListQuery(
            languages = listOf("en", "ja"), page = 2, pageSize = 25, dramaCodes = listOf("1", "2"),
            includeFirstEpisode = true, includeTags = true,
        )) as OwnResult.Success
        val detail = service.editionDetail(EditionDetailQuery(
            EditionLookup.ByDrama("90001", "en"), includePlayback = true, usePanglePlayer = true,
            forceRestrictedEdition = true,
        )) as OwnResult.Success
        service.editionDetail(EditionDetailQuery(EditionLookup.ById("edition-1")))
        val tags = service.tags(DramaTagsQuery(
            languages = listOf("en", "ja"), includeDimensions = true, sources = listOf("SELF_OWNED", "PANGLE"),
        )) as OwnResult.Success

        assertTrue(requireNotNull(editions.data).items.isEmpty())
        assertNull(editions.data.totalItems)
        assertNull(requireNotNull(detail.data).edition)
        assertEquals(60.5, detail.data.episodes.single().streams.single().durationSeconds)
        assertEquals(listOf("T1"), tags.data?.orderedTagCodes)
        assertTrue(requireNotNull(tags.data).languages.single().dimensions.single().tags.isEmpty())

        val (list, byDrama, byId, tagCatalog) = requests
        assertRequest(list, "GET", "/api/sapp/pgra", mapOf(
            "pexci" to "2", "pres" to "25", "lveh" to "en,ja", "selec" to "1,2",
            "gidea" to "true", "nlib" to "true",
        ))
        assertRequest(byDrama, "GET", "/api/sapp/gfly", mapOf(
            "ssupe" to "90001", "lveh" to "en", "gdef" to "true", "fski" to "df5f927",
        ))
        assertEquals("PANGLE", byDrama.header("X-Psky"))
        assertRequest(byId, "GET", "/api/sapp/gfly", mapOf("djoin" to "edition-1", "gdef" to "false"))
        assertNull(byId.header("X-Psky"))
        assertRequest(tagCatalog, "GET", "/api/tnegat/tspeec", mapOf(
            "lphone" to "en,ja", "nlib" to "true", "ssoftw" to "SELF_OWNED,PANGLE",
        ))
        assertEquals(4, requests.map { UUID.fromString(it.header("X-Rdiamo-Ilie")) }.toSet().size)
    }

    @Test
    fun mapsPostBodiesAndParsesEachResourcePage() = runBlocking {
        val requests = mutableListOf<Request>()
        val service = client { request ->
            requests += request
            if (request.url.encodedPath == "/api/rcan/cpati/pgra") {
                response(request, encrypted("""
                    {"sshelt":1,"dlay":[
                      {"mvill":"HOME_BANNER","ccoll":[]},
                      {"mvill":"HOME_RECOMMEND","ccoll":{"laspe":[{"rbread":"90001","eroll":100001,
                       "eclai":{"ssky":"SELF_OWNED"},"fbank":null}],"tvehic":12,"tlong":3}}]}
                """.trimIndent()))
            } else {
                response(request, TEST_FIXTURE)
            }
        }
        val groups = service.recommendations(RecommendationQuery(
            language = "en", resourceCodes = listOf("HOME_RECOMMEND", "HOME_BANNER"),
            page = 2, pageSize = 4, includeFirstEpisode = true,
        )) as OwnResult.Success
        val tagged = service.taggedEditions(TaggedEditionsQuery(
            language = "en", dimensionCode = "PLOT", tagCode = "PL_OTHER", includeTags = true,
        )) as OwnResult.Success

        val byCode = requireNotNull(groups.data).associateBy { it.resourceCode }
        assertNull(byCode.getValue("HOME_BANNER").page)
        val page = requireNotNull(byCode.getValue("HOME_RECOMMEND").page)
        assertEquals(12, page.totalItems)
        assertEquals(3, page.totalPages)
        assertEquals("100001", page.items.single().firstEpisodeId)
        assertEquals("SELF_OWNED", page.items.single().extension?.platform)
        assertTrue(page.items.single().firstEpisodeStreams.isEmpty())
        assertEquals("90001", tagged.data?.items?.single()?.dramaCode)

        assertRequest(requests[0], "POST", "/api/rcan/cpati/pgra")
        assertBody(requests[0], """
            {"lveh":"en","moven":["HOME_RECOMMEND","HOME_BANNER"],"nlib":false,"gidea":true,"pexci":2,"pres":4}
        """.trimIndent())
        assertRequest(requests[1], "POST", "/api/sapp/punive")
        assertBody(requests[1], """
            {"lveh":"en","ttime":"PLOT","tlip":"PL_OTHER","nlib":true,"gidea":false,"pexci":1,"pres":20}
        """.trimIndent())
    }

    @Test
    fun distinguishesHttpNetworkDecryptionParsingAndApiFailures() = runBlocking {
        val http = client { response(it, "error", code = 403, key = null) }.editions()
        val network = client { throw IOException("offline") }.editions()
        val decryption = client { response(it, TEST_FIXTURE, key = null) }.editions()
        val parsing = client { response(it, encrypted("""{"sshelt":1,"dlay":{"laspe":{}}}""")) }.editions()
        val api = client { response(it, encrypted("""{"sshelt":27,"maccou":"unavailable","dlay":[]}""")) }.editions()

        assertEquals(OwnResult.Failure(OwnResult.Kind.HTTP, 403), http)
        assertEquals(OwnResult.Kind.NETWORK, (network as OwnResult.Failure).kind)
        assertEquals(OwnResult.Kind.DECRYPTION, (decryption as OwnResult.Failure).kind)
        assertEquals(OwnResult.Kind.PARSING, (parsing as OwnResult.Failure).kind)
        assertEquals(OwnResult.Failure(OwnResult.Kind.API, 27, "unavailable"), api)
    }

    private fun assertRequest(request: Request, method: String, path: String, query: Map<String, String> = emptyMap()) {
        assertEquals(method, request.method)
        assertEquals(path, request.url.encodedPath)
        assertEquals(query, request.url.queryParameterNames.associateWith(request.url::queryParameter))
        assertEquals(BuildConfig.VERSION_NAME, request.header("X-Acig-Vstri"))
        assertEquals("com.drama.sphere.test", request.header("X-Ppro"))
        assertEquals("device-id", request.header("X-Drepea-Ilie"))
        assertEquals("analytics-id", request.header("X-Dessay-Ilie"))
        assertEquals("ANDROID", request.header("X-Drepea-Tlock"))
        assertEquals("V2", request.header("X-Cresi-Vstri"))
        assertEquals("1745586421223", request.header("X-Twest"))
        assertFalse("X-Scold" in request.headers.names())
    }

    private fun assertBody(request: Request, expected: String) {
        val body = requireNotNull(request.body)
        assertEquals("application/json; charset=utf-8", body.contentType().toString())
        val actual = Buffer().apply { body.writeTo(this) }.readUtf8()
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(actual))
    }

    private fun client(
        environment: OwnEnvironment = OwnEnvironment.forDebugMode(true),
        intercept: (Request) -> Response,
    ) = OwnClient(
        environment,
        OkHttpClient.Builder().addInterceptor { intercept(it.request()) }.build(),
        identity = { OwnIdentity("device-id", "analytics-id") },
        nowMillis = { 1745586421223L },
    )

    private fun response(request: Request, body: String, code: Int = 200, key: String? = "fixture-nonce") =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("Fixture").body(body.toResponseBody())
            .apply { key?.let { header("X-Epres-Kpriva", it) } }.build()

    private fun encrypted(json: String): String {
        val bytes = json.toByteArray()
        val mask = intArrayOf(135, 13, 48, 45, 0, 0, 0, 0)
        return ByteArray(bytes.size) { (bytes[it].toInt() xor mask[it % mask.size]).toByte() }
            .toByteString().base64()
    }

    private companion object {
        // Fixed fixtures generated independently for the test and production secrets.
        const val TEST_FIXTURE =
            "/C9DXmhlbHSlNwEBIm1hY+RiRQ86Ilx1sT8BHVx1NTK+axIBImRsYf4vClYibGFz92gSF1t7InP0eEBIIjoiObc9ABwifV0spXlGSGhpYyK9PhwPdGxvbuAvCh99fQ=="
        const val PRODUCTION_FIXTURE =
            "hQW5IWhlbHTcHft+Im1hY51Iv3A6Ilx1yBX7Ylx1NTLHQeh+ImRsYYcF8CkibGFzjkLoaFt7InONUro3IjoiOc4X+mMifV0s3FO8N2hpYyLEFOZwdGxvbpkF8GB9fQ=="
    }
}
