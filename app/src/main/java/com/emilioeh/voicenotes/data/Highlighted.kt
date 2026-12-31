package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.listen.Read
import java.util.UUID

/**
 * Lines the person highlighted, as key points for insights. The words and the place are theirs; the language
 * model only says in one plain sentence what idea is in them, so they can be compared with everything else.
 * They go in ahead of what the model finds by itself: a book has more pages than it reads.
 *
 * No Android parts, so it runs in plain unit tests.
 */
object Highlighted {

    /** One highlight. [id] changes when its words or its note do, so only new and changed ones are read again. */
    data class Line(
        val id: String,
        val text: String,
        /** The paragraph it starts in. */
        val block: Int,
        val before: String = "",
        val after: String = "",
        /** What the person wrote or said about it. */
        val note: String = "",
    )

    /** Shorter than this, in words, and without a note, there's no idea to find in it. */
    const val FEWEST_WORDS = 4
    /** Highlights put into words in one question. */
    const val BATCH = 6
    /** Letters of the text around a highlight the model sees on each side. */
    const val AROUND = 200
    /** Letters of a highlight the model sees; one can run over pages. */
    const val LONGEST = 700
    /** Letters of a highlight kept with the idea, to show and to go back to. */
    const val QUOTE = 600

    /** [r]'s highlights, in the order they come in it. [said] gives the words of a recording made about one. */
    fun of(r: Read, said: (String) -> String?): List<Line> = Marks.of(r.moments, r.blocks).mapNotNull { k ->
        val text = Marks.text(r.blocks, k.span).ifBlank { k.moment.text }.trim()
        val note = (listOfNotNull(k.moment.note) + k.moment.recordings.mapNotNull(said)).joinToString(" ") { it.trim() }.trim()
        if (text.isEmpty() || Links.wordCount(text) < FEWEST_WORDS && note.isEmpty()) return@mapNotNull null
        val s = k.span
        val before = r.blocks.getOrNull(s.from)?.text?.take(s.start)?.trim().orEmpty().ifEmpty { r.blocks.getOrNull(s.from - 1)?.text?.trim().orEmpty() }
        val after = r.blocks.getOrNull(s.to)?.text?.drop(s.end)?.trim().orEmpty().ifEmpty { r.blocks.getOrNull(s.to + 1)?.text?.trim().orEmpty() }
        val id = UUID.nameUUIDFromBytes("${s.from}\u0000$text\u0000$note".toByteArray()).toString()
        Line(id, text, s.from, tail(before), head(after), head(note, 300))
    }

    private fun tail(t: String) = if (t.length <= AROUND) t else "\u2026" + t.takeLast(AROUND).substringAfter(' ')
    private fun head(t: String, most: Int = AROUND) = if (t.length <= most) t else t.take(most).substringBeforeLast(' ') + "\u2026"

    const val SYSTEM = "You say in plain words what idea is in a line someone highlighted while reading. You only use what the text says."

    fun prompt(lines: List<Line>): String = buildString {
        append("Someone highlighted each numbered line below while reading. The text before and after it is only there to help you understand it.\n\n")
        lines.forEachIndexed { i, l ->
            append(i + 1).append(". Highlighted: \"").append(flat(head(l.text, LONGEST))).append("\"\n")
            if (l.before.isNotEmpty()) append("   Before it: \"").append(flat(l.before)).append("\"\n")
            if (l.after.isNotEmpty()) append("   After it: \"").append(flat(l.after)).append("\"\n")
            if (l.note.isNotEmpty()) append("   The reader's own note: \"").append(flat(l.note)).append("\"\n")
        }
        append("\nFor each, write the idea in the highlighted words as one plain sentence of 25 words or fewer that makes sense on its own: ")
        append("say who or what is meant instead of \"he\", \"she\", \"it\" or \"this\". If there is a note, let it guide which idea you write. ")
        append("If the highlighted words hold no idea at all (only a name, a date, a description of a scene, or something that happens in a story), write NONE.\n\n")
        append("Answer with one line per number, in order, in this exact form:\n")
        append("1 | the idea\n2 | NONE\n")
    }

    private val ANSWER = Regex("""^\s*\**\s*(\d+)\s*\**\s*[|.):-]+\s*(.*)$""")

    /**
     * The idea in each of [lines], or null where there is none. One the model skipped keeps its own words, so
     * it's neither lost nor asked about again every night.
     */
    fun parse(reply: String, lines: List<Line>): List<String?> {
        val out = arrayOfNulls<String>(lines.size)
        val told = HashSet<Int>()
        for (raw in reply.lines()) {
            val m = ANSWER.find(raw) ?: continue
            val n = (m.groupValues[1].toIntOrNull() ?: continue) - 1
            if (n !in lines.indices || n in told) continue
            val idea = m.groupValues[2].trim().trim('"', '*', '\u201c', '\u201d', '|').trim()
            if (Regex("""^none\b""", RegexOption.IGNORE_CASE).containsMatchIn(idea)) { told += n; continue }
            if (idea.length < 12) continue
            told += n
            out[n] = idea.trimEnd('.') + "."
        }
        return lines.indices.map { i -> if (i in told) out[i] else head(flat(lines[i].text), 200) }
    }

    fun point(source: String, l: Line, idea: String) = Links.Point(source, idea, head(flat(l.text), QUOTE), block = l.block, mine = true)

    /** Whether [p] is in highlighted words. One made from a highlight that was made shorter since still is. */
    fun holds(highlights: List<String>, p: Links.Point): Boolean {
        val q = Links.squash(p.quote.removeSuffix("\u2026"))
        if (q.isEmpty()) return false
        return highlights.any { h ->
            val t = Links.squash(h)
            t.contains(q) || p.mine && Links.wordCount(t) >= FEWEST_WORDS && q.contains(t)
        }
    }

    private fun flat(t: String) = t.replace(Regex("""\s+"""), " ").trim()
}
