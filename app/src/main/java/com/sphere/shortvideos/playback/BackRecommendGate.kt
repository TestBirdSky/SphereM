package com.sphere.shortvideos.playback

import android.os.SystemClock

/**
 * 详情页返回推荐弹窗统一频控与观看时长门控（自有剧 & Pangle 共用）：
 * - 每次冷启动会话最多弹出 1 次（实际展示成功后记为已展示）；
 * - 仅当本页实际播放视频累计时长 > 15 秒时才触发，避免误点秒退或暂停/加载等待期间弹出。
 */
object BackRecommendGate {
    const val MIN_WATCH_DURATION_MS = 15_000L

    @Volatile
    private var hasShownInSession = false

    fun canShowInSession(): Boolean = !hasShownInSession

    fun shouldShow(watchTimer: WatchTimer): Boolean =
        canShowInSession() && watchTimer.hasWatchedEnough()

    fun markShown() {
        hasShownInSession = true
    }

    class WatchTimer {
        private var accumulatedMs = 0L
        private var playingSinceMs = 0L

        fun onPlayingChanged(isPlaying: Boolean) {
            val now = SystemClock.elapsedRealtime()
            if (isPlaying) {
                if (playingSinceMs == 0L) {
                    playingSinceMs = now
                }
            } else {
                flush(now)
            }
        }

        fun watchedMs(): Long {
            val now = SystemClock.elapsedRealtime()
            val activeMs = if (playingSinceMs > 0L) (now - playingSinceMs).coerceAtLeast(0L) else 0L
            return accumulatedMs + activeMs
        }

        fun hasWatchedEnough(minMs: Long = MIN_WATCH_DURATION_MS): Boolean = watchedMs() > minMs

        private fun flush(now: Long) {
            if (playingSinceMs > 0L) {
                accumulatedMs += (now - playingSinceMs).coerceAtLeast(0L)
                playingSinceMs = 0L
            }
        }
    }
}
