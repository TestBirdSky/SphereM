package com.sphere.shortvideos.data.own

import com.sphere.shortvideos.data.DramaContentSource
import com.sphere.shortvideos.playback.playbackChoices
import com.sphere.shortvideos.playback.qualityKey
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class OwnPlaybackRoutingTest {
    @Test
    fun choosesFromLanguageAndNotCountry() {
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.forLanguageTag("en-MH")))
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.ENGLISH))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("es-US")))
    }

    @Test
    fun prioritizesSelectedPortraitQualityAndItsBackup() {
        val high = EpisodeStream(width = 720, height = 1280, resolution = "unknown",
            primaryUrl = "https://example.com/high", backupUrl = "https://example.com/high")
        val low = EpisodeStream(width = 360, height = 640, resolution = "360P",
            primaryUrl = "https://example.com/low", backupUrl = "https://example.com/backup")
        assertEquals("720", high.qualityKey)
        assertEquals(listOf(low.primaryUrl, low.backupUrl, high.primaryUrl),
            listOf(high, low).playbackChoices("360").map { it.url })
    }
}
