package com.sphere.shortvideos.data

import android.content.res.Resources
import com.sphere.shortvideos.helper.mmkv.MMKVRepository
import com.sphere.shortvideos.logError
import java.util.Locale

enum class DramaContentSource {
    OWN, PANGLE;

    companion object {
        /** 截图中的 5 个语言；`in` 是印尼语旧代码。命中则走 Pangle，其余走微光。 */
        private val pangleLanguages = setOf("pt", "id", "in", "th", "es")

        /** 与上面 5 个语言对应的国家：巴西/葡萄牙、印尼、泰国、西班牙、日本。 */
        private val pangleCountries = setOf("BR", "PT", "ID", "TH", "ES")

        fun decide() = selected

        val selected: DramaContentSource by lazy {
            val saved = MMKVRepository.dramaContentSource
            val locale = Resources.getSystem().configuration.locales[0]
            logError("DramaContentSource-->${saved}---$locale")
            entries.firstOrNull { it.name == saved } ?: forLocale(locale).also {
                MMKVRepository.dramaContentSource = it.name
            }
        }

        internal fun forLocale(locale: Locale): DramaContentSource {
            val language = locale.language.trim().lowercase(Locale.ROOT)
            val country = locale.country.trim().uppercase(Locale.ROOT)
            return if (language in pangleLanguages || country in pangleCountries) PANGLE else OWN
        }
    }
}
