package com.emilioeh.voicenotes.ai

/**
 * The "script step" for read-aloud: the on-device summary model reads the passage and marks
 * each sentence's tone, pace and the pause after it. The words themselves stay as written.
 */
object VoiceScript {

    enum class Tone(val label: String) {
        NEUTRAL("neutral"), WARM("warm"), BRIGHT("bright"), SERIOUS("serious"), SOFT("soft"), TENSE("tense"),
    }

    enum class Pace(val label: String, val speed: Float) { SLOW("slow", 0.88f), NORMAL("normal", 1.0f), FAST("fast", 1.1f) }

    enum class Pause(val label: String, val ms: Int) { NONE("none", 80), SHORT("short", 300), LONG("long", 750) }

    data class Line(val text: String, val tone: Tone = Tone.NEUTRAL, val pace: Pace = Pace.NORMAL, val pause: Pause = Pause.SHORT) {
        val summary: String get() = "${tone.label} · ${pace.label} · ${pause.label} pause"
    }

    private val paragraphRx = Regex("""\n\s*\n|\n""")
    private val sentenceRx = Regex("""(?<=[.!?…]["”’)]?)\s+(?=["“‘(]?[A-Z0-9])""")

    /** Sentences of the passage, with a paragraph break kept as a longer pause. */
    fun sentences(text: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        val paragraphs = text.trim().split(paragraphRx).map { it.trim() }.filter { it.isNotEmpty() }
        for (p in paragraphs) {
            val ss = sentenceRx.split(p).map { it.trim() }.filter { it.isNotEmpty() }
            ss.forEachIndexed { i, s -> out += s to (i == ss.lastIndex) }
        }
        return out
    }

    private const val SYSTEM = "You are a voice director preparing a text to be read aloud by a narrator. " +
        "You never change the text; you only mark how each sentence should sound."

    private fun prompt(batch: List<Pair<Int, String>>, before: String?): String = buildString {
        append("Mark how each numbered sentence below should be read aloud, so the reading sounds natural and alive, ")
        append("like a good audiobook narrator. For each sentence give:\n")
        append("- tone: one of neutral, warm, bright, serious, soft, tense\n")
        append("  (bright = cheerful, excited or amused; soft = gentle, sad or quiet; tense = urgent, worried or angry; ")
        append("serious = firm, important or formal; warm = friendly or caring; neutral = plain information)\n")
        append("- pace: one of slow, normal, fast\n")
        append("- pause after it: one of none, short, long (long before a change of scene, speaker or topic, or after something that should land)\n\n")
        append("Most sentences in plain information are neutral, normal, short. Use the other marks where the meaning or feeling changes; ")
        append("don't give every sentence a strong mark.\n\n")
        append("Reply with exactly one line per sentence, in this format and nothing else:\n")
        append("number | tone | pace | pause\n")
        append("For example:\n1 | warm | normal | short\n2 | tense | fast | none\n\n")
        if (before != null) append("For context, the text just before these sentences was:\n\"\"\"\n$before\n\"\"\"\n\n")
        append("Sentences:\n")
        for ((i, s) in batch) append("${i + 1}. $s\n")
    }

    /**
     * Marks the sentences at [idx] of [sentences] with [engine] (already loaded). Sentences the
     * model leaves out or marks oddly fall back to plain reading; a paragraph end always gets a
     * long pause. Returns null if stopped.
     */
    fun mark(engine: LlamaEngine, sentences: List<Pair<String, Boolean>>, idx: List<Int>): Map<Int, Line>? {
        val marks = mutableMapOf<Int, Triple<Tone, Pace, Pause>>()
        val before = idx.first().takeIf { it > 0 }?.let { first ->
            sentences.subList(maxOf(0, first - 3), first).joinToString(" ") { it.first }
        }
        val out = engine.generate(SYSTEM, prompt(idx.map { it to sentences[it].first }, before), 40 * idx.size + 64, 0.2f, { _, _ -> }, { })
            ?: return null
        for (line in out.lines()) {
            val m = Regex("""^\s*(\d+)\s*[.|:)]?\s*\|?\s*([a-zA-Z]+)\s*\|\s*([a-zA-Z]+)\s*\|\s*([a-zA-Z]+)""").find(line) ?: continue
            val n = m.groupValues[1].toInt() - 1
            if (n !in idx) continue
            val tone = Tone.entries.firstOrNull { it.label == m.groupValues[2].lowercase() } ?: Tone.NEUTRAL
            val pace = Pace.entries.firstOrNull { it.label == m.groupValues[3].lowercase() } ?: Pace.NORMAL
            val pause = Pause.entries.firstOrNull { it.label == m.groupValues[4].lowercase() } ?: Pause.SHORT
            marks[n] = Triple(tone, pace, pause)
        }
        return idx.associateWith { i -> line(sentences[i], marks[i]) }
    }

    /** A sentence read plainly (no script, or the model skipped it). */
    fun line(s: Pair<String, Boolean>, mark: Triple<Tone, Pace, Pause>? = null): Line {
        val (tone, pace, pause) = mark ?: Triple(Tone.NEUTRAL, Pace.NORMAL, Pause.SHORT)
        return Line(s.first, tone, pace, if (s.second && pause != Pause.LONG) Pause.LONG else pause)
    }
}
