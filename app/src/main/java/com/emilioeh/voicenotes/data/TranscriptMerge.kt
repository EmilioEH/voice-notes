package com.emilioeh.voicenotes.data

/**
 * Keeps what the user did to a transcript when the models run again: their speaker names, and
 * the lines they fixed or removed. Pure functions on segment lists, so they're easy to test.
 */
object TranscriptMerge {

    /** How long two segments overlap, in ms (0 when they don't). */
    private fun overlap(a: Segment, b: Segment) = maxOf(0L, minOf(a.endMs, b.endMs) - maxOf(a.startMs, b.startMs))

    /**
     * Matches each old speaker number to the new speaker who talks most during the old speaker's
     * time. Pairs are taken greedily by overlap, so no two old speakers land on the same new one.
     * An old speaker needs at least a third of their talk time on the new speaker to match.
     */
    fun matchSpeakers(old: List<Segment>, new: List<Segment>): Map<Int, Int> {
        val pair = HashMap<Pair<Int, Int>, Long>()
        val talk = HashMap<Int, Long>()
        val news = new.filter { it.speaker >= 0 }.sortedBy { it.startMs }
        for (o in old) {
            if (o.speaker < 0) continue
            talk[o.speaker] = (talk[o.speaker] ?: 0L) + (o.endMs - o.startMs)
            for (n in news) {
                if (n.startMs >= o.endMs) break
                val ms = overlap(o, n)
                if (ms > 0) pair[o.speaker to n.speaker] = (pair[o.speaker to n.speaker] ?: 0L) + ms
            }
        }
        val out = HashMap<Int, Int>()
        val usedNew = HashSet<Int>()
        for ((k, ms) in pair.entries.sortedByDescending { it.value }) {
            val (o, n) = k
            if (o in out || n in usedNew) continue
            if (ms * 3 < (talk[o] ?: 0L)) continue
            out[o] = n
            usedNew += n
        }
        return out
    }

    /** The names the user gave, moved to the new speaker numbers. Names with no match are dropped. */
    fun carryNames(old: List<Segment>, oldNames: Map<Int, String>, new: List<Segment>): Map<Int, String> {
        if (oldNames.isEmpty() || !Speakers.has(new)) return emptyMap()
        val match = matchSpeakers(old, new)
        return oldNames.mapNotNull { (k, name) -> match[k]?.let { it to name } }.toMap()
    }

    /**
     * A fresh transcript with the user's edits laid over it.
     *
     * [original] is what the model wrote before the user edited, [edited] is the transcript now,
     * [fresh] is the new model run. Lines the user changed (words or speaker) replace the new lines
     * in that stretch of time; lines the user removed stay removed. Everything else comes from the
     * new run. Speaker numbers on kept lines are moved to the new run's numbers.
     */
    fun keepEdits(original: List<Segment>, edited: List<Segment>, fresh: List<Segment>): List<Segment> {
        fun key(s: Segment) = s.startMs to s.endMs
        val byKey = original.associateBy(::key)
        val editedKeys = edited.map(::key).toSet()
        val changed = edited.filter { e ->
            val o = byKey[key(e)]
            o == null || o.text.trim() != e.text.trim() || o.speaker != e.speaker
        }
        val removed = original.filter { key(it) !in editedKeys }
        if (changed.isEmpty() && removed.isEmpty()) return fresh

        val spans = (changed + removed).map { it.startMs to it.endMs }
        fun covered(s: Segment): Boolean {
            val mid = (s.startMs + s.endMs) / 2
            return spans.any { (a, b) -> mid in a until maxOf(b, a + 1) }
        }

        val freshHasSpeakers = Speakers.has(fresh)
        val match = if (freshHasSpeakers) matchSpeakers(edited, fresh) else emptyMap()
        var next = (Speakers.ids(fresh).maxOrNull() ?: -1) + 1
        val extra = HashMap<Int, Int>()
        fun speakerOf(k: Int): Int = when {
            !freshHasSpeakers || k < 0 -> -1
            else -> match[k] ?: extra.getOrPut(k) { next++ }
        }

        return (fresh.filterNot(::covered) + changed.map { it.copy(speaker = speakerOf(it.speaker)) })
            .sortedWith(compareBy({ it.startMs }, { it.endMs }))
    }

    /**
     * New speaker labels on an edited transcript and on its saved original, numbered the same way
     * in both, so "Undo my edits" still lines up with the names.
     */
    fun relabel(
        edited: List<Segment>,
        original: List<Segment>?,
        turns: List<Triple<Long, Long, Int>>,
    ): Pair<List<Segment>, List<Segment>?> {
        val e = Speakers.assignRaw(edited, turns)
        val o = original?.let { Speakers.assignRaw(it, turns) }
        val order = LinkedHashMap<Int, Int>()
        (e + (o ?: emptyList())).sortedBy { it.startMs }.forEach { if (it.speaker >= 0 && it.speaker !in order) order[it.speaker] = order.size }
        fun renumber(l: List<Segment>) = l.map { if (it.speaker >= 0) it.copy(speaker = order.getValue(it.speaker)) else it }
        return renumber(e) to o?.let(::renumber)
    }
}
