package com.sphere.shortvideos.data.own

import android.animation.AnimatorSet
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import java.util.Locale
import java.util.zip.CRC32

/**
 * 自有剧收藏数兜底与格式化工具（方案 2：基于 dramaId 的确定性分档随机因子）：
 * - 服务端返回真实收藏数 (> 0) 时优先使用服务端值；
 * - 服务端未下发时，严格基于 dramaId 做双独立 CRC32 确定性计算：
 *   70% 普通剧 [500K, 650K)、25% 热门剧 [650K, 950K)、5% 爆款剧 [950K, 1.6M)；
 * - 零本地存储、跨页面与重启 App 结果绝对一致，不会出现收藏数回落。
 */
object OwnCollectCountHelper {

    private const val BASE_COUNT = 500_000L
    private const val NORMAL_SPAN = 150_000L   // 500K ~ 650K (70%)
    private const val HOT_BASE = 650_000L
    private const val HOT_SPAN = 300_000L      // 650K ~ 950K (25%)
    private const val HIT_BASE = 950_000L
    private const val HIT_SPAN = 650_000L      // 950K ~ 1.6M (5%)
    private const val OFFSET_SALT = "#offset"

    fun resolveBaseCount(dramaId: String, serverCount: Long? = null): Long {
        if (serverCount != null && serverCount > 0L) return serverCount
        val normalizedId = dramaId.trim()
        if (normalizedId.isEmpty()) return BASE_COUNT

        val tierHash = crc32Unsigned(normalizedId)
        val offsetHash = crc32Unsigned(normalizedId + OFFSET_SALT)
        val bucket = (tierHash % 100L).toInt()

        return when {
            bucket < 70 -> BASE_COUNT + (offsetHash % NORMAL_SPAN)
            bucket < 95 -> HOT_BASE + (offsetHash % HOT_SPAN)
            else -> HIT_BASE + (offsetHash % HIT_SPAN)
        }
    }

    fun resolveDisplayCount(
        dramaId: String,
        isCollected: Boolean,
        serverCount: Long? = null,
    ): Long {
        return resolveBaseCount(dramaId, serverCount) + if (isCollected) 1L else 0L
    }

    fun formatDramaCount(
        dramaId: String,
        isCollected: Boolean,
        serverCount: Long? = null,
    ): String {
        return formatCompact(resolveDisplayCount(dramaId, isCollected, serverCount))
    }

    fun formatCompact(count: Long): String {
        val safe = count.coerceAtLeast(0L)
        return when {
            safe >= 999_950L -> formatDecimal(safe / 1_000_000.0, "M")
            safe >= 1_000L -> formatDecimal(safe / 1_000.0, "K")
            else -> safe.toString()
        }
    }

    private fun formatDecimal(value: Double, suffix: String): String {
        val formatted = String.format(Locale.US, "%.1f", value)
        val clean = if (formatted.endsWith(".0")) formatted.dropLast(2) else formatted
        return clean + suffix
    }

    private fun crc32Unsigned(input: String): Long {
        val crc = CRC32()
        crc.update(input.toByteArray(Charsets.UTF_8))
        return crc.value and 0xFFFF_FFFFL
    }

    /**
     * 收藏按钮点击小动画：收藏时 Q 弹放大并轻晃，取消收藏轻缩放回弹。
     */
    fun playCollectToggleAnim(iconView: View, isCollected: Boolean) {
        iconView.animate().cancel()
        if (isCollected) {
            val scaleX = PropertyValuesHolder.ofKeyframe(
                View.SCALE_X,
                Keyframe.ofFloat(0f, 1f),
                Keyframe.ofFloat(0.45f, 1.32f),
                Keyframe.ofFloat(0.78f, 0.94f),
                Keyframe.ofFloat(1f, 1f),
            )
            val scaleY = PropertyValuesHolder.ofKeyframe(
                View.SCALE_Y,
                Keyframe.ofFloat(0f, 1f),
                Keyframe.ofFloat(0.45f, 1.32f),
                Keyframe.ofFloat(0.78f, 0.94f),
                Keyframe.ofFloat(1f, 1f),
            )
            val rotation = PropertyValuesHolder.ofKeyframe(
                View.ROTATION,
                Keyframe.ofFloat(0f, 0f),
                Keyframe.ofFloat(0.35f, -12f),
                Keyframe.ofFloat(0.7f, 8f),
                Keyframe.ofFloat(1f, 0f),
            )
            ObjectAnimator.ofPropertyValuesHolder(iconView, scaleX, scaleY, rotation).apply {
                duration = 340L
                interpolator = OvershootInterpolator(1.4f)
                start()
            }
        } else {
            val scaleX = ObjectAnimator.ofFloat(iconView, View.SCALE_X, 1f, 0.86f, 1f)
            val scaleY = ObjectAnimator.ofFloat(iconView, View.SCALE_Y, 1f, 0.86f, 1f)
            AnimatorSet().apply {
                playTogether(scaleX, scaleY)
                duration = 180L
                interpolator = DecelerateInterpolator()
                start()
            }
        }
    }
}
