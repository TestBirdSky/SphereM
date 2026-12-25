package com.sphere.shortvideos.playback

import com.sphere.shortvideos.helper.localEvent

/**
 * 统一 drame_num 埋点上报（口径 A）：
 * - 单集播放进度 >= 70% 触发；
 * - 本次 App 会话内跨 For You 与播放详情页按 "source_dramaId_episode" 去重；
 * - num 为本次会话内累计完成 70% 的不重复集数。
 */
object DramaPlayMetricsTracker {
    private const val COMPLETE_RATIO = 0.7f
    private val reportedKeys = LinkedHashSet<String>()

    fun reportProgress(
        source: String,
        dramaId: String,
        dramaName: String,
        episode: Int,
        progress: Long,
        duration: Long,
    ) {
        if (dramaId.isBlank() || episode <= 0 || duration <= 0L) return
        if (progress < duration * COMPLETE_RATIO) return
        val key = "${source}_${dramaId}_${episode}"
        val num = synchronized(reportedKeys) {
            if (!reportedKeys.add(key)) return
            reportedKeys.size
        }
        localEvent(
            "drame_num",
            hashMapOf(
                "num" to num,
                "index" to episode,
                "drama_id" to dramaId,
                "name" to dramaName,
            ),
        )
    }
}
