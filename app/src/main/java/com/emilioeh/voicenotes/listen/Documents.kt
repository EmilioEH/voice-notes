package com.emilioeh.voicenotes.listen

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * PDF and EPUB files turned into text to listen to. Plain Kotlin (the PDF's text comes from the
 * caller page by page), so the cleanup can be tested off the phone.
 */
object Documents {

    enum class Kind { PDF, EPUB }

    /** What a file is, from its first bytes, its type or its name. */
    fun kindOf(head: ByteArray, mime: String?, name: String?): Kind? = when {
        head.size >= 4 && String(head, 0, 4, Charsets.ISO_8859_1) == "%PDF" -> Kind.PDF
        mime == "application/pdf" || name?.endsWith(".pdf", true) == true -> Kind.PDF
        mime == "application/epub+zip" || name?.endsWith(".epub", true) == true -> Kind.EPUB
        head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> Kind.EPUB
        else -> null
    }

    fun titleFromName(name: String?): String? =
        name?.substringAfterLast('/')?.substringBeforeLast('.')?.replace('_', ' ')?.trim()?.ifBlank { null }

    // ---------------------------------------------------------------- EPUB

    /** Chapters of a book in reading order, skipping notes, index, copyright and the like. */
    fun epub(bytes: ByteArray, fallbackTitle: String?): Article {
        val files = HashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val data = z.readBytes()
                total += data.size
                if (files.size > 5000 || total > 400L * 1024 * 1024) throw IllegalStateException("That book is too big to read.")
                files[e.name] = data
            }
        }
        fun xml(path: String) = files[path]?.let { Jsoup.parse(String(it, Charsets.UTF_8), "", Parser.xmlParser()) }
        val container = xml("META-INF/container.xml") ?: throw IllegalStateException("That file isn't an EPUB book.")
        val opfPath = container.selectFirst("rootfile")?.attr("full-path")?.ifBlank { null }
            ?: throw IllegalStateException("That EPUB has no table of contents.")
        val opf = xml(opfPath) ?: throw IllegalStateException("That EPUB is missing its contents file.")
        val base = opfPath.substringBeforeLast('/', "")
        val title = opf.select("*").firstOrNull { it.tagName().equals("dc:title", true) }?.text()?.trim()?.ifBlank { null }
            ?: fallbackTitle ?: "Book"
        val author = opf.select("*").firstOrNull { it.tagName().equals("dc:creator", true) }?.text()?.trim()?.ifBlank { null }
        val hrefs = opf.select("manifest > item").associate { it.attr("id") to it.attr("href") }
        val spine = opf.select("spine > itemref").filter { it.attr("linear") != "no" }.mapNotNull { hrefs[it.attr("idref")] }

        fun pageAt(path: String) = files[path]?.let { Jsoup.parse(String(it, Charsets.UTF_8)) }
        val entries = tableOfContents(opf, base, ::pageAt, ::xml)
        val body = bodyStart(opf, base, ::pageAt)
        // A page that only lists the chapters isn't read out: the outline is for that.
        val listPages = opf.select("guide > reference").filter { it.attr("type").equals("toc", true) }.map { resolve(base, it.attr("href")) }.toSet()

        val aroundPages = aroundPages(opf, base, ::pageAt)

        val blocks = mutableListOf<Block>()
        val chapters = mutableListOf<Chapter>()
        val opens = mutableListOf<Chapter>() // how each file starts, for a book with no list and no headings
        val waiting = mutableListOf<Chapter>() // chapters on a page with no text of its own (a picture, or only "Part One")
        var bodyFrom: Int? = null
        var page = 0
        for (href in spine) {
            val path = resolve(base, href)
            // The book can start on a page that has nothing to read, like one that only says "Part One".
            if (body == path && bodyFrom == null) bodyFrom = blocks.size
            val doc = pageAt(path) ?: continue
            val here = entries.filter { it.path == path }
            if (path in listPages && here.none { it.frag != null || !isBackMatter(it.title) }) continue
            // Every element's place in the file, before anything is taken out: chapters can start at any of them.
            val order = java.util.IdentityHashMap<Element, Int>()
            fun number(e: Element, from: Int): Int {
                order[e] = from
                var next = from + 1
                for (c in e.children()) next = number(c, next)
                return next
            }
            number(doc.body(), 0)
            val anchors = here.mapNotNull { it.frag }.toSet().associateWith { f -> doc.getElementById(f) ?: doc.body().allElements.firstOrNull { it.attr("name") == f } }
                .mapValues { (_, e) -> e?.let { order[it] } }
            // What the file says each of its chapters is: a colophon, a dedication, the notes.
            val whole = doc.body()
            fun kinds(at: Element?): Set<String> {
                val from = at ?: whole.children().singleOrNull() ?: whole
                return (listOf(from) + from.parents()).flatMap { (it.attr("epub:type") + " " + it.attr("role").removePrefix("doc-")).lowercase().split(' ') }.toSet()
            }
            val aside = here.associateWith { e -> kinds(e.frag?.let { f -> doc.getElementById(f) }).any { it in aroundKinds } || e.frag == null && path in aroundPages }
            doc.select("script, style, nav, aside, sup, svg, img, table, figure, figcaption, rt, rp").remove()
            // The printed book's page numbers, where the file marks them: each paragraph keeps the page it starts on.
            val pages = java.util.IdentityHashMap<Element, Int>()
            for (el in whole.allElements) {
                if (isPageMark(el)) { pageNumberOf(el)?.let { page = it }; continue }
                if (page > 0) pages[el] = page
            }
            doc.allElements.filter { isNoteOrPageMark(it) }.forEach { it.remove() }
            val found = chapterBlocks(whole, title, pages, order)
            val chapter = found.map { it.first }
            if (chapter.none { !it.heading }) { here.mapTo(waiting) { Chapter(it.title, 0, it.level, aside[it] == true) }; continue }
            waiting.mapTo(chapters) { it.copy(block = blocks.size) }
            waiting.clear()
            for (e in here) {
                val at = e.frag?.let { anchors[it] }?.let { o -> found.indexOfFirst { (_, end) -> end >= o }.let { if (it < 0) found.size else it } } ?: 0
                chapters += Chapter(e.title, blocks.size + at, e.level, aside[e] == true)
            }
            if (chapter.size > 1 && chapter[0].text.length <= 60) opens += Chapter(chapter[0].text, blocks.size)
            blocks += chapter
        }
        if (blocks.isEmpty()) throw IllegalStateException("No readable text was found in that book.")
        val own = Contents.tidy(chapters.filter { it.block < blocks.size }, title, bodyFrom, blocks, author.orEmpty())
        val contents = when {
            own.count { !it.extra } >= 2 || blocks.count { it.heading } >= 2 || opens.size < 3 -> own
            else -> Contents.tidy(opens, title, bodyFrom, blocks, author.orEmpty())
        }
        return Article(title, author ?: "EPUB book", blocks, contents)
    }

    /** A line of a book's contents list: where it goes, as a file and a spot in it. */
    private class Entry(val title: String, val path: String, val frag: String?, val level: Int)

    private fun entry(title: String, base: String, href: String, level: Int): Entry =
        Entry(title, resolve(base, href), href.substringAfter('#', "").ifBlank { null }?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }, level)

    /** The book's own contents list: the newer kind (a page with a nav) first, then the older one (an ncx file). */
    private fun tableOfContents(opf: Element, base: String, page: (String) -> org.jsoup.nodes.Document?, xml: (String) -> org.jsoup.nodes.Document?): List<Entry> {
        val items = opf.select("manifest > item")
        items.firstOrNull { "nav" in it.attr("properties").split(' ') }?.let { item ->
            val path = resolve(base, item.attr("href"))
            val from = path.substringBeforeLast('/', "")
            val navs = page(path)?.select("nav").orEmpty()
            val nav = navs.firstOrNull { "toc" in (it.attr("epub:type") + " " + it.attr("role").removePrefix("doc-")).split(' ') }
                ?: navs.firstOrNull { it.attr("epub:type").isBlank() }
            val out = mutableListOf<Entry>()
            fun walk(list: Element, level: Int) {
                for (li in list.children().filter { it.tagName() == "li" }) {
                    val sub = li.children().firstOrNull { it.tagName() == "ol" || it.tagName() == "ul" }
                    val label = li.children().firstOrNull { it !== sub }
                    val link = label?.let { if (it.tagName() == "a") it else it.selectFirst("a[href]") }?.attr("href")?.ifBlank { null }
                        // A part with no page of its own starts where its first chapter does.
                        ?: sub?.selectFirst("a[href]")?.attr("href")
                    if (label != null && link != null) out += entry(label.text(), from, link, level)
                    sub?.let { walk(it, level + 1) }
                }
            }
            nav?.selectFirst("ol, ul")?.let { walk(it, 0) }
            if (out.isNotEmpty()) return out
        }
        val id = opf.selectFirst("spine")?.attr("toc")
        val ncx = items.firstOrNull { !id.isNullOrBlank() && it.attr("id") == id } ?: items.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" } ?: return emptyList()
        val path = resolve(base, ncx.attr("href"))
        val from = path.substringBeforeLast('/', "")
        val out = mutableListOf<Entry>()
        fun Element.named(n: String) = children().filter { it.tagName().substringAfterLast(':').equals(n, true) }
        fun walk(e: Element, level: Int) {
            for (p in e.named("navPoint")) {
                val name = p.named("navLabel").firstOrNull()?.text().orEmpty()
                val src = p.named("content").firstOrNull()?.attr("src").orEmpty()
                if (src.isNotBlank()) out += entry(name, from, src, level)
                walk(p, level + 1)
            }
        }
        xml(path)?.allElements?.firstOrNull { it.tagName().substringAfterLast(':').equals("navMap", true) }?.let { walk(it, 0) }
        return out
    }

    /** What EPUB files call the pages around a book, on the pages themselves or in their guide to them. */
    private val aroundKinds = setOf(
        "cover", "titlepage", "title-page", "halftitlepage", "copyright-page", "imprint", "imprimatur", "colophon", "dedication", "epigraph", "toc", "landmarks",
        "loi", "lot", "loa", "lov", "page-list", "index", "endnotes", "rearnotes", "footnotes", "notes", "bibliography", "glossary", "credits", "credit",
        "other-credits", "contributors", "acknowledgments", "acknowledgements", "acknowledgement", "errata", "seriespage", "frontispiece", "promotional-copy",
    )

    private fun aroundPages(opf: Element, base: String, page: (String) -> org.jsoup.nodes.Document?): Set<String> {
        val out = mutableSetOf<String>()
        opf.select("guide > reference").filter { it.attr("type").lowercase() in aroundKinds }.forEach { out += resolve(base, it.attr("href")) }
        opf.select("manifest > item").firstOrNull { "nav" in it.attr("properties").split(' ') }?.let { item ->
            val path = resolve(base, item.attr("href"))
            page(path)?.select("nav a[href][epub:type]")?.filter { a -> a.attr("epub:type").lowercase().split(' ').any { it in aroundKinds } && '#' !in a.attr("href") }
                ?.forEach { out += resolve(path.substringBeforeLast('/', ""), it.attr("href")) }
        }
        return out
    }

    /** Where the book says its text starts, past the cover and the front pages. */
    private fun bodyStart(opf: Element, base: String, page: (String) -> org.jsoup.nodes.Document?): String? {
        opf.select("manifest > item").firstOrNull { "nav" in it.attr("properties").split(' ') }?.let { item ->
            val path = resolve(base, item.attr("href"))
            page(path)?.select("nav a[href]")?.firstOrNull { "bodymatter" in it.attr("epub:type").split(' ') }
                ?.let { return resolve(path.substringBeforeLast('/', ""), it.attr("href")) }
        }
        return opf.select("guide > reference").firstOrNull { it.attr("type").lowercase() in setOf("text", "start", "bodymatter") }
            ?.let { resolve(base, it.attr("href")) }
    }

    private fun resolve(base: String, href: String): String {
        val raw = java.net.URLDecoder.decode(href.substringBefore('#'), "UTF-8")
        val parts = (if (base.isEmpty()) raw else "$base/$raw").split('/')
        val out = ArrayDeque<String>()
        for (p in parts) when (p) {
            "", "." -> {}
            ".." -> out.removeLastOrNull()
            else -> out.addLast(p)
        }
        return out.joinToString("/")
    }

    /** A printed page's number. Never something with text in it: files also call the chapter that starts on a new page by such names. */
    private fun isPageMark(e: Element): Boolean {
        val type = (e.attr("epub:type") + " " + e.attr("role")).lowercase()
        val named = type.contains("pagebreak") || Regex("\\b(pagenum|page-?number|page-?break)\\b").containsMatchIn(e.className().lowercase())
        return named && e.text().length <= 24
    }

    /** The printed page a page mark starts, from its label, title or id ("page12", "p12"); null for roman numerals. */
    internal fun pageNumberOf(e: Element): Int? {
        for (s in listOf(e.attr("aria-label"), e.attr("title"), e.text(), e.id())) {
            val m = Regex("^\\D{0,8}?(\\d{1,4})$").find(s.trim()) ?: continue
            return m.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        }
        return null
    }

    private fun isNoteOrPageMark(e: Element): Boolean {
        val type = (e.attr("epub:type") + " " + e.attr("role")).lowercase()
        if (Regex("footnote|endnote|rearnote|noteref|doc-backlink").containsMatchIn(type)) return true
        return Regex("\\b(footnotes?|endnotes?)\\b").containsMatchIn(e.className().lowercase()) || isPageMark(e)
    }

    private val backMatter = Regex(
        "^(notes|endnotes|footnotes|references|bibliography|works cited|index|copyright.*|acknowledg(e)?ments|" +
            "contents|table of contents|also by .*|about the authors?|about the publisher|other books by .*)$",
        RegexOption.IGNORE_CASE,
    )

    private fun isBackMatter(h: String) = backMatter.matches(h.trim().trimEnd(':', '.'))

    /** Tags that sit inside a line; any other one starts its own. */
    private val inLine = setOf(
        "a", "abbr", "acronym", "b", "bdi", "bdo", "big", "cite", "code", "data", "del", "dfn", "em", "font", "i", "ins", "kbd", "label", "mark", "q",
        "rb", "ruby", "s", "samp", "small", "span", "strike", "strong", "sub", "time", "tt", "u", "var", "wbr",
    )

    private val listHeads = Regex("^(table of |list of )?(contents|illustrations|figures|tables)$|^index$|^copyright.*$", RegexOption.IGNORE_CASE)

    /**
     * Everything there is to read in [root], whatever tags it's in, each with the last place in the file (from
     * [order]) it reaches. Lists of chapters and notes at the back are left out.
     */
    private fun chapterBlocks(root: Element, bookTitle: String, pages: Map<Element, Int>, order: Map<Element, Int>): List<Pair<Block, Int>> {
        class Found(val block: Block, val end: Int, val level: Int) // level: 1 to 4 for a heading, 0 for text
        val all = mutableListOf<Found>()
        val line = StringBuilder()
        var reached = 0
        fun flush(holder: Element, level: Int) {
            val text = clean(line.toString().replace(Regex("\\s+"), " ").trim())
            line.clear()
            if (text.isBlank() || level == 0 && ArticleText.isBoilerplate(text)) return
            all += Found(Block(text, heading = level > 0, page = pages[holder] ?: 0), reached, level)
        }
        fun walk(e: Element, holder: Element, level: Int) {
            order[e]?.let { reached = maxOf(reached, it) }
            for (n in e.childNodes()) when {
                n is org.jsoup.nodes.TextNode -> {
                    // Lines typed out as they stand, like a poem's: an empty one starts a new paragraph.
                    if (holder.tagName() == "pre") n.wholeText.split(Regex("\\n[ \\t]*\\n")).forEachIndexed { i, t -> if (i > 0) flush(holder, level); line.append(t) }
                    else line.append(n.wholeText)
                }
                n !is Element -> Unit
                n.tagName() == "br" -> line.append(' ')
                n.tagName() == "math" || n.tagName().endsWith(":math") -> line.append(n.text()) // its pieces are one formula
                n.tagName() in inLine -> walk(n, holder, level)
                else -> {
                    // A heading stays one line, however it's put together.
                    val h = if (level > 0) level else n.tagName().takeIf { it.matches(Regex("h[1-4]")) }?.last()?.digitToInt() ?: 0
                    if (level > 0) { line.append(' '); walk(n, holder, level); line.append(' ') }
                    else { flush(holder, 0); walk(n, n, h); flush(n, h) }
                }
            }
        }
        walk(root, root, 0)
        flush(root, 0)

        val out = mutableListOf<Found>()
        var skip = 0 // the level of the heading whose part is being left out
        var headed = false
        for (f in all) {
            if (f.level > 0) {
                val list = listHeads.matches(f.block.text.trim().trimEnd(':', '.')) || !headed && isBackMatter(f.block.text)
                if (list) { if (skip == 0 || f.level <= skip) skip = f.level }
                else if (skip > 0 && f.level <= skip) skip = 0
                headed = true
                if (list) continue
                if (f.block.text.equals(bookTitle, ignoreCase = true) && out.isEmpty()) continue
            }
            if (skip == 0) out += f
        }
        return out.filterIndexed { i, f -> f.level == 0 || i + 1 < out.size && out[i + 1].level == 0 }.map { it.block to it.end }
    }

    // ---------------------------------------------------------------- PDF

    private val pageNumber = Regex(
        "^(page\\s*)?[-–—]?\\s*(\\d{1,4}|[ivxlcdm]{1,7})\\s*[-–—]?(\\s*(of|/)\\s*\\d{1,4})?$",
        RegexOption.IGNORE_CASE,
    )
    private val footnoteLine = Regex("^(\\d{1,3}|[*†‡§¶])\\s?[A-Z(“\"]")
    private val numberedHeading = Regex("^((\\d+(\\.\\d+)*\\.?)|chapter \\w+|part \\w+|section \\d+|appendix \\w*)\\s*\\S.*$", RegexOption.IGNORE_CASE)

    /**
     * Turns a PDF's text, one string per page, into paragraphs and headings to read aloud:
     * page numbers, running headers and footers, footnotes and the references at the end are left
     * out, words split across lines are joined, and citation marks are removed.
     */
    fun pdf(pages: List<String>, infoTitle: String?, fallbackTitle: String?, marks: List<PdfText.Mark> = emptyList(), sizes: List<List<Float>> = emptyList()): Article {
        /** A printed line and how big its letters are (0 when that isn't known). */
        class Line(val text: String, val size: Float)
        val pageLines = pages.mapIndexed { p, t ->
            t.replace("\r", "").split('\n').mapIndexed { k, l -> Line(l.replace(Regex("[ \\t ]+"), " ").trim(), sizes.getOrNull(p)?.getOrNull(k) ?: 0f) }
        }
        // The size most of the text is in. What stands out from it is a title.
        val body = HashMap<Float, Int>().also { m -> pageLines.flatten().forEach { l -> if (l.size > 0) m[l.size] = (m[l.size] ?: 0) + l.text.length } }.maxByOrNull { it.value }?.key ?: 0f
        fun big(l: Line) = body > 0 && l.size >= body * 1.12f && l.text.count { it.isLetterOrDigit() } >= 1

        // Running headers and footers: the same line (numbers aside) near the top or bottom of many pages.
        fun key(s: String) = s.lowercase().replace(Regex("\\d+|\\b[ivxl]{2,}\\b"), "#").replace(Regex("\\s+"), if (spaced.containsMatchIn(s)) "" else " ").replace(Regex("#+"), "#")
        val repeated = HashSet<String>()
        if (pageLines.size >= 3) {
            val counts = HashMap<String, Int>()
            val atEdge = HashMap<String, Int>() // the very first and last lines
            val ways = HashMap<String, MutableSet<String>>() // how each is written, numbers and all
            for (lines in pageLines) {
                val ne = lines.map { it.text }.filter { it.isNotEmpty() }
                val near = (ne.take(3) + ne.takeLast(3)).toSet()
                near.forEach { ways.getOrPut(key(it)) { HashSet() } += it }
                near.map(::key).toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 }
                listOfNotNull(ne.firstOrNull(), ne.lastOrNull()).map(::key).toSet().forEach { atEdge[it] = (atEdge[it] ?: 0) + 1 }
            }
            // "Chapter 3", another number each time, is where the chapters start instead.
            fun label(k: String) = chapterLabel.matches(k) && ways[k]!!.size == counts[k]
            val need = maxOf(2, (pageLines.size * 0.4).toInt())
            counts.filter { (k, n) -> n >= need && k.length < 120 && !label(k) }.keys.forEach { repeated += it }
            // A chapter's name over each of its pages.
            atEdge.filter { (k, n) -> n >= 3 && k.length < 120 && k.any { it.isLetter() } && !label(k) }.keys.forEach { repeated += it }
        }

        // Each page's lines, without page numbers, running lines and footnotes at the bottom.
        val stream = mutableListOf<Line>() // "" marks a paragraph break
        val firstSeen = HashSet<String>()
        for (lines in pageLines) {
            // A running line stays the first time when it's set big: that's the title it runs from.
            val kept = lines.filter { it.text.isEmpty() || !dotted.containsMatchIn(it.text) && !pageNumber.matches(it.text) && (key(it.text) !in repeated || big(it) && firstSeen.add(key(it.text))) }.toMutableList()
            while (kept.isNotEmpty() && kept.last().text.isEmpty()) kept.removeAt(kept.lastIndex)
            // Footnotes: a run of marked lines (and their continuations) at the foot of the page,
            // numbered upwards. A short marked line without a full stop is a numbered heading instead.
            val nonEmpty = kept.withIndex().filter { it.value.text.isNotEmpty() }
            var cut = -1
            var lastNumber = Int.MAX_VALUE
            var continuation = 0
            for (k in nonEmpty.indices.reversed().take(12)) {
                if (big(nonEmpty[k].value)) break
                val v = nonEmpty[k].value.text
                if (footnoteLine.containsMatchIn(v) && !(v.length < 40 && v.last() !in ".!?)")) {
                    val n = Regex("^\\d+").find(v)?.value?.toInt()
                    if (n != null && n >= lastNumber) break
                    if (n != null) lastNumber = n
                    cut = nonEmpty[k].index
                    continuation = 0
                } else if (++continuation > 2) break
            }
            if (cut > 0 && nonEmpty.count { it.index < cut } >= 4) while (kept.size > cut) kept.removeAt(kept.lastIndex)
            stream += kept
            stream += Line("\u0000", 0f) // page break: a paragraph may carry on over it
        }

        val textLines = stream.map { it.text }.filter { it.length > 20 && it != "\u0000" }
        val typical = textLines.map { it.length }.sorted().let { if (it.isEmpty()) 60 else it[it.size / 2] }
        val isEnd = { s: String -> s.last() in ".!?:\"”’)" }

        /** [afterBreak]: the line comes at the start of a paragraph. */
        fun looksLikeHeading(line: String, afterBreak: Boolean, next: String?): Boolean {
            if (!afterBreak || line.length > 90 || line.last() in ".,;" || line.split(' ').size > 12) return false
            val numbered = numberedHeading.matches(line) && line.length < 70
            if (next == null || next.isEmpty()) return numbered
            val letters = line.filter { it.isLetter() }
            if (letters.length >= 3 && letters.all { it.isUpperCase() }) return true
            if (numbered) return true
            return line.length < typical * 0.6 && line.first().isUpperCase() && next.first().isUpperCase() && !isEnd(line)
        }

        val blocks = mutableListOf<Block>()
        val titles = mutableListOf<Pair<Int, Float>>() // the block after which a title was set, and its size
        val names = mutableListOf<String>()
        val placed = HashMap<Int, Int>() // which block each bookmark's own title starts
        var due = 0 // the bookmark whose title comes next
        val inOrder = forward(marks)
        val para = StringBuilder()
        var page = 1 // the page the line being read is on
        var paraPage = 1 // the page the paragraph being built started on
        fun flush() {
            val t = clean(para.toString())
            para.clear()
            if (t.isNotBlank()) blocks += Block(t, page = paraPage)
        }
        var i = 0
        val total = stream.count { it.text.isNotEmpty() && it.text != "\u0000" }
        var seen = 0
        // A paper's references end the reading. A book can have a chapter by such a name, with more to come.
        fun ends(at: Int) = if (pages.size <= 60) seen > total / 4 else seen > total * 3 / 4 && marks.none { it.page > at && !Contents.isAround(it.title) }
        var firstHeading: String? = null
        while (i < stream.size) {
            val line = stream[i].text
            if (line.isEmpty()) { flush(); i++; continue }
            if (line == "\u0000") {
                if (para.isNotEmpty() && isEnd(para.toString())) flush() // a page that ends a sentence ends the paragraph
                page++
                i++; continue
            }
            seen++
            val next = stream.subList(i + 1, stream.size).firstOrNull { it.text != "\u0000" }?.text
            // A bookmark's title on its page, over one line or a few: that's where it goes, whatever the line looks like.
            while (due < inOrder.size && inOrder[due].value.page < page) due++
            val run = stream.subList(i, minOf(stream.size, i + 4)).takeWhile { it.text.isNotEmpty() && it.text != "\u0000" }
            val hit = (due until minOf(inOrder.size, due + 6)).firstNotNullOfOrNull { d ->
                val m = inOrder[d].value
                if (m.page > page) null else (1..run.size).firstOrNull { n -> titled(m.title, run.take(n).joinToString(" ") { it.text }) }?.let { d to it }
            }
            if (hit != null) {
                flush()
                placed[inOrder[hit.first].index] = blocks.size
                blocks += Block(clean(run.take(hit.second).joinToString(" ") { it.text }), heading = true, page = page)
                due = hit.first + 1
                i += hit.second; seen += hit.second - 1; continue
            }
            // Set bigger than the text: a title, with the lines that carry it on.
            if (big(stream[i]) && line.length <= 120) {
                val more = run.takeWhile { big(it) && kotlin.math.abs(it.size - stream[i].size) < 0.3f }
                val t = clean(more.joinToString(" ") { it.text })
                if (more.size <= 4 && t.length <= 200 && t.count { it.isLetterOrDigit() } >= 3) {
                    flush()
                    if (ArticleText.isEndSection(t) && ends(page)) break
                    if (firstHeading == null && seen <= 6 && t.split(' ').size >= 2 && !isBackMatter(t)) firstHeading = t
                    titles += blocks.size to stream[i].size; names += t
                    blocks += Block(t, heading = true, page = page)
                    i += more.size; seen += more.size - 1; continue
                }
            }
            if (looksLikeHeading(line, para.isEmpty() || isEnd(para.toString()), next)) {
                flush()
                val h = clean(line)
                // References and the like close the reading, once past the opening pages.
                if (ArticleText.isEndSection(h.replace(Regex("^\\d+(\\.\\d+)*\\.?\\s*"), "")) && ends(page)) break
                if (firstHeading == null && seen <= 6 && h.split(' ').size >= 2 && !isBackMatter(h)) firstHeading = h
                blocks += Block(h, heading = true, page = page)
                i++; continue
            }
            if (para.isEmpty()) paraPage = page
            if (para.isNotEmpty()) {
                val hyphen = para.endsWith("-") && line.first().isLowerCase()
                when {
                    hyphen && para.length >= 2 && para[para.length - 2].isLetter() -> para.setLength(para.length - 1)
                    hyphen -> Unit // "20-" + "minute": keep the hyphen
                    else -> para.append(' ')
                }
            }
            para.append(line)
            // A short line that ends a sentence ends the paragraph.
            if (isEnd(line) && line.length < typical * 0.8) flush()
            i++
        }
        flush()

        // Where each block ends up once scraps, and titles with nothing under them, are gone.
        val keep = blocks.map { it.heading || it.text.length >= 25 || it.text.endsWith('.') || it.text.endsWith('?') || it.text.endsWith('!') }
        val kept = blocks.indices.filter { keep[it] }.let { ks -> ks.filterIndexed { k, b -> !blocks[b].heading || k + 1 < ks.size && !blocks[ks[k + 1]].heading } }
        val tidy = kept.map { blocks[it] }
        if (tidy.none { !it.heading }) throw IllegalStateException("No text was found in that PDF. It may be scanned pages, which can't be read yet.")
        fun now(block: Int) = kept.binarySearch(block).let { if (it >= 0) it else -it - 1 }
        val title = infoTitle?.trim()?.takeIf { it.length in 3..150 && !Regex("(?i)^(untitled|microsoft word|document\\d*)|\\.(indd|qxd|docx?|pdf|tex)$").containsMatchIn(it) }
            ?: firstHeading
            ?: fallbackTitle
            ?: "PDF document"
        val found = if (marks.isNotEmpty()) {
            // Each bookmark at its own title, or at the first text of its page; one that points nowhere sensible goes by the next.
            val good = inOrder.map { it.index }.toSet()
            var next = tidy.size
            marks.indices.reversed().map { k ->
                val at = if (k !in good) next else placed[k]?.let(::now) ?: tidy.indices.firstOrNull { tidy[it].page >= marks[k].page } ?: tidy.size
                next = minOf(at, next)
                Chapter(marks[k].title, next, marks[k].level)
            }.reversed()
        } else bySize(titles.mapIndexed { k, (b, size) -> Chapter(names[k], now(b)) to size }, tidy.size).ifEmpty {
            // Letters all of one size: titles that count, when there are some, tell the chapters from other short lines.
            val all = blocks.indices.filter { blocks[it].heading }.map { Chapter(blocks[it].text, now(it)) }
            if (all.count { Contents.counts(it.title) } >= 3) all.filter { Contents.counts(it.title) || Contents.opens(it.title) } else emptyList()
        }
        return Article(title, "PDF", tidy, Contents.tidy(found.filter { it.block < tidy.size }, title, blocks = tidy))
    }

    /** The bookmarks that go forward through the pages: the longest such run, so one that points astray doesn't take others with it. */
    private fun forward(marks: List<PdfText.Mark>): List<IndexedValue<PdfText.Mark>> {
        val best = IntArray(marks.size)
        val from = IntArray(marks.size) { -1 }
        for (i in marks.indices) {
            for (j in 0 until i) if (marks[j].page <= marks[i].page && best[j] > best[i]) { best[i] = best[j]; from[i] = j }
            best[i]++
        }
        var at = best.indices.maxByOrNull { best[it] } ?: return emptyList()
        val out = ArrayDeque<IndexedValue<PdfText.Mark>>()
        while (at >= 0) { out.addFirst(IndexedValue(at, marks[at])); at = from[at] }
        return out
    }

    /** Letters set apart: "L O W  W A T E R". */
    private val spaced = Regex("(\\b\\p{L} ){4,}")
    /** "Chapter 3", with its number taken out. */
    private val chapterLabel = Regex("^(\\p{L}+ )?#[.:]?$")
    /** A line of a printed contents page: a title, dots, a page. */
    private val dotted = Regex("(\\.\\s?){4,}\\s*([\\divxlc]+)?\\s*$")

    /** The printed line [line] is the bookmark's title, maybe with its number in front. */
    private fun titled(title: String, line: String): Boolean {
        val t = Contents.key(title)
        val l = Contents.key(line)
        if (t.isEmpty() || l.isEmpty()) return false
        return l == t || l.length > t.length && l.endsWith(t) && Regex("^\\s*((chapter|part|appendix|section)\\s*)?[\\divxlca-h.]{0,8}[.:]?\\s*$", RegexOption.IGNORE_CASE).matches(line.take(line.length - trailing(line, t.length))) ||
            t.length > l.length && t.endsWith(l) && l.length >= 4 && t.dropLast(l.length).let { p -> p.all { it.isDigit() } || Regex("(chapter|part|appendix)\\w{1,4}").matches(p) }
    }

    /** How long the end of [line] is that holds its last [n] letters and digits. */
    private fun trailing(line: String, n: Int): Int {
        var left = n
        var i = line.length
        while (i > 0 && left > 0) { i--; if (line[i].isLetterOrDigit()) left-- }
        return line.length - i
    }

    /**
     * A PDF with no bookmarks: its chapters are the titles set in the biggest letters that come back through it,
     * and what's a size below stands under them.
     */
    private fun bySize(titles: List<Pair<Chapter, Float>>, blocks: Int): List<Chapter> {
        // What comes back again and again under the same name ("Exercises") tells nothing, nor does the cover, however big.
        val times = titles.groupingBy { Contents.key(it.first.title) }.eachCount()
        val good = titles.filter { times[Contents.key(it.first.title)]!! <= 2 }
        val sizes = good.groupBy { it.second }.filter { (_, at) -> at.size >= 3 && at.last().first.block - at.first().first.block >= blocks * 0.3 }.toSortedMap(compareByDescending { it })
        val used = mutableListOf<Float>()
        var lines = 0
        for ((size, at) in sizes) {
            // Nobody finds a chapter among hundreds of lines.
            if (used.size == 3 || used.isNotEmpty() && lines + at.size > 150 || at.size > maxOf(30, blocks / 6)) break
            used += size; lines += at.size
        }
        val first = good.firstOrNull { it.second in used }?.first?.block ?: return emptyList()
        return good.filter { it.second in used || it.second > used[0] && it.first.block >= first }.map { (c, size) -> c.copy(level = used.indexOf(size).coerceAtLeast(0)) }
    }

    private val bracketCite = Regex("\\s?\\[\\d+(\\s*[,–-]\\s*\\d+)*]")
    private val authorYear = Regex(
        "\\s?\\((see |e\\.g\\., )?[A-Z][\\p{L}'’-]+( et al\\.?| (and|&) [A-Z][\\p{L}'’-]+)?,? \\d{4}[a-z]?" +
            "(;\\s*[A-Z][\\p{L}'’-]+( et al\\.?| (and|&) [A-Z][\\p{L}'’-]+)?,? \\d{4}[a-z]?)*\\)",
    )
    private val strayComma = Regex("\\s*,\\s*(?=[.;:!?])")
    private val gluedNoteMark = Regex("(?<=[a-z][.,;:])\\d{1,3}(?=\\s|$)")

    /** Removes citation marks and footnote numbers from a paragraph, on top of the web page cleanup. */
    fun clean(s: String): String = ArticleText.cleanInline(
        s.replace(bracketCite, "").replace(authorYear, "").replace(gluedNoteMark, "").replace(strayComma, ""),
    )
}
