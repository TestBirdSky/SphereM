package com.sphere.shortvideos.data

import android.content.res.Resources
import com.inmobi.media.sa
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.logError
import java.util.Locale

enum class DramaContentSource {
    OWN, PANGLE;

    companion object {
        val selected: DramaContentSource by lazy {
            val saved = MMKVRepository.dramaContentSource
            logError("DramaContentSource-->${saved}---${Resources.getSystem().configuration.locales[0]}")
            entries.firstOrNull { it.name == saved } ?: forLocale(
                Resources.getSystem().configuration.locales[0]
            ).also { MMKVRepository.dramaContentSource = it.name }
        }

        internal fun forLocale(locale: Locale): DramaContentSource =
            if (locale.language == "en" || locale.country == "US") OWN else PANGLE
    }
}
