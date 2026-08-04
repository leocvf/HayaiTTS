package dev.ahmedmohamed.hayaitts.tts

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The Android TTS framework passes ISO-639-2/3 language codes (`eng`) and
 * ISO-3166-1 alpha-3 region codes (`GBR`). Our catalog stores BCP-47 alpha-2
 * tags (`en-GB`). Without normalizing, [HayaiTtsService.onIsLanguageAvailable]
 * returns [android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED] and Settings /
 * reader apps never ask us to speak.
 */
internal object TtsLocale {
    private val langCache = ConcurrentHashMap<String, String>()
    private val regionCache = ConcurrentHashMap<String, String>()

    private val iso3LangToIso2: Map<String, String> by lazy {
        buildMap {
            for (loc in Locale.getAvailableLocales()) {
                val lang2 = loc.language
                if (lang2.length != 2) continue
                val iso3 = runCatching { loc.isO3Language }.getOrNull() ?: continue
                putIfAbsent(iso3.lowercase(), lang2.lowercase())
            }
            // Guaranteed English mapping even if the device locale list is sparse.
            putIfAbsent("eng", "en")
        }
    }

    private val iso3RegionToIso2: Map<String, String> by lazy {
        buildMap {
            for (loc in Locale.getAvailableLocales()) {
                val region2 = loc.country
                if (region2.length != 2) continue
                val iso3 = runCatching { loc.isO3Country }.getOrNull() ?: continue
                putIfAbsent(iso3.uppercase(), region2.uppercase())
            }
            putIfAbsent("GBR", "GB")
            putIfAbsent("USA", "US")
        }
    }

    fun normalizeLanguage(code: String?): String {
        if (code.isNullOrBlank()) return ""
        val key = code.trim().lowercase()
        return langCache.getOrPut(key) {
            when {
                key.length == 2 -> key
                else -> iso3LangToIso2[key]
                    ?: Locale.forLanguageTag(key).language.takeIf { it.length == 2 }
                    ?: key
            }
        }
    }

    fun normalizeRegion(code: String?): String {
        if (code.isNullOrBlank()) return ""
        val key = code.trim().uppercase()
        return regionCache.getOrPut(key) {
            when {
                key.length == 2 -> key
                else -> iso3RegionToIso2[key] ?: key
            }
        }
    }

    /** Build a BCP-47 tag from framework (lang, country, variant) triples. */
    fun buildBcp47(lang: String?, country: String?, variant: String?): String {
        val language = normalizeLanguage(lang)
        if (language.isEmpty()) return ""
        val region = normalizeRegion(country)
        val builder = Locale.Builder().setLanguage(language)
        if (region.isNotEmpty()) builder.setRegion(region)
        if (!variant.isNullOrBlank()) {
            runCatching { builder.setVariant(variant) }
        }
        return builder.build().toLanguageTag()
    }
}
