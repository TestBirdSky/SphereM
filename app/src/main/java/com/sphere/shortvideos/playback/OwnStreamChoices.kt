package com.sphere.shortvideos.playback

import com.sphere.shortvideos.data.own.EpisodeStream

internal data class OwnStreamChoice(val url: String, val format: String?)

/**
 * 流选择策略（对标 FreeReels 540P 极速起播）：
 * - 用户显式指定清晰度（quality != null）时，优先该清晰度及其备用流；
 * - 默认自动模式（quality == null）时，优先 540P/480P 档位极速出首帧（包体比 1080P 小 2~4 倍），
 *   其次 720P → 360P → 1080P+，同档位优先更低码率以减少首帧加载时间。
 */
internal fun List<EpisodeStream>.playbackChoices(quality: String?): List<OwnStreamChoice> {
    return sortedStreams(quality)
        .flatMap { stream ->
            listOfNotNull(stream.primaryUrl, stream.backupUrl)
                .map(String::trim)
                .filter { it.startsWith("https://", true) || it.startsWith("http://", true) }
                .map { OwnStreamChoice(it, stream.format) }
        }.distinctBy { it.url }
}

internal fun List<EpisodeStream>.defaultAutoQualityKey(): String? {
    return sortedStreams(null)
        .firstOrNull { stream ->
            listOfNotNull(stream.primaryUrl, stream.backupUrl)
                .map(String::trim)
                .any { it.startsWith("https://", true) || it.startsWith("http://", true) }
        }
        ?.qualityKey
}

private fun List<EpisodeStream>.sortedStreams(quality: String?): List<EpisodeStream> {
    val comparator = if (quality != null) {
        compareByDescending<EpisodeStream> { it.qualityKey == quality }
            .thenByDescending { it.height ?: 0 }
            .thenByDescending { it.bitrate ?: 0 }
    } else {
        compareBy<EpisodeStream> { it.autoStartupTier() }
            .thenBy { kotlin.math.abs((it.effectiveShortSide() ?: 540) - 540) }
            .thenBy { it.bitrate?.takeIf { b -> b > 0 } ?: Int.MAX_VALUE }
    }
    return sortedWith(comparator)
}

private fun EpisodeStream.effectiveShortSide(): Int? =
    qualityKey?.toIntOrNull()
        ?: listOfNotNull(width, height).filter { it > 0 }.minOrNull()

private fun EpisodeStream.autoStartupTier(): Int {
    val res = effectiveShortSide() ?: return 4
    return when {
        res in 480..600 -> 0 // 540P / 480P 黄金起播档
        res in 601..760 -> 1 // 720P
        res in 320..479 -> 2 // 360P
        res > 760 -> 3       // 1080P+（首包体积大，放到后备）
        else -> 4
    }
}

internal val EpisodeStream.qualityKey: String?
    get() {
        val label = resolution?.trim()?.takeUnless { it.isEmpty() || it.equals("unknown", true) }
        if (label != null) return label.lowercase().removeSuffix("p").toIntOrNull()?.toString() ?: label
        return listOfNotNull(width, height).filter { it > 0 }.minOrNull()?.toString()
    }
