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

    @Test fun titlesInOneStyle() {
        assertEquals("The Boy at the Door", Contents.calm("THE BOY AT THE DOOR"))
        assertEquals("Chapter IV: The Return", Contents.calm("CHAPTER IV: THE RETURN"))
        assertEquals("NASA", Contents.calm("NASA"))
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

    @Test fun kept() {
        val r = Read("r", "", "Low Water", "Ann", 5, listOf(Block(long)), contents = listOf(Chapter("One", 0), Chapter("Two", 0, 1), Chapter("Notes", 0, 0, true)), view = Read.PLAYER, openedAt = 7)
        assertEquals(r, Read.fromJson(org.json.JSONObject(r.toJson().toString())))
        val before = org.json.JSONObject(r.toJson().toString()).apply { remove("contents"); remove("view"); remove("openedAt") }
        assertEquals(r.copy(contents = null, view = null, openedAt = 0), Read.fromJson(before))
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
}
