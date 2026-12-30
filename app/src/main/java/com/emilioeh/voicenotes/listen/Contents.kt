package com.emilioeh.voicenotes.listen

import org.json.JSONArray
import org.json.JSONObject

/**
 * A chapter in a book's contents: the block it starts at, how deep it sits (a chapter inside a part is 1),
 * and whether it's one of the pages around the book itself ([extra]: cover, copyright, about the author).
 */
data class Chapter(val title: String, val block: Int, val level: Int = 0, val extra: Boolean = false)

/** The same, by the sentence it starts at. */
data class ChapterAt(val sentence: Int, val title: String, val level: Int = 0, val extra: Boolean = false)

/** What a piece's outline shows: the book's own contents list, or what the text itself tells when it has none. */
object Contents {

    /** Pages around a book rather than in it. */
    private val around = Regex(
        "^(cover( page)?|front cover|back cover|half[- ]?title( page)?|title( page)?|copyright.*|dedication|epigraph|frontispiece|" +
            "(table of )?contents|also by .*|also available.*|by the same author|(other )?books (by|for|in) .*|other titles.*|more (from|by|books).*|" +
            "praise( for.*)?|about (the|this) (author|illustrator|translator|publisher|book|type).*|acknowledge?ments?|colophon|imprint|credits|" +
            "(photo |image |text )?permissions|newsletter.*|sign up.*|landing page|series page|advert.*|(end)?notes|footnotes|index|bibliography|" +
            "references|further reading|glossary|list of (figures|illustrations|maps|tables)|maps?|(reading group|discussion) (guide|questions)|" +
            "(an )?excerpt.*|(a )?preview of.*|teaser.*|dedicated to.*|.*project gutenberg.*)$",
        RegexOption.IGNORE_CASE,
    )

    /** Those of them that only ever come before the first chapter: whatever stands ahead of one isn't a chapter either. */
    private val before = Regex(
        "^(cover( page)?|half[- ]?title( page)?|title page|copyright.*|dedication|(table of )?contents|also by .*|by the same author)$",
        RegexOption.IGNORE_CASE,
    )

    /** Titles that are part of the book wherever it says the book starts. */
    private val inside = Regex(
        "^(chapter|part|book|section|act|canto|volume)\\b.*|^(prologue|introduction|preface|foreword|prelude|author.s note)\\b.*|^[ivxlc]+\\b.*|^\\d+\\b.*|" +
            "^(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)$",
        RegexOption.IGNORE_CASE,
    )

    fun isAround(title: String): Boolean = around.matches(title.trim().trimEnd(':', '.'))

