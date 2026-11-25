package com.sphere.shortvideos.playback

import com.sphere.shortvideos.data.own.EpisodeStream

internal data class OwnStreamChoice(val url: String, val format: String?)

internal fun List<EpisodeStream>.playbackChoices(quality: String?): List<OwnStreamChoice> =
    sortedWith(compareByDescending<EpisodeStream> { quality != null && it.qualityKey == quality }
        .thenByDescending { it.height ?: 0 }.thenByDescending { it.bitrate ?: 0 })
        .flatMap { stream ->
            listOfNotNull(stream.primaryUrl, stream.backupUrl)
                .map(String::trim)
                .filter { it.startsWith("https://", true) || it.startsWith("http://", true) }
                .map { OwnStreamChoice(it, stream.format) }
        }.distinctBy { it.url }

internal val EpisodeStream.qualityKey: String?
    get() {
        val label = resolution?.trim()?.takeUnless { it.isEmpty() || it.equals("unknown", true) }
        if (label != null) return label.lowercase().removeSuffix("p").toIntOrNull()?.toString() ?: label
        return listOfNotNull(width, height).filter { it > 0 }.minOrNull()?.toString()
    }
