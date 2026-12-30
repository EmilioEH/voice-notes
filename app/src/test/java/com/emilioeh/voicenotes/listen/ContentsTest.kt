package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a book's outline comes from. Made-up books in the shapes real ones have. */
class ContentsTest {
    private fun zip(vararg files: Pair<String, String>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            (listOf("META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""") + files)
                .forEach { (n, t) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
        }
        return out.toByteArray()
    }

    private fun opf(title: String, pages: List<String>, extra: String = "", spine: String = "", guide: String = "") =
        """<package><metadata><dc:title>$title</dc:title><dc:creator>Ann Made-up</dc:creator></metadata><manifest>$extra""" +
            pages.joinToString("") { """<item id="$it" href="text/$it.xhtml" media-type="application/xhtml+xml"/>""" } +
            """</manifest><spine $spine>""" + pages.joinToString("") { """<itemref idref="$it"/>""" } + """</spine>$guide</package>"""

    private fun p(vararg s: String) = "<html><body>" + s.joinToString("") { "<p>$it</p>" } + "</body></html>"
    private fun ncx(vararg e: Pair<String, String>) = """<?xml version="1.0"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>""" +
        e.joinToString("") { (t, h) -> """<navPoint><navLabel><text>$t</text></navLabel><content src="$h"/></navPoint>""" } + "</navMap></ncx>"

    private fun read(a: Article) = Read("r", "", a.title, a.site, 0, a.blocks, contents = a.contents)
    private fun list(c: List<Chapter>) = c.map { (if (it.extra) "(" + it.title + ")" else "  ".repeat(it.level) + it.title) }

    private val long = "The tide came in twice that day, and nobody on the pier looked at the clock."