    /** Letters and digits only, to tell whether two titles are the same. */
    fun key(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /** [text], a short line, is the title [title], or either is the other with something left out ("One" and "Chapter One"). */
    fun same(title: String, text: String): Boolean {
        if (text.length > 120) return false
        val a = key(title); val b = key(text)
        return a.isNotEmpty() && b.isNotEmpty() && (a == b || a.endsWith(b) || b.endsWith(a) || a.startsWith(b) && b.length > 5 || b.startsWith(a) && a.length > 5)
    }

    private val small = setOf("a", "an", "and", "at", "by", "for", "from", "in", "of", "on", "or", "the", "to", "with")
    private val numbered = Regex("^((?:CHAPTER|Chapter|PART|Part|BOOK|Book)\\s+[\\w-]+[.:]?)\\s+(.+)$")
    private val captioned = Regex("^.+[.!?”\"] (CHAPTER\\s+[IVXLC\\d]+)\\.?$")
    private val roman = Regex("^(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")

    /** "THE LONG WAY DOWN" reads "The Long Way Down", like the titles around it; anything else stays as it is. */
    fun calm(title: String): String {
        val all = title.replace(Regex("\\s+"), " ").trim()
        // A picture's caption that got into the chapter's title.
        val t = captioned.find(all)?.groupValues?.get(1) ?: all
        // "Chapter II. THE SHADOW" and "CHAPTER II. The Shadow": the two halves on their own.
        numbered.find(t)?.let { m -> val (n, name) = m.destructured; if (t.any { it.isLowerCase() }) return calm(n) + " " + calm(name) }
        if (t.count { it.isLetter() } < 5 || t.any { it.isLowerCase() }) return t
        val words = t.split(' ')
        return words.mapIndexed { i, w ->
            val bare = w.trim { !it.isLetterOrDigit() }
            val afterColon = i > 0 && words[i - 1].last() in ":.–—-"
            when {
                roman.matches(bare) && bare != "I" -> w
                i > 0 && !afterColon && bare.lowercase() in small -> w.lowercase()
                else -> w.lowercase().let { l -> val k = l.indexOfFirst { it.isLetter() }; if (k < 0) l else l.substring(0, k) + l[k].uppercase() + l.substring(k + 1) }
            }
        }.joinToString(" ")
    }

    /**
     * A list as found, made tidy: in the order of the text, nothing twice, titles in one style, and the pages
     * before the first chapter and after the last one marked as extra. [bodyFrom] is where the book says its
     * text starts, if it does.
     */
    fun tidy(raw: List<Chapter>, bookTitle: String, bodyFrom: Int? = null): List<Chapter> {
        val list = raw.map { it.copy(title = calm(it.title).trimEnd('.')) }.filter { it.title.isNotBlank() }
            .sortedBy { it.block }.distinctBy { it.block to key(it.title) }
        val book = key(bookTitle)
        fun around(c: Chapter) = isAround(c.title) || key(c.title) == book
        var first = list.indexOfFirst { !around(it) && (bodyFrom == null || it.block >= bodyFrom || inside.matches(it.title)) }
        // The book's word on where it starts leaves nothing over: go by the titles alone.
        if (first < 0) first = list.indexOfFirst { !around(it) }
        if (first < 0) return list.map { it.copy(level = 0) }
        fun chapter(i: Int) = inside.matches(list[i].title)
        // Something ahead of the contents page or the copyright page: an edition, a second title.
        val page = list.take(first + 6).indexOfLast { before.matches(it.title) }
        if (page > first && (first..page).none { chapter(it) }) (page + 1..list.lastIndex).firstOrNull { !around(list[it]) }?.let { first = it }
        // The book's title in pieces, with no page of its own.
        while (first < list.lastIndex && !chapter(first) && key(list[first].title).length > 3 && key(list[first].title) in book && list[first].block == list[first + 1].block) first++
        val last = list.indexOfLast { !around(it) }
        val marked = list.mapIndexed { i, c -> c.copy(extra = i < first || i > last) }.filterIndexed { i, c ->
            // Pages with nothing of their own to read would only lead to the chapter after them.
            !(i < first && c.block >= list[first].block) && !(i in first until last && key(c.title) == book && c.block == list[i + 1].block)
        }
        val top = marked.filter { !it.extra }.minOf { it.level }
        return marked.map { it.copy(level = if (it.extra) 0 else (it.level - top).coerceIn(0, 2)) }
    }

    /** The headings in the text. [book] when it's one, where a heading that's the book's title is its title page. */
    fun ofHeadings(blocks: List<Block>, title: String, book: Boolean): List<Chapter> {
        val hs = blocks.withIndex().filter { it.value.heading }.map { (i, b) -> Chapter(b.text, i) }
        return if (book) tidy(hs, title) else hs.map { it.copy(title = it.title.trimEnd('.')) }
    }

    /**
     * The contents page printed in a book, for one with no list of its own and no headings: a line that says
     * Contents, then a run of titles that each come again later, in the same order.
     */
    fun ofPrintedPage(blocks: List<Block>, title: String): List<Chapter> {
        val at = blocks.indexOfFirst { key(it.text) in setOf("contents", "tableofcontents") }
        if (at < 0) return emptyList()
        val lines = blocks.drop(at + 1).takeWhile { it.text.length <= 80 }.take(150)
        val names = lines.map { key(it.text.replace(Regex("[ .]*\\d+$"), "")) }
        var from = at + 1 + lines.size
        // The first chapter's own title is short too, so the run can go one line into the text.
        val out = mutableListOf<Chapter>()
        var tried = 0
        for ((k, n) in names.withIndex()) {
            if (n.isEmpty()) continue
            if (k > 0 && n == names[0]) { from = minOf(from, at + 1 + k); break }
        }
        val run = names.take(from - at - 1).filter { it.isNotEmpty() }
        for (n in run) {
            tried++
            val hit = (from until blocks.size).firstOrNull { blocks[it].text.length <= 80 && key(blocks[it].text) == n } ?: continue
            out += Chapter(blocks[hit].text, hit)
            from = hit + 1
        }
        return if (out.size >= 3 && out.size * 10 >= tried * 7) tidy(out, title) else emptyList()
    }

    /** What the outline of [r] goes by: its own list, else its headings, else the contents page printed in it. */
    fun of(r: Read): List<Chapter> {
        val own = r.contents.orEmpty()
        if (own.count { !it.extra } >= 2) return own
        val book = r.url.isBlank() && r.site != "PDF" && r.site != "Shared text"
        val heads = ofHeadings(r.blocks, r.title, book)
        return when {
            heads.count { !it.extra } >= maxOf(2, own.count { !it.extra }) -> heads
            own.isNotEmpty() -> own
            else -> (if (book) ofPrintedPage(r.blocks, r.title) else emptyList()).ifEmpty { heads }
        }
    }

    /** The sentence each chapter starts at, for sentences that come from the blocks [blockOf]. */
    fun at(chapters: List<Chapter>, blockOf: IntArray): List<ChapterAt> {
        if (blockOf.isEmpty()) return emptyList()
        return chapters.mapNotNull { c ->
            // blockOf only ever goes up.
            val k = blockOf.asList().binarySearch(c.block).let { if (it >= 0) it else -it - 1 }
            var i = k
            while (i > 0 && blockOf[i - 1] == c.block) i--
            if (i < blockOf.size) ChapterAt(i, c.title, c.level, c.extra) else null
        }
    }

    /**
     * Where each block of [new] is in [old], the same book as it was saved before (-1 where it isn't), or null
     * when they aren't the same text. The app reads files a little better over time, so a few blocks may differ.
     */
    fun match(old: List<Block>, new: List<Block>): IntArray? {
        if (old.isEmpty() || new.isEmpty()) return null
        val out = IntArray(new.size) { -1 }
        var from = 0
        var hits = 0
        for (i in new.indices) {
            val t = new[i].text
            val j = (from until minOf(old.size, from + 200)).firstOrNull { old[it].text == t } ?: continue
            out[i] = j; from = j + 1; hits++
        }
        return out.takeIf { hits >= new.size * 0.8 && hits >= old.size * 0.8 }
    }

    /** [chapters] of the new copy, at the same places in the old one. */
    fun moved(chapters: List<Chapter>, where: IntArray): List<Chapter> =
        chapters.mapNotNull { c -> (c.block until where.size).firstOrNull { where[it] >= 0 }?.let { c.copy(block = where[it]) } }

    fun toJson(list: List<Chapter>): JSONArray = JSONArray().apply {
        list.forEach { c -> put(JSONObject().put("t", c.title).put("b", c.block).apply { if (c.level > 0) put("l", c.level); if (c.extra) put("x", true) }) }
    }

    fun fromJson(a: JSONArray): List<Chapter> =
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Chapter(o.getString("t"), o.getInt("b"), o.optInt("l"), o.optBoolean("x")) } }
}

