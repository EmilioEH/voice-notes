package com.emilioeh.voicenotes.ai

/**
 * The "script step" for read-aloud: the on-device summary model reads the passage and marks
 * each sentence's tone, pace and the pause after it. Kokoro then acts on the marks: it reads
 * each sentence at its own speed, leaves the pauses, and blends a little of a second Kokoro
 * voice into the chosen one to colour the tone. The words themselves stay as written.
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

    /** Sentences of the passage, with a paragraph break kept as a longer pause. */
    fun sentences(text: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        val paragraphs = text.trim().split(Regex("""\n\s*\n|\n""")).map { it.trim() }.filter { it.isNotEmpty() }
        for (p in paragraphs) {
            val ss = Regex("""(?<=[.!?…]["”’)]?)\s+""").split(p).map { it.trim() }.filter { it.isNotEmpty() }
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
     * Writes the script for [sentences] with [engine] (already loaded). Sentences the model leaves
     * out or marks oddly fall back to plain reading. Returns null if stopped.
     */
    fun write(
        engine: LlamaEngine,
        sentences: List<Pair<String, Boolean>>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): List<Line>? {
        val marks = arrayOfNulls<Triple<Tone, Pace, Pause>>(sentences.size)
        val batches = sentences.indices.chunked(20)
        for ((b, idx) in batches.withIndex()) {
            onProgress(b, batches.size)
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
        }
        onProgress(batches.size, batches.size)
        return sentences.mapIndexed { i, (text, endsParagraph) ->
            val (tone, pace, pause) = marks[i] ?: Triple(Tone.NEUTRAL, Pace.NORMAL, Pause.SHORT)
            Line(text, tone, pace, if (endsParagraph && pause != Pause.LONG) Pause.LONG else pause)
        }
    }

    /**
     * Kokoro voice for a line: the chosen voice with a little of a partner voice that has the
     * tone, picked from the same accent and gender where one exists.
     */
    fun kokoroVoice(base: String, tone: Tone, voices: List<String>): String {
        val prefix = base.take(3) // e.g. "af_", "am_", "bf_", "bm_"
        val partners: List<String> = when (prefix) {
            "af_" -> when (tone) {
                Tone.BRIGHT -> listOf("af_bella", "af_nova", "af_jessica")
                Tone.SOFT -> listOf("af_nicole", "af_sky", "af_river")
                Tone.SERIOUS -> listOf("af_kore", "af_sarah", "af_alloy")
                Tone.TENSE -> listOf("af_jessica", "af_sarah", "af_nova")
                Tone.WARM -> listOf("af_heart", "af_bella", "af_aoede")
                Tone.NEUTRAL -> emptyList()
            }
            "am_" -> when (tone) {
                Tone.BRIGHT -> listOf("am_puck", "am_eric", "am_liam")
                Tone.SOFT -> listOf("am_echo", "am_michael", "am_adam")
                Tone.SERIOUS -> listOf("am_onyx", "am_fenrir", "am_michael")
                Tone.TENSE -> listOf("am_fenrir", "am_eric", "am_onyx")
                Tone.WARM -> listOf("am_michael", "am_adam", "am_liam")
                Tone.NEUTRAL -> emptyList()
            }
            "bf_" -> when (tone) {
                Tone.BRIGHT -> listOf("bf_alice", "bf_isabella")
                Tone.SOFT -> listOf("bf_lily", "bf_emma")
                Tone.SERIOUS -> listOf("bf_emma", "bf_isabella")
                Tone.TENSE -> listOf("bf_isabella", "bf_alice")
                Tone.WARM -> listOf("bf_emma", "bf_lily")
                Tone.NEUTRAL -> emptyList()
            }
            "bm_" -> when (tone) {
                Tone.BRIGHT -> listOf("bm_fable", "bm_lewis")
                Tone.SOFT -> listOf("bm_daniel", "bm_fable")
                Tone.SERIOUS -> listOf("bm_george", "bm_lewis")
                Tone.TENSE -> listOf("bm_lewis", "bm_george")
                Tone.WARM -> listOf("bm_fable", "bm_daniel")
                Tone.NEUTRAL -> emptyList()
            }
            else -> emptyList()
        }
        val partner = partners.firstOrNull { it != base && it in voices } ?: return base
        return "$base*0.7+$partner*0.3"
    }

    /** Speed for a line: its pace, nudged by tone, on top of the speed the listener chose. */
    fun speed(line: Line, chosen: Float): Float {
        val toneNudge = when (line.tone) {
            Tone.BRIGHT -> 1.04f
            Tone.TENSE -> 1.05f
            Tone.SOFT -> 0.94f
            Tone.SERIOUS -> 0.96f
            Tone.WARM -> 0.98f
            Tone.NEUTRAL -> 1.0f
        }
        return (chosen * line.pace.speed * toneNudge).coerceIn(0.6f, 1.6f)
    }

    /** A bright line ending in a full stop reads livelier with an exclamation mark; nothing else changes. */
    fun spoken(line: Line): String =
        if (line.tone == Tone.BRIGHT && line.text.endsWith('.') && !line.text.endsWith("..")) line.text.dropLast(1) + "!" else line.text
}
