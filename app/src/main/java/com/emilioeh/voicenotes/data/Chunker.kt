package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Block

/** Where a passage came from inside its recording or reading. */
enum class ChunkPart { TRANSCRIPT, NOTES, TEXT }

/**
 * One passage of a recording or a reading, small enough to stand for one idea in a search.
 * [startMs] is where it starts in a recording's audio; [block] the first paragraph of a reading;
 * [section] the notes section ("Overview", "Decisions") for notes.
 */
data class Chunk(
    val text: String,
    val part: ChunkPart,
    val startMs: Long = -1,
    val block: Int = -1,
    val page: Int = 0,
    val section: String? = null,
)

/**
 * Cuts recordings and readings into passages of about [TARGET_WORDS] words for the search index.
 * Passages end where a speaker's turn or a paragraph ends, so each reads whole. No Android parts.
 */
object Chunker {
    /** Bumped when passages are cut differently, so recordings are read again. */
    const val VERSION = 2
    const val TARGET_WORDS = 130
    const val MAX_WORDS = 220
    /** A short last turn is repeated at the start of the next passage, so an answer split over the cut is still found. */
    private const val CARRY_WORDS = 40

    private val SENTENCE_END = Regex("(?<=[.!?])\\s+")
    private val SPACE = Regex("\\s+")

    fun words(s: String): Int = s.split(SPACE).count { it.isNotBlank() }

    /** Transcript passages, each line "Name: words", plus passages of the notes. */
    fun recording(
        segments: List<Segment>,
        names: Map<Int, String>,
        notes: Map<OutputType, String>,
    ): List<Chunk> = transcript(segments, names) + notes(notes)

    fun transcript(segments: List<Segment>, names: Map<Int, String>): List<Chunk> {
        // Long turns split at sentence ends, so no passage grows past the limit.
        val pieces = segments.filter { it.text.isNotBlank() }.flatMap { s -> splitLong(s) }
        if (pieces.isEmpty()) return emptyList()
        val hasSpeakers = pieces.any { it.speaker >= 0 }
        fun who(s: Segment) = if (!hasSpeakers || s.speaker < 0) null else Speakers.name(s.speaker, names)

        val out = ArrayList<Chunk>()
        var cur = ArrayList<Segment>()
        var count = 0
        var fresh = 0 // segments in cur that no passage holds yet
        fun flush() {
            if (cur.isEmpty()) return
            out += Chunk(lines(cur, ::who), ChunkPart.TRANSCRIPT, startMs = cur.first().startMs)
            val last = cur.last()
            val lastWords = words(last.text)
            cur = ArrayList()
            count = 0
            fresh = 0
            if (lastWords <= CARRY_WORDS) { cur += last; count = lastWords }
        }
        for (s in pieces) {
            val w = words(s.text)
            if (count > 0 && count + w > MAX_WORDS) flush()
            cur += s
            fresh++
            count += w
            if (count >= TARGET_WORDS) flush()
        }
        if (fresh > 0) {
            out += Chunk(lines(cur, ::who), ChunkPart.TRANSCRIPT, startMs = cur.first().startMs)
        }
        return out
    }

    private fun lines(segs: List<Segment>, who: (Segment) -> String?): String {
        val sb = StringBuilder()
        var lastWho: String? = "\u0000"
        for (s in segs) {
            val w = who(s)
            if (w != lastWho) {
                if (sb.isNotEmpty()) sb.append('\n')
                if (w != null) sb.append(w).append(": ")
                lastWho = w
            } else {
                sb.append(' ')
            }
            sb.append(s.text.trim())
        }
        return sb.toString()
    }

    private fun splitLong(s: Segment): List<Segment> {
        if (words(s.text) <= MAX_WORDS) return listOf(s)
        val parts = packSentences(s.text)
        val total = s.text.length.coerceAtLeast(1)
        var at = 0
        return parts.map { p ->
            val start = s.startMs + (s.endMs - s.startMs) * at / total
            at += p.length
            Segment(start, s.endMs, p, s.speaker)
        }
    }

