package com.sphere.shortvideos.playback

import com.google.gson.annotations.SerializedName
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnLibrary
import com.sphere.shortvideos.database
import com.sphere.shortvideos.database.DramaHistoryEntity
import com.sphere.shortvideos.fromJson
import com.sphere.shortvideos.helper.mmkv.mmkvIns
import com.sphere.shortvideos.toJson

/**
 * 自有剧 For You 选剧排序 + 起播集数决策 + 3 秒已看记录：
 * - 优先展示未看过的剧（既不在观看历史表，也未在 For You 播放满 3 秒）；
 * - 已看过的剧排在后面（按最近观看时间由远及近），且按规则 A 续播：
 *   当前集进度 < 85% 续播该集；>= 85% 则从下一集起播；
 * - For You 3 秒记录单独保存在 MMKV，不污染「观看历史」页面。
 */
object ForYouWatchHelper {

    data class StartPoint(
        val episode: Int,
        val positionSec: Int,
    )

    private data class ForYouSeenRecord(
        @SerializedName("ep") val episode: Int = 1,
        @SerializedName("pos") val progressSec: Int = 0,
        @SerializedName("max") val durationSec: Int = 0,
        @SerializedName("ts") val updatedAtMs: Long = 0L,
    )

    private const val COMPLETE_ADVANCE_RATIO = 0.85f
    private const val KEY_SEEN_IDS_OWN = "for_you_seen_ids_own"
    private const val KEY_RECORD_PREFIX_OWN = "for_you_rec_o_"

    /**
     * 自有剧 For You 剧单重排：未看过的优先，已看过的沉底（越久未看越靠前）。
     */
    suspend fun prioritizeOwn(list: List<OwnDramaCard>): List<OwnDramaCard> {
        if (list.size <= 1) return list
        val watchedTimes = loadWatchedTimeMap()
        if (watchedTimes.isEmpty()) return list
        return sortByUnwatchedFirst(list, watchedTimes) { it.id }
    }

    /**
     * 判断给定自有剧列表是否全部已被看过（用于首刷分页自动多拉一页新剧）。
     */
    suspend fun areAllOwnWatched(list: List<OwnDramaCard>): Boolean {
        if (list.isEmpty()) return false
        val watchedTimes = loadWatchedTimeMap()
        return list.all { watchedTimes.containsKey(it.id) }
    }

    /**
     * 计算自有剧在 For You 中的起播集与续播秒数（规则 A）。
     * 合并内存最新详情进度、Room 历史表与 For You 3 秒记录，避免详情页返回时的异步写库竞态。
     */
    suspend fun resolveOwnStart(dramaId: String, totalEpisodes: Int?): StartPoint {
        val mem = OwnLibrary.latestProgress(dramaId)
        val dbHistory = database.historyDao().getItemById(dramaId, isPangle = false)
        val effectiveHistory = if (mem != null && (dbHistory == null || mem.updatedAtMs >= dbHistory.lastWatchTime)) {
            DramaHistoryEntity(
                dataJson = dbHistory?.dataJson.orEmpty(),
                dramaId = dramaId,
                currentIndex = mem.episode,
                currentProgress = mem.progressSec,
                maxProgress = mem.durationSec,
                lastWatchTime = mem.updatedAtMs,
                isPangle = false,
            )
        } else {
            dbHistory
        }
        val seen = readSeenRecord(dramaId)
        return computeStartPoint(effectiveHistory, seen, totalEpisodes ?: 0)
    }

    /**
     * 记录在 For You 播放超过 3 秒的自有剧集进度（后续不再优先展示，并支持规则 A 续播）。
     */
    fun recordForYouWatch(
        dramaId: String,
        isPangle: Boolean = false,
        episode: Int,
        progressSec: Int,
        durationSec: Int,
    ) {
        if (isPangle || dramaId.isBlank() || episode <= 0) return
        val safeDur = durationSec.coerceAtLeast(0)
        val safePos = if (safeDur > 0) progressSec.coerceIn(0, safeDur) else progressSec.coerceAtLeast(0)
        val record = ForYouSeenRecord(
            episode = episode,
            progressSec = safePos,
            durationSec = safeDur,
            updatedAtMs = System.currentTimeMillis(),
        )
        mmkvIns.encode(KEY_RECORD_PREFIX_OWN + dramaId, record.toJson())

        val ids = mmkvIns.decodeStringSet(KEY_SEEN_IDS_OWN)?.toMutableSet() ?: mutableSetOf()
        if (ids.add(dramaId)) {
            mmkvIns.encode(KEY_SEEN_IDS_OWN, ids)
        }
    }

