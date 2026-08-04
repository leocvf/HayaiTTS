package dev.ahmedmohamed.hayaitts.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakUnitSplitterTest {
    @Test
    fun splitsSentences() {
        val units = SpeakUnitSplitter.split("Hello world. How are you? Fine!")
        assertEquals(listOf("Hello world.", "How are you?", "Fine!"), units)
    }

    @Test
    fun splitsParagraphs() {
        val units = SpeakUnitSplitter.split("First paragraph.\n\nSecond paragraph.")
        assertEquals(listOf("First paragraph.", "Second paragraph."), units)
    }

    @Test
    fun keepsSingleUnit() {
        assertEquals(listOf("No break here"), SpeakUnitSplitter.split("No break here"))
    }

    @Test
    fun splitsLongSentenceOnCommas() {
        val text =
            "She walked through the quiet market, noticing the smell of bread, " +
                "the chatter of vendors, and the warm afternoon light on the stones."
        val units = SpeakUnitSplitter.split(text)
        assertTrue("expected multiple units, got $units", units.size >= 2)
        assertTrue(
            "first unit should be short for TTFA, was ${units.first().length}: ${units.first()}",
            units.first().length <= SpeakUnitSplitter.FIRST_UNIT_CHARS + 12,
        )
        assertEquals(text.replace("\\s+".toRegex(), " "), units.joinToString(" "))
    }

    @Test
    fun wrapsVeryLongClause() {
        val word = "alphabeta"
        val text = (1..30).joinToString(" ") { word }
        val units = SpeakUnitSplitter.split(text)
        assertTrue(units.size >= 2)
        assertTrue(units.first().length <= SpeakUnitSplitter.FIRST_UNIT_CHARS + word.length)
    }
}
