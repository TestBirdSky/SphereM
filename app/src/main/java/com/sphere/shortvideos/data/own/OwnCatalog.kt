package com.sphere.shortvideos.data.own

import android.content.res.Resources
import com.sphere.shortvideos.BuildConfig
import com.sphere.shortvideos.logError
import java.util.Locale

data class OwnDramaCard(
    val id: String,
    val byEdition: Boolean,
    val title: String,
    val cover: String?,
    val episodeCount: Int?,
    val category: String? = null,
    val firstEpisodeStreams: List<EpisodeStream> = emptyList(),
    val description: String? = null,
) {
    val lookup: EditionLookup
        get() = if (byEdition) EditionLookup.ById(id) else EditionLookup.ByDrama(id, OwnCatalog.LANGUAGE)
}

data class OwnTag(val dimension: String, val code: String, val title: String)

data class OwnCatalogPage(val cards: List<OwnDramaCard>, val nextPage: Int?)

object OwnCatalog {
    /** 设备语言优先。印尼语旧代码 `in` 归到 `id`，读不到语言时再用 `en`。 */
    val LANGUAGE: String
        get() = languageOf(Resources.getSystem().configuration.locales[0])

    internal fun languageOf(locale: Locale): String {
        return when (val language = locale.language.trim().lowercase(Locale.ROOT)) {
            "in" -> "id"
            "" -> "en"
            else -> language
        }
    }

    private const val PAGE_SIZE = 20

    private val client get() = OwnClient.shared

    suspend fun banner(): OwnCatalogPage? = recommendations("H_BANNER", 1, false)

    suspend fun forYou(page: Int): OwnCatalogPage? {
        var requestedPage = page
        while (true) {
            val result = recommendations("ForYou", requestedPage, true) ?: return null
            if (result.cards.isNotEmpty() || result.nextPage == null) return result
            requestedPage = result.nextPage
        }
    }

    suspend fun browse(tag: OwnTag?, page: Int): OwnCatalogPage? {
        val response = if (tag == null) {
            client.editions(EditionListQuery(languages = listOf(LANGUAGE), page = page, pageSize = PAGE_SIZE))
        } else {
            client.taggedEditions(TaggedEditionsQuery(LANGUAGE, tag.dimension, tag.code, page, PAGE_SIZE))
        }
        return response.pageOf(page, ::editionCard)
    }

    suspend fun tags(): List<OwnTag>? {
        val response = client.tags(
            DramaTagsQuery(languages = listOf(LANGUAGE), includeDimensions = true, sources = listOf("SELF_OWNED")),
        )
        if (response !is OwnResult.Success) return null
        val data = response.data ?: return emptyList()
        val order = data.orderedTagCodes.withIndex().associate { (index, code) -> code to index }
        return data.languages.filter { it.language == LANGUAGE }.flatMap { it.dimensions }.flatMap { dimension ->
            val dimensionCode = dimension.code?.takeIf(String::isNotBlank) ?: return@flatMap emptyList()
            dimension.tags.mapNotNull { tag ->
                val code = tag.code?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val title = tag.name?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                OwnTag(dimensionCode, code, title)
            }
        }.distinct().sortedBy { order[it.code] ?: Int.MAX_VALUE }
    }

    suspend fun detail(lookup: EditionLookup): EditionDetail? =
        (client.editionDetail(EditionDetailQuery(lookup, includePlayback = true)) as? OwnResult.Success)?.data

    private suspend fun recommendations(code: String, page: Int, playback: Boolean): OwnCatalogPage? {
        val response = client.recommendations(
            RecommendationQuery(
                LANGUAGE, listOf(code), page, PAGE_SIZE,
                includeFirstEpisode = playback, includeTags = !playback,
            )
        )
        if (response !is OwnResult.Success) return null
        val group = response.data?.firstOrNull { it.resourceCode == code }
        val result = OwnResult.Success(group?.page, null).pageOf(page) { item ->
            val id = item.dramaCode?.takeIf(String::isNotBlank) ?: return@pageOf null
            OwnDramaCard(
                id = id,
                byEdition = false,
                title = item.title?.takeIf(String::isNotBlank) ?: item.recommendationText.orEmpty(),
                cover = item.posterUrl,
                episodeCount = item.episodeCount,
                category = item.dimensions.firstOrNull()?.tags?.firstOrNull()?.name,
                firstEpisodeStreams = item.firstEpisodeStreams,
                description = item.synopsis,
            )
        }
        if (BuildConfig.DEBUG) {
            logError("OWN $code page=$page groupFound=${group != null} " +
                "received=${group?.page?.items.orEmpty().size} accepted=${result?.cards.orEmpty().size}")
        }
        return result
    }

    private fun editionCard(item: DramaEdition): OwnDramaCard? {
        val dramaCode = item.dramaCode?.takeIf(String::isNotBlank)
        val id = dramaCode ?: item.editionId?.takeIf(String::isNotBlank) ?: return null
        return OwnDramaCard(
            id = id,
            byEdition = dramaCode == null,
            title = item.title.orEmpty(),
            cover = item.coverUrl,
            episodeCount = item.episodeCount,
            description = item.synopsis,
        )
    }

    private fun <T> OwnResult<OwnPage<T>>.pageOf(
        requestedPage: Int,
        map: (T) -> OwnDramaCard?,
    ): OwnCatalogPage? {
        if (this !is OwnResult.Success) return null
        val page = data ?: return OwnCatalogPage(emptyList(), null)
        val pageSize = page.pageSize?.takeIf { it > 0 } ?: PAGE_SIZE
        val hasMore = page.items.isNotEmpty() && when {
            page.totalPages != null -> requestedPage < page.totalPages
            page.totalItems != null -> requestedPage.toLong() * pageSize < page.totalItems
            else -> page.items.size >= pageSize
        }
        return OwnCatalogPage(
            page.items.mapNotNull(map).distinctBy { it.lookup },
            (requestedPage + 1).takeIf { hasMore },
        )
    }
}
