package com.emilioeh.voicenotes.data

/** Helpers for speaker labels on a transcript. */
object Speakers {

    fun has(segments: List<Segment>) = segments.any { it.speaker >= 0 }

    fun ids(segments: List<Segment>): List<Int> = segments.map { it.speaker }.filter { it >= 0 }.distinct().sorted()

    fun name(speaker: Int, names: Map<Int, String>): String =
        names[speaker]?.takeIf { it.isNotBlank() } ?: "Speaker ${speaker + 1}"

    /** Consecutive segments by the same speaker, joined into one turn. */
    data class Turn(val speaker: Int, val startMs: Long, val text: String)

    fun turns(segments: List<Segment>): List<Turn> {
        val out = mutableListOf<Turn>()
        var speaker = Int.MIN_VALUE
        var start = 0L
        val sb = StringBuilder()
        for (s in segments) {
            val t = s.text.trim()
            if (t.isEmpty()) continue
            if (s.speaker != speaker && sb.isNotEmpty()) {
                out += Turn(speaker, start, sb.toString())
                sb.clear()
            }
            if (sb.isEmpty()) { speaker = s.speaker; start = s.startMs } else sb.append(' ')
            sb.append(t)
        }
        if (sb.isNotEmpty()) out += Turn(speaker, start, sb.toString())
        return out
    }

    /**
     * The transcript as text. With speakers, one paragraph per turn that starts with the speaker's
     * name; without, one line per segment. [stamp] formats a start time, or null for no times.
     */
    fun text(segments: List<Segment>, names: Map<Int, String>, stamp: ((Long) -> String)? = null): String {
        if (!has(segments)) {
            return segments.filter { it.text.isNotBlank() }.joinToString("\n") { s ->
                (stamp?.let { "[${it(s.startMs)}] " } ?: "") + s.text.trim()
            }
        }
        return turns(segments).joinToString("\n\n") { t ->
            val who = if (t.speaker >= 0) name(t.speaker, names) + ": " else ""
            (stamp?.let { "[${it(t.startMs)}] " } ?: "") + who + t.text
        }
    }

    /** m:ss or h:mm:ss. */
    fun stamp(ms: Long): String {
        val t = ms / 1000
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, (t % 3600) / 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
    }

    /**
     * Gives each transcript segment the speaker who talks most during it, using the
     * diarization result ([start, end] in ms with a speaker number). Speakers are renumbered
     * in the order they first talk, so Speaker 1 is whoever speaks first.
     */
    fun assign(segments: List<Segment>, turns: List<Triple<Long, Long, Int>>): List<Segment> {
        val raw = assignRaw(segments, turns)
        val order = LinkedHashMap<Int, Int>()
        raw.forEach { if (it.speaker >= 0 && it.speaker !in order) order[it.speaker] = order.size }
        return raw.map { if (it.speaker >= 0) it.copy(speaker = order.getValue(it.speaker)) else it }
    }

    /** Like [assign], but keeps the diarizer's own speaker numbers. */
    fun assignRaw(segments: List<Segment>, turns: List<Triple<Long, Long, Int>>): List<Segment> {
        if (turns.isEmpty()) return segments.map { it.copy(speaker = -1) }
        return segments.map { s ->
            val overlap = HashMap<Int, Long>()
            for ((a, b, k) in turns) {
                val o = minOf(b, s.endMs) - maxOf(a, s.startMs)
                if (o > 0) overlap[k] = (overlap[k] ?: 0L) + o
            }
            val k = overlap.maxByOrNull { it.value }?.key ?: run {
                // No overlap: take the nearest turn.
                val mid = (s.startMs + s.endMs) / 2
                turns.minBy { (a, b, _) -> if (mid < a) a - mid else if (mid > b) mid - b else 0L }.third
            }
            s.copy(speaker = k)
        }
    }
}
