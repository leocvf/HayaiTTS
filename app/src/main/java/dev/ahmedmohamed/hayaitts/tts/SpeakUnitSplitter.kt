package dev.ahmedmohamed.hayaitts.tts

/**
 * Split reader / Settings text into short speak units so we can synthesize
 * unit N+1 while unit N plays.
 *
 * Piper/VITS only returns audio after a full unit finishes. Long single
 * sentences (`pipeline units=1`, 100+ chars) were still ~2s of silence before
 * first audio — so we also break on commas / semicolons and finally by length.
 */
internal object SpeakUnitSplitter {
    private val paragraphBreak = Regex("\\n\\s*\\n+")
    private val lineBreak = Regex("\\n+")
    private val sentenceBreak = Regex("(?<=[.!?…])[\"'”’]?\\s+(?=[\"'“‘]?\\p{L})")
    private val clauseBreak = Regex("(?<=[,;:—–])\\s+")

    /**
     * Soft target for body units. Larger than [FIRST_UNIT_CHARS] so we amortize
     * Piper's ~1s fixed cost per generate() after audio has already started.
     */
    const val TARGET_UNIT_CHARS = 96

    /** First unit stays short — this is what the listener waits on. */
    const val FIRST_UNIT_CHARS = 36

    /** Never emit a fragment shorter than this unless it's the whole remainder. */
    private const val MIN_UNIT_CHARS = 18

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
            val sentenceList = if (sentences.isEmpty()) listOf(paragraph) else sentences
            for (sentence in sentenceList) {
                units.addAll(splitLongUnit(sentence))
            }
        }
        val packed = units.ifEmpty { listOf(trimmed) }
        return ensureShortHead(packed)
    }

    /**
     * Guarantee the first speak unit is ≤ [FIRST_UNIT_CHARS] when the request
     * is long enough to split — TTFA is dominated by that first generate().
     */
    private fun ensureShortHead(units: List<String>): List<String> {
        if (units.isEmpty()) return units
        val head = units.first()
        if (head.length <= FIRST_UNIT_CHARS) return units
        val headParts = wrapByWords(head, FIRST_UNIT_CHARS)
        if (headParts.size <= 1) return units
        return headParts + units.drop(1)
    }

    private fun splitLongUnit(text: String): List<String> {
        if (text.length <= TARGET_UNIT_CHARS) return listOf(text)

        // Prefer clause boundaries (comma / semicolon / dash).
        val clauses = text.split(clauseBreak).map { it.trim() }.filter { it.isNotEmpty() }
        if (clauses.size > 1) {
            return packUnits(clauses)
        }

        // Fall back to word wrapping.
        return wrapByWords(text, TARGET_UNIT_CHARS)
    }

    /**
     * Greedily pack clause fragments into units up to [TARGET_UNIT_CHARS],
     * preserving original spacing with a single space join.
     */
    private fun packUnits(parts: List<String>): List<String> {
        val out = ArrayList<String>()
        val buf = StringBuilder()
        for (part in parts) {
            if (buf.isEmpty()) {
                if (part.length > TARGET_UNIT_CHARS) {
                    out.addAll(wrapByWords(part, TARGET_UNIT_CHARS))
                } else {
                    buf.append(part)
                }
                continue
            }
            val candidateLen = buf.length + 1 + part.length
            if (candidateLen <= TARGET_UNIT_CHARS) {
                buf.append(' ').append(part)
            } else {
                out.add(buf.toString())
                buf.clear()
                if (part.length > TARGET_UNIT_CHARS) {
                    out.addAll(wrapByWords(part, TARGET_UNIT_CHARS))
                } else {
                    buf.append(part)
                }
            }
        }
        if (buf.isNotEmpty()) out.add(buf.toString())
        return out
    }

    private fun wrapByWords(text: String, maxChars: Int): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf(text)
        val out = ArrayList<String>()
        val buf = StringBuilder()
        for (word in words) {
            if (buf.isEmpty()) {
                buf.append(word)
                continue
            }
            if (buf.length + 1 + word.length <= maxChars) {
                buf.append(' ').append(word)
            } else {
                // Avoid leaving a tiny dangling tail when possible.
                if (buf.length < MIN_UNIT_CHARS && out.isNotEmpty()) {
                    val last = out.removeAt(out.lastIndex)
                    out.add("$last ${buf}")
                    buf.clear()
                    buf.append(word)
                } else {
                    out.add(buf.toString())
                    buf.clear()
                    buf.append(word)
                }
            }
        }
        if (buf.isNotEmpty()) {
            if (buf.length < MIN_UNIT_CHARS && out.isNotEmpty()) {
                val last = out.removeAt(out.lastIndex)
                out.add("$last ${buf}")
            } else {
                out.add(buf.toString())
            }
        }
        return out
    }
}
