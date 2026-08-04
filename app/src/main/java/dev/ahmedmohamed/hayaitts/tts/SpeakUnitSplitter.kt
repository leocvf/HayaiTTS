package dev.ahmedmohamed.hayaitts.tts

/**
 * Split reader / Settings text into speak units so we can synthesize unit N+1
 * while unit N is still being written to [android.speech.tts.SynthesisCallback].
 *
 * Piper/VITS `generateWithCallback` typically delivers one chunk per request
 * (`chunks=1` in logs), so without splitting, each paragraph is silent until
 * the whole unit finishes — the long pause between paragraphs.
 */
internal object SpeakUnitSplitter {
    private val paragraphBreak = Regex("\\n\\s*\\n+")
    private val lineBreak = Regex("\\n+")
    private val sentenceBreak = Regex("(?<=[.!?…])[\"'”’]?\\s+(?=[\"'“‘]?\\p{L})")

    fun split(text: String): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        val paragraphs = if (paragraphBreak.containsMatchIn(trimmed)) {
            trimmed.split(paragraphBreak)
        } else {
            trimmed.split(lineBreak)
        }.map { it.trim() }.filter { it.isNotEmpty() }

        val units = ArrayList<String>()
        for (paragraph in paragraphs) {
            val sentences = paragraph.split(sentenceBreak)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (sentences.size <= 1) {
                units.add(paragraph)
            } else {
                units.addAll(sentences)
            }
        }
        return units.ifEmpty { listOf(trimmed) }
    }
}
