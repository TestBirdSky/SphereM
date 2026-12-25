package com.sphere.shortvideos.data.own

import androidx.room.withTransaction
import com.google.gson.annotations.SerializedName
import com.sphere.shortvideos.database
import com.sphere.shortvideos.database.DramaCollectEntity
import com.sphere.shortvideos.database.DramaHistoryEntity
import com.sphere.shortvideos.fromJson
import com.sphere.shortvideos.toJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

internal data class OwnSavedDrama(
    @SerializedName("title") val title: String,
    @SerializedName("cover") val cover: String?,
    @SerializedName("total") val total: Int?,
    @SerializedName("edition") val byEdition: Boolean,
) {
    companion object {
        fun read(json: String): OwnSavedDrama? = runCatching { json.fromJson<OwnSavedDrama>() }.getOrNull()
    }
}

internal object OwnLibrary {
    internal data class LatestProgress(
        val episode: Int,
        val progressSec: Int,
        val durationSec: Int,
        val updatedAtMs: Long,
    )

    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val latestMemoryProgress = ConcurrentHashMap<String, LatestProgress>()

    fun latestProgress(dramaId: String): LatestProgress? = latestMemoryProgress[dramaId]

    fun lookup(id: String, json: String): EditionLookup =
        if (OwnSavedDrama.read(json)?.byEdition == true) EditionLookup.ById(id)
        else EditionLookup.ByDrama(id, OwnCatalog.LANGUAGE)

    fun cover(json: String): String? = OwnSavedDrama.read(json)?.cover

    suspend fun isCollected(card: OwnDramaCard): Boolean =
        database.collectDao().getItemById(card.id, isPangle = false) != null

    suspend fun toggleCollection(card: OwnDramaCard): Boolean = database.withTransaction {
        val dao = database.collectDao()
        val existing = dao.getItemById(card.id, isPangle = false)
        if (existing != null) {
            dao.delete(existing)
            false
        } else {
            dao.upsert(DramaCollectEntity(card.metadata(), card.id, isPangle = false))
            true
        }
    }

    suspend fun history(card: OwnDramaCard): DramaHistoryEntity? =
        database.historyDao().getItemById(card.id, isPangle = false)

    fun saveProgress(card: OwnDramaCard, episode: Int, position: Long, duration: Long) {
        if (duration <= 0) return
        val seconds = (position / 1000).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val totalSeconds = (duration / 1000).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val clampedSeconds = seconds.coerceAtMost(totalSeconds)
        latestMemoryProgress[card.id] = LatestProgress(
            episode = episode,
            progressSec = clampedSeconds,
            durationSec = totalSeconds,
            updatedAtMs = System.currentTimeMillis(),
        )
        writes.launch {
            database.withTransaction {
                val dao = database.historyDao()
                val existing = dao.getItemById(card.id, isPangle = false)
                dao.upsert(DramaHistoryEntity(
                    dataJson = card.metadata(),
                    dramaId = card.id,
                    currentIndex = episode,
                    currentProgress = clampedSeconds,
                    maxProgress = totalSeconds,
                    isPangle = false,
                    uid = existing?.uid ?: 0L,
                ))
            }
        }
    }

    private fun OwnDramaCard.metadata() =
        OwnSavedDrama(title, cover, episodeCount, byEdition).toJson()
}
