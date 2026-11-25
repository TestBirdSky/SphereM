package com.sphere.shortvideos.data.own

import com.google.gson.annotations.SerializedName

data class EditionListQuery(
    val languages: List<String> = listOf("en"),
    val page: Int = 1,
    val pageSize: Int = 300,
    val dramaCodes: List<String> = emptyList(),
    val includeFirstEpisode: Boolean = false,
    val includeTags: Boolean = false,
)

sealed interface EditionLookup {
    data class ById(val editionId: String) : EditionLookup
    data class ByDrama(val dramaCode: String, val language: String) : EditionLookup
}

data class EditionDetailQuery(
    val edition: EditionLookup,
    val includePlayback: Boolean = false,
    val usePanglePlayer: Boolean = false,
    val forceRestrictedEdition: Boolean = false,
)

data class DramaTagsQuery(
    val languages: List<String> = listOf("en"),
    val includeDimensions: Boolean = false,
    val sources: List<String> = emptyList(),
)

data class RecommendationQuery(
    @SerializedName("lveh") val language: String,
    @SerializedName("moven") val resourceCodes: List<String>,
    @SerializedName("pexci") val page: Int = 1,
    @SerializedName("pres") val pageSize: Int = 20,
    @SerializedName("gidea") val includeFirstEpisode: Boolean = false,
    @SerializedName("nlib") val includeTags: Boolean = false,
)

data class TaggedEditionsQuery(
    @SerializedName("lveh") val language: String,
    @SerializedName("ttime") val dimensionCode: String,
    @SerializedName("tlip") val tagCode: String,
    @SerializedName("pexci") val page: Int = 1,
    @SerializedName("pres") val pageSize: Int = 20,
    @SerializedName("gidea") val includeFirstEpisode: Boolean = false,
    @SerializedName("nlib") val includeTags: Boolean = false,
)

sealed interface OwnResult<out T> {
    data class Success<T>(val data: T?, val message: String?) : OwnResult<T>
    data class Failure(
        val kind: Kind,
        val code: Int? = null,
        val message: String? = null,
        val cause: Exception? = null,
    ) : OwnResult<Nothing>

    enum class Kind { NETWORK, HTTP, DECRYPTION, PARSING, API }
}

data class OwnPage<T>(
    @SerializedName("laspe") val items: List<T> = emptyList(),
    @SerializedName("tvehic") val totalItems: Int? = null,
    @SerializedName("tlong") val totalPages: Int? = null,
    @SerializedName("pexci") val page: Int? = null,
    @SerializedName("pres") val pageSize: Int? = null,
)

data class DramaEdition(
    @SerializedName("djoin") val editionId: String? = null,
    @SerializedName("ssupe") val dramaCode: String? = null,
    @SerializedName("lveh") val language: String? = null,
    @SerializedName("ssoftw") val source: String? = null,
    @SerializedName("rread") val rating: String? = null,
    @SerializedName("sweig") val status: String? = null,
    @SerializedName("scopy") val flags: List<String> = emptyList(),
    @SerializedName("nmud") val title: String? = null,
    @SerializedName("evalu") val episodeCount: Int? = null,
    @SerializedName("dswim") val synopsis: String? = null,
    @SerializedName("pshe") val coverUrl: String? = null,
    @SerializedName("Ewalk") val coverExpiresAtMillis: Long? = null,
    @SerializedName("cinst") val createdAtMillis: Long? = null,
    @SerializedName("eroll") val firstEpisodeId: String? = null,
    @SerializedName("fbank") val firstEpisodeStreams: List<EpisodeStream> = emptyList(),
    @SerializedName("skne") val tags: List<LocalizedDramaTags> = emptyList(),
)

data class EditionDetail(
    @SerializedName("bday") val edition: DramaEdition? = null,
    @SerializedName("esto") val episodes: List<DramaEpisode> = emptyList(),
)

data class DramaEpisode(
    @SerializedName("djoin") val editionId: String? = null,
    @SerializedName("vbene") val videoId: String? = null,
    @SerializedName("efact") val episodeId: String? = null,
    @SerializedName("edrag") val number: Int? = null,
    @SerializedName("psha") val streams: List<EpisodeStream> = emptyList(),
)

data class EpisodeStream(
    @SerializedName("Femplo") val fileId: String? = null,
    @SerializedName("Fcro") val format: String? = null,
    @SerializedName("Cbeg") val codec: String? = null,
    @SerializedName("Dlun") val resolution: String? = null,
    @SerializedName("Mplat") val primaryUrl: String? = null,
    @SerializedName("Bmusi") val backupUrl: String? = null,
    @SerializedName("Benter") val bitrate: Int? = null,
    @SerializedName("Wclas") val width: Int? = null,
    @SerializedName("Hshift") val height: Int? = null,
    @SerializedName("Pskirt") val playAuth: String? = null,
    @SerializedName("Dislan") val durationSeconds: Double? = null,
    @SerializedName("Ewalk") val expiresAtMillis: Long? = null,
)

data class DramaTags(
    @SerializedName("gwor") val orderedTagCodes: List<String> = emptyList(),
    @SerializedName("skne") val languages: List<LocalizedDramaTags> = emptyList(),
)

data class LocalizedDramaTags(
    @SerializedName("lveh") val language: String? = null,
    @SerializedName("tburn") val dimensions: List<DramaTagDimension> = emptyList(),
)

data class DramaTagDimension(
    @SerializedName("cnov") val code: String? = null,
    @SerializedName("nmud") val name: String? = null,
    @SerializedName("srub") val sortOrder: Int? = null,
    @SerializedName("sscore") val recommendationSortOrder: Int? = null,
    @SerializedName("tfigur") val tags: List<DramaTag> = emptyList(),
)

data class DramaTag(
    @SerializedName("vluck") val code: String? = null,
    @SerializedName("nmud") val name: String? = null,
    @SerializedName("srub") val sortOrder: Int? = null,
    @SerializedName("sscore") val recommendationSortOrder: Int? = null,
)

data class RecommendationGroup(
    @SerializedName("mvill") val resourceCode: String? = null,
    @SerializedName("sinco") val sortType: String? = null,
    @SerializedName("mobl") val configurationJson: String? = null,
    @SerializedName("ccoll") val page: OwnPage<RecommendedDrama>? = null,
)

data class RecommendedDrama(
    @SerializedName("lveh") val language: String? = null,
    @SerializedName("rbread") val dramaCode: String? = null,
    @SerializedName("rstuff") val contentType: String? = null,
    @SerializedName("rreadr") val recommendationText: String? = null,
    @SerializedName("pbei") val posterUrl: String? = null,
    @SerializedName("snews") val sortOrder: Int? = null,
    @SerializedName("tbrus") val badges: List<String> = emptyList(),
    @SerializedName("eclai") val extension: RecommendationExtension? = null,
    @SerializedName("ssoftw") val source: String? = null,
    @SerializedName("rread") val rating: String? = null,
    @SerializedName("nmud") val title: String? = null,
    @SerializedName("evalu") val episodeCount: Int? = null,
    @SerializedName("dswim") val synopsis: String? = null,
    @SerializedName("eroll") val firstEpisodeId: String? = null,
    @SerializedName("fbank") val firstEpisodeStreams: List<EpisodeStream> = emptyList(),
    @SerializedName("tburn") val dimensions: List<DramaTagDimension> = emptyList(),
)

data class RecommendationExtension(
    @SerializedName("ssky") val platform: String? = null,
)
