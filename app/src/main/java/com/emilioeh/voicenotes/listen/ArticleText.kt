package com.emilioeh.voicenotes.listen

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** One block of an article: a heading or a paragraph (list items count as paragraphs). */
/** [page]: the PDF page the block starts on, from 1; 0 when the source has no pages. */
data class Block(val text: String, val heading: Boolean = false, val page: Int = 0)

data class Article(
    val title: String, val site: String, val blocks: List<Block>,
    /** A book's own contents list, or null for a source that can't have one. */
    val contents: List<Chapter>? = null,
) {
    val words: Int get() = blocks.sumOf { b -> b.text.split(Regex("\\s+")).count { it.isNotBlank() } }
}

/**
 * Pulls the readable article out of a web page and cleans it for listening: no menus, headers,
 * footers, share buttons, captions, footnote markers or reference lists. Plain Kotlin and jsoup,
 * so it can be tested off the phone.
 */
object ArticleText {

    fun extract(html: String, url: String): Article {
        val doc = Jsoup.parse(html, url)
        val title = pageTitle(doc)
        val site = (doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.trim()?.ifBlank { null })
            ?: hostOf(url)

        // Things that are never part of the reading.
        doc.select(
            "script, style, noscript, template, svg, canvas, iframe, form, button, input, select, textarea, " +
                "nav, header, footer, aside, figure, figcaption, picture, video, audio, " +
                "sup, sub.reference, .reference, .mw-editsection, .noprint, .navbox, .infobox, .sidebar, .toc, #toc, " +
                "[role=navigation], [role=banner], [role=contentinfo], [role=complementary], [aria-hidden=true], [hidden], " +
                "table",
        ).remove()
        doc.allElements.filter { looksLikeChrome(it) }.forEach { it.remove() }

        val root = pickRoot(doc)
        val blocks = mutableListOf<Block>()
        for (el in root.select("h1, h2, h3, h4, p, li, blockquote, pre")) {
            // Take the innermost block only: a <p> inside a <li> or <blockquote> is read once.
            if (el.tagName() in setOf("li", "blockquote") && el.select("p, li").any { it !== el }) continue
            val heading = el.tagName().matches(Regex("h[1-4]"))
            val text = cleanInline(el.text())
            if (text.isBlank()) continue
            if (heading) {
                if (isEndSection(text)) break // References, Notes, Further reading: the reading ends here
                if (text.equals(title, ignoreCase = true)) continue
                blocks += Block(text, heading = true)
            } else {
                if (el.tagName() == "li" && text.length < 40 && !text.endsWith('.')) continue // link lists, tags
                if (isBoilerplate(text)) continue
                blocks += Block(text)
            }
        }
        // A heading with nothing after it says nothing.
        val tidy = blocks.filterIndexed { i, b -> !b.heading || (i + 1 < blocks.size && !blocks[i + 1].heading) }
        return Article(title, site, mergeShortRuns(tidy))
    }

    /** Text pasted or shared on its own (no web page): paragraphs split on blank lines. */
    fun fromPlainText(text: String, title: String? = null): Article {
        val paras = text.split(Regex("\\n\\s*\\n")).map { cleanInline(it.replace('\n', ' ')) }.filter { it.isNotBlank() }
        val t = title ?: paras.firstOrNull()?.take(70)?.let { if (it.length == 70) "$it…" else it } ?: "Shared text"
        return Article(t, "Shared text", paras.map { Block(it) })
    }

    private fun pageTitle(doc: Document): String {
        val og = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
        val h1 = doc.selectFirst("article h1, main h1, h1")?.text()?.trim()
        val raw = og?.ifBlank { null } ?: h1?.ifBlank { null } ?: doc.title().trim()
        // "Article title | Site" or "Article title - Site": keep the article part.
        val cut = raw.split(Regex("\\s+[|–—·]\\s+|\\s+-\\s+")).firstOrNull()?.trim()
        return (cut?.takeIf { it.length >= 12 } ?: raw).ifBlank { "Untitled page" }
    }

    fun hostOf(url: String): String =
        Regex("^https?://([^/:?#]+)").find(url)?.groupValues?.get(1)?.removePrefix("www.") ?: "Web page"

    private val chromeWords = Regex(
        "(^|[-_ ])(nav|navbar|menu|breadcrumbs?|masthead|site-header|site-footer|footer|sidebar|related|recommend(ed|ations)?|" +
            "share|sharing|social|newsletter|subscribe|signup|promo|advert|ads?|sponsor|cookie|consent|paywall|" +
            "comments?|disqus|author-bio|byline|tags|popup|modal|banner|caption|credit|skip-link)([-_ ]|$)",
        RegexOption.IGNORE_CASE,
    )

    private fun looksLikeChrome(el: Element): Boolean {
        if (el.tagName() in setOf("html", "body", "main", "article")) return false
        val key = el.className() + " " + el.id()
        if (key.isBlank()) return false
        return chromeWords.containsMatchIn(key)
    }

    /** The element holding most of the paragraph text: the article itself. */
    private fun pickRoot(doc: Document): Element {
        fun score(e: Element) = e.select("p").sumOf { p -> p.text().length.takeIf { it > 40 } ?: 0 }
        val candidates = doc.select("article, main, [role=main], #content, .content, .post, .entry-content, .article-body, #mw-content-text")
            .map { it to score(it) }
        var best = doc.body() to score(doc.body())
        val top = candidates.maxByOrNull { it.second }
        if (top != null && top.second >= best.second * 0.5) best = top
        // A tighter element inside it that holds nearly all of its text is the better root.
        while (true) {
            val inner = candidates.filter { (e, sc) -> e !== best.first && e.parents().contains(best.first) && sc >= best.second * 0.85 }
                .maxByOrNull { it.second } ?: break
            best = inner
        }
        return best.first
    }

    private val endSections = Regex(
        "^(references|notes|footnotes|citations|sources|bibliography|works cited|further reading|see also|external links|" +
            "related (articles|stories|reading)|read more|more from .*|about the authors?|acknowledg(e)?ments|comments)$",
        RegexOption.IGNORE_CASE,
    )

    internal fun isEndSection(h: String) = endSections.matches(h.trim().trimEnd(':'))

    private val boiler = Regex(
        "^(advertisement|sponsored|share this|share on .*|follow us.*|sign up.*|subscribe.*|read more.*|related:.*|" +
            "photo:.*|image:.*|credit:.*|getty images|copyright .*|©.*|all rights reserved.*|this article was originally published.*|" +
            "page \\d+( of \\d+)?|\\d+)$",
        RegexOption.IGNORE_CASE,
    )

    internal fun isBoilerplate(t: String) = boiler.matches(t.trim())

    /** Very short paragraphs in a row (pull quotes, captions that slipped through) are dropped if tiny. */
    private fun mergeShortRuns(blocks: List<Block>): List<Block> = blocks.filter { it.heading || it.text.length >= 25 || it.text.endsWith('.') || it.text.endsWith('?') }

    /** Removes footnote markers, links shown as text and stray spacing from a line of text. */
    fun cleanInline(s: String): String = s
        .replace(Regex("\\[(\\d+|[a-z]|\\d+[–-]\\d+|citation needed|note \\d+|edit|update)]", RegexOption.IGNORE_CASE), "")
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("\\s*\\(\\s*\\)"), "")
        .replace(' ', ' ')
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex(" ([,.;:!?])"), "$1")
        .trim()
}
