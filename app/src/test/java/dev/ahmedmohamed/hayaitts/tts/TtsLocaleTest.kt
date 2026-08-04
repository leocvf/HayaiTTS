package dev.ahmedmohamed.hayaitts.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsLocaleTest {
    @Test
    fun normalizeLanguage_mapsIso3English() {
        assertEquals("en", TtsLocale.normalizeLanguage("eng"))
        assertEquals("en", TtsLocale.normalizeLanguage("ENG"))
        assertEquals("en", TtsLocale.normalizeLanguage("en"))
    }

    @Test
    fun normalizeRegion_mapsIso3Britain() {
        assertEquals("GB", TtsLocale.normalizeRegion("GBR"))
        assertEquals("GB", TtsLocale.normalizeRegion("GB"))
        assertEquals("US", TtsLocale.normalizeRegion("USA"))
    }

    @Test
    fun buildBcp47_frameworkEngGbr() {
        val tag = TtsLocale.buildBcp47("eng", "GBR", null)
        assertTrue(tag.startsWith("en"))
        assertTrue(tag.contains("GB", ignoreCase = true))
    }
}
