package com.emilioeh.voicenotes.listen

import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Words of a piece: from letter [start] of paragraph [from] up to (not including) letter [end] of paragraph
 * [to]. A saved piece's paragraphs never change, so a span always means the same words, whatever the text
 * size, the font or the screen.
 */
data class Span(val from: Int, val start: Int, val to: Int, val end: Int) {
    /** The part of it in paragraph [b], which is [length] letters long; null when there's none. */
    fun inBlock(b: Int, length: Int): IntRange? {
        if (b < from || b > to) return null
        val s = if (b == from) start else 0
        val e = (if (b == to) end else length).coerceAtMost(length)
        return if (e > s) s until e else null
    }

    fun holds(b: Int, letter: Int): Boolean = place(b, letter) >= place(from, start) && place(b, letter) < place(to, end)

    /** Whether they share a word. */
    fun touches(o: Span): Boolean = place(from, start) < place(o.to, o.end) && place(o.from, o.start) < place(to, end)

    fun covers(o: Span): Boolean = place(from, start) <= place(o.from, o.start) && place(o.to, o.end) <= place(to, end)

    /** From where the first of the two begins to where the last ends. */
    fun with(o: Span): Span {
        val a = if (place(from, start) <= place(o.from, o.start)) this else o
        val z = if (place(to, end) >= place(o.to, o.end)) this else o
        return Span(a.from, a.start, z.to, z.end)
    }

    fun toJson(): JSONArray = JSONArray().put(from).put(start).put(to).put(end)

    companion object {
        fun place(block: Int, letter: Int): Long = (block.toLong() shl 32) + letter

        fun fromJson(a: JSONArray?): Span? = a?.takeIf { it.length() == 4 }?.let { Span(it.optInt(0), it.optInt(1), it.optInt(2), it.optInt(3)) }
    }
}

/** A highlight with the words it covers worked out. */
data class Kept(val moment: Moment, val span: Span) {
    val id: String get() = moment.id
}

/** Working with highlights. No Android parts beyond JSON, so it runs in plain unit tests. */
object Marks {
    private val WORD = Regex("\\S+")

    /** The words [s] covers, paragraphs parted by a line break. */
    fun text(blocks: List<Block>, s: Span): String =
        (s.from..s.to).mapNotNull { b -> blocks.getOrNull(b)?.text?.let { t -> s.inBlock(b, t.length)?.let { t.substring(it) } } }.joinToString("\n") { it.trim() }.trim()

    /** What [m] covers. One marked before highlights covered words kept its whole paragraph, so that's what it is. */
    fun spanOf(m: Moment, blocks: List<Block>): Span? {
        m.span?.let { s -> return s.takeIf { it.from in blocks.indices && it.to in blocks.indices } }
        if (m.text.isBlank()) return null
        val b = blocks.indexOfFirst { it.text.startsWith(m.text) }
        return if (b < 0) null else Span(b, 0, b, blocks[b].text.length)
    }

    /** The piece's highlights in the order they come in it. */
    fun of(moments: List<Moment>, blocks: List<Block>): List<Kept> =
        moments.mapNotNull { m -> spanOf(m, blocks)?.let { Kept(m, it) } }.sortedBy { Span.place(it.span.from, it.span.start) }

    /** Where sentence [i] is written. [sentences] are as they're said, each from the paragraph in [paragraphs]. */
    fun sentence(blocks: List<Block>, sentences: List<String>, paragraphs: List<Int>, i: Int): Span? {
        val b = paragraphs.getOrNull(i) ?: return null
        val text = blocks.getOrNull(b)?.text ?: return null
        var first = i
        while (first > 0 && paragraphs[first - 1] == b) first--
        var last = i
        while (last + 1 < paragraphs.size && paragraphs[last + 1] == b) last++
        val starts = Written.starts(text, sentences.subList(first, last + 1))
        return trimmed(text, b, starts[i - first], starts.getOrElse(i - first + 1) { text.length })
    }

    /** The sentence [s] starts in, or the one it reaches first when its paragraph has none to say. */
    fun sentenceOf(blocks: List<Block>, sentences: List<String>, paragraphs: List<Int>, s: Span): Int {
        val first = paragraphs.indexOfFirst { it >= s.from }
        if (first < 0) return maxOf(0, sentences.size - 1)
        if (paragraphs[first] != s.from) return first
        var last = first
        while (last + 1 < paragraphs.size && paragraphs[last + 1] == s.from) last++
        return first + Written.starts(blocks[s.from].text, sentences.subList(first, last + 1)).indexOfLast { it <= s.start }.coerceAtLeast(0)
    }

    /** [start] until [end] of paragraph [b], without the spaces around it. */
    fun trimmed(text: String, b: Int, start: Int, end: Int): Span {
        var s = start.coerceIn(0, text.length)
        var e = end.coerceIn(s, text.length)
        while (e > s && text[e - 1].isWhitespace()) e--
        while (s < e && text[s].isWhitespace()) s++
        return Span(b, s, b, e)
    }

