package com.sphere.shortvideos.data.own

import com.sphere.shortvideos.data.DramaContentSource
import com.sphere.shortvideos.playback.playbackChoices
import com.sphere.shortvideos.playback.qualityKey
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class OwnPlaybackRoutingTest {
    @Test
    fun usesPangleOnlyForFiveLanguagesOrCountries() {
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("pt-BR")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("pt-PT")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale("in", "ID")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("id-ID")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("th-TH")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("es-MX")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("es-US")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("ja-JP")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("en-BR")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("en-PT")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("en-ID")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("en-TH")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("en-ES")))
        assertEquals(DramaContentSource.PANGLE, DramaContentSource.forLocale(Locale.forLanguageTag("en-JP")))

        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.forLanguageTag("en-MH")))
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.ENGLISH))
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.forLanguageTag("zh-US")))
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.forLanguageTag("en-GB")))
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.forLanguageTag("ko-KR")))
        assertEquals(DramaContentSource.OWN, DramaContentSource.forLocale(Locale.forLanguageTag("en-IN")))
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

    @Test
    fun autoModePrefers540pFastStartupOver1080p() {
        val fullHd = EpisodeStream(width = 1080, height = 1920, resolution = "1080P", bitrate = 4000,
            primaryUrl = "https://example.com/1080")
        val hd = EpisodeStream(width = 720, height = 1280, resolution = "720P", bitrate = 2000,
            primaryUrl = "https://example.com/720")
        val fast540 = EpisodeStream(width = 540, height = 960, resolution = "540P", bitrate = 1100,
            primaryUrl = "https://example.com/540")
        val low360 = EpisodeStream(width = 360, height = 640, resolution = "360P", bitrate = 600,
            primaryUrl = "https://example.com/360")

        assertEquals(
            listOf(fast540.primaryUrl, hd.primaryUrl, low360.primaryUrl, fullHd.primaryUrl),
            listOf(fullHd, low360, hd, fast540).playbackChoices(null).map { it.url },
        )
    }
}