/**
 * The words as they're written, beside the sentences the voice says (numbers written out, no quote marks):
 * where in the written paragraph each of its spoken sentences starts.
 */
object Written {
    private val word = Regex("\\S+")
    private fun bare(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun starts(text: String, spoken: List<String>): IntArray {
        val out = IntArray(spoken.size)
        if (spoken.size < 2 || text.isBlank()) return out
        val words = word.findAll(text).map { it.range.first to it.value }.toList()
        val names = words.map { bare(it.second) }
        val total = spoken.sumOf { it.length + 1 }.toFloat()
        var said = 0
        var prev = 0
        for (k in 1 until spoken.size) {
            said += spoken[k - 1].length + 1
            val about = said / total * text.length
            val first = word.findAll(spoken[k]).map { bare(it.value) }.filter { it.isNotEmpty() }.take(3).toList()
            // How well the words from here on fit the sentence's first ones, and whether a sentence ended just before.
            var best = -1
            var bestScore = -1e9f
            for (w in prev + 1 until words.size) {
                val at = words[w].first
                val off = kotlin.math.abs(at - about)
                if (off > 40 + text.length * 0.25f) continue
                var fit = 0
                var j = w
                for (f in first) { while (j < names.size && names[j].isEmpty()) j++; if (j < names.size && names[j] == f) fit++; j++ }
                val ends = words[w - 1].second.trimEnd('"', '\'', '”', '’', ')', ']').lastOrNull()?.let { it in ".!?…:;" } == true
                val score = fit * 60f + (if (ends) 50f else 0f) - off
                if (score > bestScore) { bestScore = score; best = w }
            }
            if (best < 0) best = (prev + 1).coerceAtMost(words.size - 1)
            prev = best
            out[k] = words[best].first
        }
        return out
    }
}