    /** The word at [letter], or, on a space, the next one ([after]) or the one before. */
    fun wordAt(text: String, letter: Int, after: Boolean): IntRange? {
        val words = WORD.findAll(text).map { it.range }
        return if (after) words.firstOrNull { it.last >= letter } ?: words.lastOrNull()
        else words.lastOrNull { it.first <= letter } ?: words.firstOrNull()
    }

    /** [s] with its first or last word moved to the one at [letter] of paragraph [b]; the two ends never cross. */
    fun drag(blocks: List<Block>, s: Span, first: Boolean, b: Int, letter: Int): Span {
        val text = blocks.getOrNull(b)?.text ?: return s
        val w = wordAt(text, letter, after = first) ?: return s
        return if (first) {
            if (Span.place(b, w.first) < Span.place(s.to, s.end)) s.copy(from = b, start = w.first)
            else wordAt(blocks[s.to].text, s.end - 1, after = false)?.let { s.copy(from = s.to, start = it.first) } ?: s
        } else {
            if (Span.place(b, w.last + 1) > Span.place(s.from, s.start)) s.copy(to = b, end = w.last + 1)
            else wordAt(blocks[s.from].text, s.start, after = true)?.let { s.copy(to = s.from, end = it.last + 1) } ?: s
        }
    }

    /**
     * [m] added to (or changed in) [moments]. A highlight that runs into others becomes one with them and
     * keeps all their notes, so a longer highlight never loses a thought.
     */
    fun put(moments: List<Moment>, m: Moment, blocks: List<Block>, sentenceOf: (Span) -> Int = { m.sentence }): Pair<List<Moment>, Moment> {
        var one = m
        val others = moments.filter { it.id != m.id }
        val gone = HashSet<String>()
        var more = true
        while (more) {
            more = false
            val span = spanOf(one, blocks) ?: break
            for (o in others) {
                if (o.id in gone) continue
                val os = spanOf(o, blocks) ?: continue
                if (!os.touches(span)) continue
                val all = span.with(os)
                val ordered = listOf(o to os, one to span).sortedBy { Span.place(it.second.from, it.second.start) }.map { it.first }
                one = one.copy(
                    span = all, text = text(blocks, all), sentence = sentenceOf(all),
                    note = ordered.mapNotNull { it.note }.distinct().joinToString("\n\n").ifBlank { null },
                ).withRecordings(ordered.flatMap { it.recordings }.distinct())
                gone += o.id
                more = true
                break
            }
        }
        return (others.filter { it.id !in gone } + one) to one
    }

    /**
     * For each sentence, the letters of it (as it's said) that are highlighted, for the player, which shows
     * the words the voice says: "3" is written, "three" is said.
     */
    fun said(kept: List<Kept>, blocks: List<Block>, sentences: List<String>, paragraphs: List<Int>): Map<Int, List<IntRange>> {
        if (kept.isEmpty() || sentences.isEmpty()) return emptyMap()
        val first = HashMap<Int, Int>()
        val last = HashMap<Int, Int>()
        paragraphs.forEachIndexed { i, b -> first.getOrPut(b) { i }; last[b] = i }
        val out = HashMap<Int, List<IntRange>>()
        for (k in kept) for (b in k.span.from..k.span.to) {
            val text = blocks[b].text
            val part = k.span.inBlock(b, text.length) ?: continue
            val f = first[b] ?: continue
            val here = sentences.subList(f, last.getValue(b) + 1)
            val starts = Written.starts(text, here)
            for (j in here.indices) {
                val s = trimmed(text, b, starts[j], starts.getOrElse(j + 1) { text.length })
                val a = maxOf(part.first, s.start)
                val z = minOf(part.last + 1, s.end)
                if (z <= a) continue
                val r = spoken(text.substring(s.start, s.end), here[j], a - s.start, z - s.start) ?: continue
                out[f + j] = out[f + j].orEmpty() + listOf(r)
            }
        }
        return out
    }

    /** The letters of [said] that stand for letters [from] until [to] of [written], in whole words. */
    fun spoken(written: String, said: String, from: Int, to: Int): IntRange? {
        val w = WORD.findAll(written).toList()
        val s = WORD.findAll(said).toList()
        if (w.isEmpty() || s.isEmpty()) return null
        val a = w.indexOfFirst { it.range.last >= from }
        val z = w.indexOfLast { it.range.first < to }
        if (a < 0 || z < a) return null
        fun bare(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
        fun at(i: Int): Int {
            if (w.size == s.size) return i
            if (i == 0) return 0
            if (i == w.size - 1) return s.size - 1
            val about = i * (s.size - 1f) / (w.size - 1)
            val word = bare(w[i].value)
            val same = s.indices.filter { bare(s[it].value) == word && abs(it - about) <= abs(s.size - w.size) + 1 }
            return same.minByOrNull { abs(it - about) } ?: about.roundToInt()
        }
        val i = at(a)
        val j = at(z).coerceAtLeast(i)
        return s[i].range.first..s[j].range.last
    }
}