    private suspend fun loadWatchedTimeMap(): Map<String, Long> {
        val map = HashMap<String, Long>()
        val histories = database.historyDao().getAllBySource(isPangle = false)
        for (h in histories) {
            val prev = map[h.dramaId] ?: 0L
            if (h.lastWatchTime >= prev) {
                map[h.dramaId] = h.lastWatchTime
            }
        }
        val seenIds = mmkvIns.decodeStringSet(KEY_SEEN_IDS_OWN).orEmpty()
        for (id in seenIds) {
            val ts = readSeenRecord(id)?.updatedAtMs ?: 1L
            val prev = map[id] ?: 0L
            if (ts >= prev) {
                map[id] = ts
            }
        }
        return map
    }

    private fun <T> sortByUnwatchedFirst(
        list: List<T>,
        watchedTimes: Map<String, Long>,
        idOf: (T) -> String,
    ): MutableList<T> {
        val unwatched = ArrayList<T>(list.size)
        val watched = ArrayList<Pair<T, Long>>()
        for (item in list) {
            val ts = watchedTimes[idOf(item)]
            if (ts == null) {
                unwatched.add(item)
            } else {
                watched.add(item to ts)
            }
        }
        watched.sortBy { it.second }
        val result = ArrayList<T>(list.size)
        result.addAll(unwatched)
        watched.forEach { result.add(it.first) }
        return result
    }

    private fun computeStartPoint(
        dbHistory: DramaHistoryEntity?,
        seen: ForYouSeenRecord?,
        totalEpisodes: Int,
    ): StartPoint {
        val dbEp = dbHistory?.currentIndex ?: 0
        val dbPos = dbHistory?.currentProgress ?: 0
        val dbMax = dbHistory?.maxProgress ?: 0
        val dbTs = dbHistory?.lastWatchTime ?: 0L

        val seenEp = seen?.episode ?: 0
        val seenPos = seen?.progressSec ?: 0
        val seenMax = seen?.durationSec ?: 0
        val seenTs = seen?.updatedAtMs ?: 0L

        if (dbEp <= 0 && seenEp <= 0) {
            return StartPoint(episode = 1, positionSec = 0)
        }

        // 取集数更靠后或时间更新的一份记录
        val useDb = when {
            dbEp <= 0 -> false
            seenEp <= 0 -> true
            dbEp != seenEp -> dbEp > seenEp
            else -> dbTs >= seenTs
        }
        val ep = (if (useDb) dbEp else seenEp).coerceAtLeast(1)
        val pos = (if (useDb) dbPos else seenPos).coerceAtLeast(0)
        val max = (if (useDb) dbMax else seenMax).coerceAtLeast(0)

        val finished = max > 0 && pos >= max * COMPLETE_ADVANCE_RATIO
        return if (finished) {
            val nextEp = if (totalEpisodes > 0) (ep + 1).coerceAtMost(totalEpisodes) else ep + 1
            StartPoint(episode = nextEp, positionSec = 0)
        } else {
            val clampedEp = if (totalEpisodes > 0) ep.coerceAtMost(totalEpisodes) else ep
            StartPoint(episode = clampedEp, positionSec = pos)
        }
    }

    private fun readSeenRecord(dramaId: String): ForYouSeenRecord? {
        val raw = mmkvIns.decodeString(KEY_RECORD_PREFIX_OWN + dramaId, "").orEmpty()
        if (raw.isEmpty()) return null
        return runCatching { raw.fromJson<ForYouSeenRecord>() }.getOrNull()
    }
}
