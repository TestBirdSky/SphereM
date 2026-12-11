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
    fun prefersDeviceLanguageForOwnRequests() {
        assertEquals("pt", OwnCatalog.languageOf(Locale.forLanguageTag("pt-BR")))
        assertEquals("id", OwnCatalog.languageOf(Locale.forLanguageTag("id-ID")))
        assertEquals("id", OwnCatalog.languageOf(Locale("in", "ID")))
        assertEquals("th", OwnCatalog.languageOf(Locale.forLanguageTag("th-TH")))
        assertEquals("es", OwnCatalog.languageOf(Locale.forLanguageTag("es-MX")))
        assertEquals("ja", OwnCatalog.languageOf(Locale.JAPANESE))
        assertEquals("zh", OwnCatalog.languageOf(Locale.forLanguageTag("zh-CN")))
        assertEquals("ko", OwnCatalog.languageOf(Locale.forLanguageTag("ko-KR")))
        assertEquals("en", OwnCatalog.languageOf(Locale.ENGLISH))
        assertEquals("en", OwnCatalog.languageOf(Locale.ROOT))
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