    /** Sentences packed into runs of about [TARGET_WORDS] words. */
    private fun packSentences(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var n = 0
        for (sentence in text.trim().split(SENTENCE_END).flatMap { hardSplit(it) }) {
            val w = words(sentence)
            if (n > 0 && n + w > MAX_WORDS) { out += sb.toString(); sb.setLength(0); n = 0 }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(sentence)
            n += w
            if (n >= TARGET_WORDS) { out += sb.toString(); sb.setLength(0); n = 0 }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    /** A "sentence" with no full stop for hundreds of words (speech often has none) is cut by words. */
    private fun hardSplit(sentence: String): List<String> {
        val ws = sentence.split(SPACE).filter { it.isNotBlank() }
        if (ws.size <= MAX_WORDS) return listOf(sentence)
        return ws.chunked(TARGET_WORDS).map { it.joinToString(" ") }
    }

    /** The notes, by section, without the quoted source lines (those are in the transcript already). */
    fun notes(notes: Map<OutputType, String>): List<Chunk> {
        val out = ArrayList<Chunk>()
        val order = listOf(OutputType.SUMMARY, OutputType.DECISIONS, OutputType.AGREEMENTS, OutputType.TODOS)
        for (type in order) {
            val md = notes[type] ?: continue
            if (type == OutputType.AGREEMENTS && notes[OutputType.DECISIONS] != null) continue
            var section: String = type.label
            val body = ArrayList<String>()
            fun flush() {
                val lines = body.filter { it.isNotBlank() }
                body.clear()
                if (lines.isEmpty()) return
                for (text in packLines(lines)) out += Chunk(text, ChunkPart.NOTES, section = section)
            }
            for (raw in md.lines()) {
                val line = raw.trim()
                if (line.startsWith(">")) continue
                if (isFiller(line)) continue
                if (line.startsWith("#")) {
                    flush()
                    section = line.trimStart('#').trim().ifBlank { type.label }
                    continue
                }
                body += line.removePrefix("- [ ] ").removePrefix("- [x] ").removePrefix("- [X] ")
            }
            flush()
        }
        return out
    }

    /** The "_Made with <model>_" stamp and "No to-dos."-style empty sections: the same in every recording. */
    fun isFiller(line: String): Boolean {
        val t = line.trim()
        if (Regex("^_Made with [^_]*_$").matches(t)) return true
        val bare = t.trimEnd('.').trim()
        return listOf("No action items", "No agreements", "No decisions", "No to-dos").any { bare.equals(it, true) }
    }

    private fun packLines(lines: List<String>): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var n = 0
        for (l in lines.flatMap { if (words(it) > MAX_WORDS) packSentences(it) else listOf(it) }) {
            val w = words(l)
            if (n > 0 && n + w > MAX_WORDS) { out += sb.toString(); sb.setLength(0); n = 0 }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(l)
            n += w
            if (n >= TARGET_WORDS) { out += sb.toString(); sb.setLength(0); n = 0 }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    /** Passages of a page, PDF or book: paragraphs packed together, each under its heading. */
    fun reading(blocks: List<Block>): List<Chunk> {
        val out = ArrayList<Chunk>()
        var heading: String? = null
        val sb = StringBuilder()
        var n = 0
        var first = -1
        var page = 0
        fun flush() {
            if (sb.isEmpty()) return
            val text = (heading?.let { "$it\n" } ?: "") + sb.toString()
            out += Chunk(text, ChunkPart.TEXT, block = first, page = page)
            sb.setLength(0); n = 0; first = -1
        }
        blocks.forEachIndexed { i, b ->
            val t = b.text.trim()
            if (t.isEmpty()) return@forEachIndexed
            if (b.heading) { flush(); heading = t; return@forEachIndexed }
            for (p in if (words(t) > MAX_WORDS) packSentences(t) else listOf(t)) {
                val w = words(p)
                if (n > 0 && n + w > MAX_WORDS) flush()
                if (first < 0) { first = i; page = b.page }
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(p)
                n += w
                if (n >= TARGET_WORDS) flush()
            }
        }
        flush()
        return out
    }
}
