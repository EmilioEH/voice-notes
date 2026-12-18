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

        val blocks = mutableListOf<Block>()
        var page = 0
        for (href in spine) {
            val path = resolve(base, href)
            val html = files[path] ?: continue
            val doc = Jsoup.parse(String(html, Charsets.UTF_8))
            doc.select("script, style, nav, aside, sup, svg, img, table, figure, figcaption").remove()
            // The printed book's page numbers, where the file marks them: each paragraph keeps the page it starts on.
            val pages = java.util.IdentityHashMap<Element, Int>()
            for (el in doc.body().select("h1, h2, h3, h4, p, li, blockquote, [epub:type], [role], [class]")) {
                if (isPageMark(el)) { pageNumberOf(el)?.let { page = it }; continue }
                if (page > 0 && el.tagName().matches(Regex("h[1-4]|p|li|blockquote"))) pages[el] = page
            }
            doc.allElements.filter { isNoteOrPageMark(it) }.forEach { it.remove() }
            val chapter = chapterBlocks(doc.body(), title, pages)
            val first = chapter.firstOrNull { it.heading }?.text
            if (first != null && isBackMatter(first)) continue
            if (chapter.none { !it.heading }) continue
            blocks += chapter
        }
        if (blocks.isEmpty()) throw IllegalStateException("No readable text was found in that book.")
        return Article(title, author ?: "EPUB book", blocks)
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

    private fun isPageMark(e: Element): Boolean {
        val type = (e.attr("epub:type") + " " + e.attr("role")).lowercase()
        if (type.contains("pagebreak")) return true
        return Regex("\\b(pagenum|page-?number|page-?break)\\b").containsMatchIn(e.className().lowercase())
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
        if (Regex("footnote|endnote|rearnote|noteref|pagebreak|doc-backlink").containsMatchIn(type)) return true
        val cls = e.className().lowercase()
        return Regex("\\b(footnotes?|endnotes?|pagenum|page-?number|page-?break)\\b").containsMatchIn(cls)
    }

    private val backMatter = Regex(
        "^(notes|endnotes|footnotes|references|bibliography|works cited|index|copyright.*|acknowledg(e)?ments|" +
            "contents|table of contents|also by .*|about the authors?|about the publisher|other books by .*)$",
        RegexOption.IGNORE_CASE,
    )

    private fun isBackMatter(h: String) = backMatter.matches(h.trim().trimEnd(':', '.'))

    private fun chapterBlocks(root: Element, bookTitle: String, pages: Map<Element, Int> = emptyMap()): List<Block> {
        val out = mutableListOf<Block>()
        for (el in root.select("h1, h2, h3, h4, p, li, blockquote")) {
            if (el.tagName() in setOf("li", "blockquote") && el.select("p, li").any { it !== el }) continue
            val heading = el.tagName().matches(Regex("h[1-4]"))
            val text = clean(el.text())
            if (text.isBlank()) continue
            if (heading) {
                if (text.equals(bookTitle, ignoreCase = true) && out.isEmpty()) continue
                out += Block(text, heading = true, page = pages[el] ?: 0)
            } else {
                if (ArticleText.isBoilerplate(text)) continue
                out += Block(text, page = pages[el] ?: 0)
            }
        }
        return out.filterIndexed { i, b -> !b.heading || (i + 1 < out.size && !out[i + 1].heading) }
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
    fun pdf(pages: List<String>, infoTitle: String?, fallbackTitle: String?): Article {
        val pageLines = pages.map { p -> p.replace("\r", "").split('\n').map { it.replace(Regex("[ \\t ]+"), " ").trim() } }

        // Running headers and footers: the same line (numbers aside) near the top or bottom of many pages.
        fun key(s: String) = s.lowercase().replace(Regex("\\d+"), "#")
        val repeated = HashSet<String>()
        if (pageLines.size >= 3) {
            val counts = HashMap<String, Int>()
            for (lines in pageLines) {
                val ne = lines.filter { it.isNotEmpty() }
                (ne.take(3) + ne.takeLast(3)).map(::key).toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 }
            }
            val need = maxOf(2, (pageLines.size * 0.4).toInt())
            counts.filter { it.value >= need && it.key.length < 120 }.keys.forEach { repeated += it }
        }

        // Each page's lines, without page numbers, running lines and footnotes at the bottom.
        val stream = mutableListOf<String>() // "" marks a paragraph break
        for (lines in pageLines) {
            val kept = lines.filter { it.isEmpty() || (!pageNumber.matches(it) && key(it) !in repeated) }.toMutableList()
            while (kept.isNotEmpty() && kept.last().isEmpty()) kept.removeAt(kept.lastIndex)
            // Footnotes: a run of marked lines (and their continuations) at the foot of the page,
            // numbered upwards. A short marked line without a full stop is a numbered heading instead.
            val nonEmpty = kept.withIndex().filter { it.value.isNotEmpty() }
            var cut = -1
            var lastNumber = Int.MAX_VALUE
            var continuation = 0
            for (k in nonEmpty.indices.reversed().take(12)) {
                val v = nonEmpty[k].value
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
            stream += "\u0000" // page break: a paragraph may carry on over it
        }

        val textLines = stream.filter { it.length > 20 && it != "\u0000" }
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
        val para = StringBuilder()
        var page = 1 // the page the line being read is on
        var paraPage = 1 // the page the paragraph being built started on
        fun flush() {
            val t = clean(para.toString())
            para.clear()
            if (t.isNotBlank()) blocks += Block(t, page = paraPage)
        }
        var i = 0
        val total = stream.count { it.isNotEmpty() && it != "\u0000" }
        var seen = 0
        var firstHeading: String? = null
        while (i < stream.size) {
            val line = stream[i]
            if (line.isEmpty()) { flush(); i++; continue }
            if (line == "\u0000") {
                if (para.isNotEmpty() && isEnd(para.toString())) flush() // a page that ends a sentence ends the paragraph
                page++
                i++; continue
            }
            seen++
            val next = stream.subList(i + 1, stream.size).firstOrNull { it != "\u0000" }
            if (looksLikeHeading(line, para.isEmpty() || isEnd(para.toString()), next)) {
                flush()
                val h = clean(line)
                // References and the like close the reading, once past the opening pages.
                if (ArticleText.isEndSection(h.replace(Regex("^\\d+(\\.\\d+)*\\.?\\s*"), "")) && seen > total / 4) break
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

        val tidy = blocks.filter { it.heading || it.text.length >= 25 || it.text.endsWith('.') || it.text.endsWith('?') || it.text.endsWith('!') }
            .let { bs -> bs.filterIndexed { k, b -> !b.heading || (k + 1 < bs.size && !bs[k + 1].heading) } }
        if (tidy.none { !it.heading }) throw IllegalStateException("No text was found in that PDF. It may be scanned pages, which can't be read yet.")
        val title = infoTitle?.trim()?.takeIf { it.length in 3..150 && !Regex("(?i)^(untitled|microsoft word|document\\d*)").containsMatchIn(it) }
            ?: firstHeading
            ?: fallbackTitle
            ?: "PDF document"
        return Article(title, "PDF", tidy)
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
