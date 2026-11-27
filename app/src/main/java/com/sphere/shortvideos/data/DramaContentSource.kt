package com.sphere.shortvideos.data

import android.content.res.Resources
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import java.util.Locale

enum class DramaContentSource {
    OWN, PANGLE;

    companion object {
        val selected: DramaContentSource by lazy {
            val saved = MMKVRepository.dramaContentSource
            entries.firstOrNull { it.name == saved } ?: forLocale(
                Resources.getSystem().configuration.locales[0]
            ).also { MMKVRepository.dramaContentSource = it.name }
        }

        internal fun forLocale(locale: Locale): DramaContentSource =
            if (locale.language == "en" || locale.country == "US") OWN else PANGLE
    }
}
