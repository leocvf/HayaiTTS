package dev.ahmedmohamed.hayaitts.tts

import org.junit.Assert.assertEquals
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
}