    /** A book that only shows its titles by their size, and lists the author's other books at the front. */
    @Test fun aBookWithoutHeadingsGoesByItsOwnList() {
        val pages = listOf("cover", "half", "others", "c1", "c2", "c3", "about")
        val a = Documents.epub(
            zip(
                "OEBPS/book.opf" to opf("Marigold", pages, """<item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""", """toc="toc""""),
                "OEBPS/toc.ncx" to ncx(
                    "Cover" to "text/cover.xhtml", "MARIGOLD" to "text/half.xhtml", "Books for Children" to "text/others.xhtml",
                    "THE READER OF MAPS" to "text/c1.xhtml", "MISS PLUM" to "text/c2.xhtml#start", "The Hat and the Glue" to "text/c3.xhtml", "About the Author" to "text/about.xhtml",
                ),
                "OEBPS/text/cover.xhtml" to """<html><body><img src="c.jpg"/></body></html>""",
                "OEBPS/text/half.xhtml" to p("MARIGOLD"),
                "OEBPS/text/others.xhtml" to p("BOOKS FOR CHILDREN", "The Paper Boat", "The Tin Orchard", "Mister Fennel"),
                "OEBPS/text/c1.xhtml" to p("The Reader of Maps", long, long),
                "OEBPS/text/c2.xhtml" to """<html><body><p>That was the end of the maps, for a while at least.</p><p id="start">Miss Plum</p><p>$long</p></body></html>""",
                "OEBPS/text/c3.xhtml" to p("The Hat and the Glue", long),
                "OEBPS/text/about.xhtml" to p("Ann Made-up lives by the sea."),
            ),
            null,
        )
        assertEquals(listOf("(Marigold)", "(Books for Children)", "The Reader of Maps", "Miss Plum", "The Hat and the Glue", "(About the Author)"), list(a.contents!!))
        val at = Contents.of(read(a)).associate { it.title to a.blocks[it.block].text }
        assertEquals("The Reader of Maps", at["The Reader of Maps"])
        assertEquals("a chapter can start partway through a file", "Miss Plum", at["Miss Plum"])
        assertTrue(a.blocks.none { it.heading })
    }

    /** The newer kind of list, with parts that have pages of their own holding only their name. */
    @Test fun partsHoldTheirChapters() {
        val nav = """<html><body><nav epub:type="landmarks"><ol><li><a epub:type="bodymatter" href="text/part1.xhtml">Start</a></li></ol></nav>
            <nav epub:type="toc"><h1>Contents</h1><ol><li><a href="text/ded.xhtml">For Tom</a></li><li><a href="text/part1.xhtml">Part One</a><ol><li><a href="text/c1.xhtml">1. The Pier</a></li><li><a href="text/c2.xhtml">2. The Lamp</a></li></ol></li>
            <li><span>Part Two</span><ol><li><a href="text/c3.xhtml">3. The Gull</a></li></ol></li></ol></nav></body></html>"""
        val pages = listOf("ded", "part1", "c1", "c2", "c3")
        val a = Documents.epub(
            zip(
                "OEBPS/book.opf" to opf("Low Water", pages, """<item id="nav" properties="nav" href="nav.xhtml"/>"""),
                "OEBPS/nav.xhtml" to nav,
                "OEBPS/text/ded.xhtml" to p("For Tom, who waited."),
                "OEBPS/text/part1.xhtml" to "<html><body><h1>Part One</h1></body></html>",
                "OEBPS/text/c1.xhtml" to "<html><body><h2>The Pier</h2><p>$long</p></body></html>",
                "OEBPS/text/c2.xhtml" to "<html><body><h2>The Lamp</h2><p>$long</p></body></html>",
                "OEBPS/text/c3.xhtml" to "<html><body><h2>The Gull</h2><p>$long</p></body></html>",
            ),
            null,
        )
        assertEquals(listOf("(For Tom)", "Part One", "  1. The Pier", "  2. The Lamp", "Part Two", "  3. The Gull"), list(a.contents!!))
        val c = a.contents!!.associateBy { it.title }
        assertEquals("The Pier", a.blocks[c["Part One"]!!.block].text)
        assertEquals(c["Part One"]!!.block, c["1. The Pier"]!!.block)
    }

    /** Headings stand in for a list that's missing or says nothing, and the title page is tucked away. */
    @Test fun headingsWhenTheresNoList() {
        val blocks = listOf(
            Block("The Giant Pear", heading = true), Block("A story."), Block("One", heading = true), Block(long), Block("Two", heading = true), Block(long),
        )
        val saved = Read("r", "", "The Giant Pear", "Ann Made-up", 0, blocks)
        assertEquals(listOf("(The Giant Pear)", "One", "Two"), list(Contents.of(saved)))
        assertEquals("a list that only names the book isn't used", listOf("(The Giant Pear)", "One", "Two"), list(Contents.of(saved.copy(contents = listOf(Chapter("The Giant Pear", 0))))))
        // A web page keeps every heading, its title too.
        assertEquals(listOf("The Giant Pear", "One", "Two"), list(Contents.of(saved.copy(url = "https://example.com"))))
    }

    /** A book saved earlier, with neither: the contents page printed in it still gives the chapters. */
    @Test fun theContentsPagePrintedInTheBook() {
        val names = listOf("The Reader of Maps", "Miss Plum", "The Hat and the Glue", "The Ghost")
        val blocks = (listOf("MARIGOLD", "Contents") + names + names.flatMap { listOf(it, long, "“No,” said Miss Plum.") }).map { Block(it) }
        val got = Contents.of(Read("r", "", "Marigold", "Ann Made-up", 0, blocks))
        assertEquals(names, list(got))
        assertEquals(6, got[0].block)
        assertTrue(Contents.of(Read("r", "", "Marigold", "Ann Made-up", 0, List(20) { Block(long) })).isEmpty())
    }

    /** Lists as old public books have them: titles with no page of their own, in pieces, or ahead of the contents page. */
    @Test fun titlesThatArentChapters() {
        fun tidy(book: String, vararg c: Pair<String, Int>) = list(Contents.tidy(c.map { Chapter(it.first, it.second) }, book))
        assertEquals(
            listOf("(Low Water)", "(The Harbor Edition 3.0)", "Chapter I. Down to the Pier", "Chapter II. The Lamp", "(The Full Project Gutenberg License)"),
            tidy("Low Water", "Low Water" to 0, "The Harbor Edition 3.0" to 1, "Contents" to 7, "CHAPTER I. Down to the Pier" to 7, "CHAPTER II. THE LAMP" to 30, "THE FULL PROJECT GUTENBERG LICENSE" to 90),
        )
        assertEquals(listOf("Letter 1", "Letter 2"), tidy("Marigold; or, the Paper Boat", "Marigold;" to 7, "or, the Paper Boat" to 7, "Letter 1" to 7, "Letter 2" to 20))
        assertEquals(listOf("Introduction", "Chapter I", "Chapter II"), tidy("Low Water", "Introduction" to 0, "Low Water" to 5, "Chapter I" to 5, "Chapter II" to 9))
        assertEquals(listOf("Book the First", "Chapter I", "Chapter II"), tidy("Low Water", "Contents" to 3, "Book the First" to 3, "Chapter I" to 3, "Chapter II" to 9))
        // Stories, one of them named like the book, and one called Maps.
        assertEquals(listOf("The Boat", "Maps", "The Gull"), tidy("The Boat and Other Stories", "The Boat" to 0, "Maps" to 5, "The Gull" to 9))
    }

    @Test fun titlesInOneStyle() {
        assertEquals("The Boy at the Door", Contents.calm("THE BOY AT THE DOOR"))
        assertEquals("Chapter IV: The Return", Contents.calm("CHAPTER IV: THE RETURN"))
        assertEquals("NASA", Contents.calm("NASA"))
        assertEquals("Chapter XXXVIII—Conclusion", Contents.calm("CHAPTER XXXVIII—CONCLUSION"))
        assertEquals("The Lamp on the Pier—continued", Contents.calm("THE LAMP ON THE PIER—continued"))
        assertEquals("2.3 The Rise of the U.S. Fleet—A Beginning", Contents.calm("2.3 THE RISE OF THE U.S. FLEET—A BEGINNING"))
        assertEquals("Appendix A The Boats", Contents.calm("APPENDIX A THE BOATS"))
        assertEquals("Scene II. A Room by the Pier", Contents.calm("SCENE II. A ROOM BY THE PIER"))
        assertEquals("Act I", Contents.calm("ACT I"))
        assertEquals("Chapter II. The Lamp on the Pier", Contents.calm("Chapter II. THE LAMP ON THE PIER"))
        assertEquals("Chapter II. The Lamp", Contents.calm("CHAPTER II. The Lamp"))
        assertEquals("Chapter VII", Contents.calm("A note for Miss Plum. CHAPTER VII."))
        assertEquals("iPhone and me", Contents.calm("iPhone and me"))
    }

    /** Adding a book again: the chapters land at the same places in the copy that's here. */
    @Test fun theSameBookAgain() {
        val old = listOf("Contents", "One", "Two", "Three") + listOf("One", long, "Two", "$long And so on.", "Three", "The end.")
        val new = old.drop(4) // read a little better this time
        assertNull("too different", Contents.match(old.map { Block(it) }, listOf(Block("Something else"), Block(long))))
        val more = List(30) { Block("Line $it of the book.") }
        val where = Contents.match(old.map { Block(it) } + more, new.map { Block(it) } + more)
        assertNotNull(where)
        val moved = Contents.moved(listOf(Chapter("Two", 2), Chapter("Three", 4)), where!!)
        assertEquals(listOf("$long And so on.", "The end."), moved.map { old[it.block + 1] })
    }

    /** The written words beside the spoken ones: quote marks, numbers and short forms don't throw it off. */
    @Test fun whereEachSentenceIsWritten() {
        val text = "Mr. Fennel paid \$12 in 1984. “Is that all?” said Miss Plum. He nodded… It was 9:30, and the 2nd boat had gone."
        val spoken = listOf(
            "Mister Fennel paid twelve dollars in nineteen eighty-four.", "Is that all? said Miss Plum.", "He nodded...",
            "It was nine thirty, and the second boat had gone.",
        )
        val at = Written.starts(text, spoken)
        assertEquals(listOf("Mr.", "“Is", "He", "It"), at.map { text.substring(it).substringBefore(' ') })
        assertArrayEquals(intArrayOf(0), Written.starts(long, listOf(long)))
        val twice = "Yes. No. Yes. No. Maybe so."
        assertEquals(listOf(0, 5, 9, 14, 18), Written.starts(twice, listOf("Yes.", "No.", "Yes.", "No.", "Maybe so.")).toList())
    }

    /** Text in whatever tags a maker used, a chapter on a "page break", and pages the file itself calls something else. */
    @Test fun anyWayItsPutTogether() {
        val nav = """<html><body><nav epub:type="toc"><ol><li><a href="text/a.xhtml">Low Water</a><ol><li><a href="text/c1.xhtml">I</a></li><li><a href="text/c2.xhtml">II</a></li></ol></li><li><a href="text/z.xhtml">How This Was Made</a></li></ol></nav></body></html>"""
        val pages = listOf("a", "c1", "c2", "z")
        val a = Documents.epub(
            zip(
                "OEBPS/book.opf" to opf("Low Water", pages, """<item id="nav" properties="nav" href="nav.xhtml"/>"""),
                "OEBPS/nav.xhtml" to nav,
                "OEBPS/text/a.xhtml" to "<html><body><h1>Low Water</h1></body></html>",
                "OEBPS/text/c1.xhtml" to """<html><body><section class="page-break-before"><h2>I</h2><div class="poem"><div>The tide goes out,</div><div>the <i>gull</i> comes in.</div><p>So <math><mrow><mi>x</mi><mo>+</mo><mn>2</mn></mrow></math> boats.</p></div><pre>One line,
another.

A new one.</pre></section></body></html>""",
                "OEBPS/text/c2.xhtml" to "<html><body><h2>II</h2>Bare words on the page.<dl><dt>Pier</dt><dd>$long</dd></dl></body></html>",
                "OEBPS/text/z.xhtml" to """<html><body epub:type="backmatter"><section epub:type="colophon"><h2>How This Was Made</h2><p>Set by hand.</p></section></body></html>""",
            ),
            null,
        )
        assertEquals(listOf("I", "The tide goes out,", "the gull comes in.", "So x+2 boats.", "One line, another.", "A new one.", "II", "Bare words on the page.", "Pier", long, "How This Was Made", "Set by hand."), a.blocks.map { it.text })
        assertEquals(listOf("I", "II", "(How This Was Made)"), list(a.contents!!))
    }

    /** What isn't a chapter shows by where it leads, in any language: nothing under it, or only the names of the chapters. */
    @Test fun strayLines() {
        fun tidy(c: List<Chapter>, book: String = "Low Water", author: String = "", blocks: List<Block> = emptyList()) = list(Contents.tidy(c, book, null, blocks, author))
        assertEquals(
            listOf("Tome I—L'Eau", "Livre premier—Un pont", "Chapitre I: Le quai", "Chapitre II: L'eau", "Livre deuxième—Le soir", "Chapitre I: Trois bateaux"),
            tidy(listOf(
                Chapter("Un roman", 3), Chapter("Tome I—L'Eau", 3), Chapter("(1862)", 3, 1), Chapter("Livre premier—Un pont", 3), Chapter("Chapitre I", 3), Chapter("Le quai", 3, 1),
                Chapter("Chapitre II", 9), Chapter("L'eau", 9, 1), Chapter("Livre deuxième—Le soir", 20), Chapter("Chapitre I", 20), Chapter("Trois bateaux", 20, 1),
            )),
        )
        // The book by another name over everything, and a page with only its title that the file calls a title page.
        assertEquals(listOf("Act I", "  Scene I", "  Scene II", "Act II"), tidy(listOf(Chapter("The Play of the Low Water", 9), Chapter("ACT I", 9, 1), Chapter("Scene I", 9, 2), Chapter("Scene II", 20, 2), Chapter("ACT II", 30, 1))))
        assertEquals(listOf("Preface", "One Way", "The Other"), tidy(listOf(Chapter("Preface", 3), Chapter("Half", 9, 0, true), Chapter("One Way", 9, 1), Chapter("The Other", 20, 1))))
        assertEquals(listOf("Low Water", "(The Full Project Gutenberg License)"), tidy(listOf(Chapter("Low Water", 3), Chapter("by Ann Fields", 3), Chapter("The Full Project Gutenberg License", 80)), author = "Ann Fields", blocks = List(90) { Block(long) }))
        // The names of places group the stories all through this one.
        val places = listOf("North", "South", "East").flatMapIndexed { i, p -> listOf(Chapter(p, 10 + i * 10), Chapter("Tale ${"abc"[i]}", 10 + i * 10), Chapter("Tale ${"xyz"[i]}", 15 + i * 10)) }
        assertEquals(9, tidy(listOf(Chapter("Opening", 0)) + places).size - 1)
        // Somebody with a chapter of her own is in every paragraph of the others.
        val talk = "By evening the boats were level with the wall and Miss Marigold Plum said so to everybody on the pier."
        val people = listOf("The Reader", "Miss Marigold Plum", "The Hat", "The Glue", "The Rail", "The Pier").flatMap { listOf(Block(it, heading = true)) + List(9) { Block(talk) } }
        assertEquals(6, tidy(List(6) { Chapter(people[it * 10].text, it * 10) }, blocks = people).count { !it.startsWith("(") })
        // A page that lists the chapters, under a name nobody would think of.
        val names = listOf("The Pier", "The Lamp", "The Gull", "The Wall", "The Rail", "The Boat")
        val text = (listOf("What You Will Find") + names).map { Block(it) } + names.flatMap { listOf(Block(it, heading = true)) + List(3) { Block(long) } }
        assertEquals(names, tidy(listOf(Chapter("What You Will Find", 0)) + names.mapIndexed { i, n -> Chapter(n, 7 + i * 4) }, blocks = text).filter { !it.startsWith("(") })
    }

    /** PDFs: bookmarks land on their own titles in order, and without any the size of the letters tells. */
    @Test fun pdfs() {
        val words = "tide lamp gull rope wind boat rail wall storm bell net sail".split(' ')
        val body = HashSet<String>()
        fun page(vararg top: String) = (top.toList() + words.map { "The $it by the ${top[0].lowercase()} went past twice and nobody on the pier looked up at all." }.onEach { body += it }).joinToString("\n")
        val pages = listOf(page("Low Water"), page("Chapter 1", "The Pier"), page("1.1 Boats", "They came."), page("Chapter 2", "The Lamp"), page("LOOK OUT"), page("Chapter 3", "The Gull"))
        val marked = Documents.pdf(pages, "Low Water", null, listOf(PdfText.Mark("The Pier", 2, 0), PdfText.Mark("Boats", 3, 1), PdfText.Mark("Odd One", 1, 0), PdfText.Mark("The Lamp", 4, 0), PdfText.Mark("The Gull", 6, 0)))
        val c = marked.contents!!
        assertEquals(listOf("The Pier", "  Boats", "The Lamp", "The Gull"), list(c.filter { it.title != "Odd One" }))
        assertEquals(listOf("Chapter 1 The Pier", "1.1 Boats", "Chapter 2 The Lamp", "Chapter 3 The Gull"), c.filter { it.title != "Odd One" }.map { marked.blocks[it.block].text })
        val sizes = pages.map { p -> p.split("\n").map { if (it in body) 10f else if (it == "LOOK OUT" || it == "They came.") 10f else if (it == "1.1 Boats") 12f else 18f } }
        val sized = Documents.pdf(pages, "Low Water", null, emptyList(), sizes)
        assertEquals(listOf("Chapter 1 The Pier", "Chapter 2 The Lamp", "Chapter 3 The Gull"), sized.contents!!.filter { !it.extra }.map { it.title })
    }

    /** What a second round of books never seen before showed. */
    @Test fun moreStrayLines() {
        fun tidy(c: List<Chapter>, book: String = "Low Water") = list(Contents.tidy(c, book, null, List(100) { Block(long) }))
        val parts = listOf("Book One", "Book Two", "Book Three", "First Epilogue", "The Later Years").flatMapIndexed { i, p -> listOf(Chapter(p, 5 + i * 10), Chapter("Chapter I", 5 + i * 10), Chapter("Chapter II", 9 + i * 10)) }
        assertEquals(15, tidy(parts).size)
        assertEquals(
            listOf("Chapter 1", "Chapter 2", "(Notes and Further Readings)", "(Chapter 1)", "(Chapter 2)"),
            tidy(listOf(Chapter("Chapter 1", 5), Chapter("Chapter 2", 30), Chapter("Notes and Further Readings", 60), Chapter("Chapter 1", 60, 1), Chapter("Chapter 2", 70, 1))),
        )
        assertEquals(
            listOf("(1651)", "Volume I", "Chapter I", "Chapter II: The Lamp", "Chapter III: The End of It", "(The End of the Volume)"),
            tidy(listOf(Chapter("1651", 1), Chapter("Volume I", 5), Chapter("Volume II", 5), Chapter("Volume I", 9), Chapter("Chapter I", 9), Chapter("Chapter II", 30), Chapter("The Lamp", 30, 1), Chapter("Chapter III", 60), Chapter("The End of It", 60, 1), Chapter("The End of the Volume", 80))),
        )
        assertEquals(
            listOf("(A Tale of the Pier)", "Chapter I", "Chapter II"),
            tidy(listOf(Chapter("A Tale of the Pier", 1), Chapter("Chapter I", 5), Chapter("Chapter II", 30)), "Low Water: Being a Tale of the Pier"),
        )
    }

    /** A long book with a chapter called References goes on after it; a paper ends there. */
    @Test fun booksGoOnAfterReferences() {
        fun page(n: Int, vararg top: String) = (top.toList() + List(9) { k -> "On day ${"abcdefghij"[k]}$n of ${top.firstOrNull() ?: "it"} the tide came in and nobody on the pier looked up at all." }).joinToString("\n")
        val book = Documents.pdf(List(90) { page(it, *(if (it % 10 == 0) arrayOf("Chapter ${it / 10 + 1}") else if (it == 35) arrayOf("References") else emptyArray())) }, "Low Water", null, List(9) { PdfText.Mark("Chapter ${it + 1}", it * 10 + 1, 0) })
        assertEquals((1..9).map { "Chapter $it" }, list(book.contents!!))
        val paper = Documents.pdf(List(10) { page(it, *(if (it == 7) arrayOf("References") else emptyArray())) }, "Low Water", null)
        assertTrue(paper.blocks.none { "a8 of" in it.text })
    }
}
