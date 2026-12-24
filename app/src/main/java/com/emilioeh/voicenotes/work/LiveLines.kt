package com.emilioeh.voicenotes.work

import com.emilioeh.voicenotes.data.LiveTags

/**
 * Turns what's been heard so far into the paragraphs on the recording screen. One paragraph runs
 * until the speaker changes or there's a real pause ([GAP_MS]), so short pauses don't cut the text
 * into scraps ("Plant it." "Yeah."). Both the quick draft and the finished transcript go through the
 * same rule, so when the finished words replace the draft, the words change in place and the
 * paragraphs stay where they were.
 */
object LiveLines {
    /** A stretch of words: a finished transcript line, or a draft line from the live model. */
    data class Bit(
        val startMs: Long,
        val endMs: Long,
        val text: String,
        val speaker: Int = -1,
        val unsure: List<IntRange> = emptyList(),
        val draft: Boolean = false,
    )

    /** A pause longer than this starts a new paragraph. */
    const val GAP_MS = 2_500L
    /** A paragraph this long ends at the next line break anyway, so it stays easy to read. */
    const val MAX_CHARS = 420

    fun group(bits: List<Bit>, gapMs: Long = GAP_MS): List<LiveLine> {
        val out = ArrayList<LiveLine>()
        for (b in bits.sortedBy { it.startMs }) {
            val text = b.text.trim()
            if (text.isEmpty()) continue
            val tag = LiveTags.tag(text)
            val last = out.lastOrNull()
            val newSpeaker = last != null && b.speaker >= 0 && last.speaker >= 0 && b.speaker != last.speaker
            if (last == null || newSpeaker || b.startMs - last.endMs > gapMs || last.text.length >= MAX_CHARS) {
                out += LiveLine(b.startMs, b.endMs, text, b.speaker, tag, b.unsure, b.draft)
                continue
            }
            val shift = last.text.length + 1
            out[out.size - 1] = last.copy(
                endMs = maxOf(last.endMs, b.endMs),
                text = last.text + " " + text,
                speaker = if (last.speaker >= 0) last.speaker else b.speaker,
                tag = when {
                    last.tag == LiveTags.Tag.DECISION || tag == LiveTags.Tag.DECISION -> LiveTags.Tag.DECISION
                    else -> last.tag ?: tag
                },
                unsure = last.unsure + b.unsure.map { (it.first + shift)..(it.last + shift) },
                draft = last.draft || b.draft,
            )
        }
        return out
    }

    /**
     * The words of the line being heard that are safe to show: all but the last, which may still
     * be half a word ("Capt" before "Captain"). The last one shows, faded, once it has come back at
     * the same moment twice in a row, and then keeps showing while its letters change.
     */
    fun settled(words: List<Pair<Long, String>>, previousTail: Pair<Long, String>?): Triple<List<Pair<Long, String>>, String, Pair<Long, String>?> {
        if (words.isEmpty()) return Triple(emptyList(), "", null)
        val tail = words.last()
        // A new word waits one update, in case the model takes it back. Once shown, it stays shown
        // while it changes ("finish" to "finished"), so it never vanishes and comes back.
        val stable = previousTail != null && previousTail.first == tail.first
        return Triple(words.dropLast(1), if (stable) tail.second else "", tail)
    }
}
