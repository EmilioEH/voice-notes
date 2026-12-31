package com.emilioeh.voicenotes

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.emilioeh.voicenotes.data.Connections
import com.emilioeh.voicenotes.data.Highlighted
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Span
import com.emilioeh.voicenotes.ui.Screen
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Insights start from the lines the person highlighted, in long books too, and say which side was theirs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HighlightInsightsTest : HomeStage() {
    private val line = "The tide came in twice that day, and nobody on the pier looked at the clock. "
    private val rise = "She let the dough rise overnight, because heat makes it fast but takes the flavor."
    private val wall = "He laid one stone a day and never two, so the wall was straight when the storm came."

    /** A made-up book too long to be looked through without a yes, with a line worth keeping in a few places. */
    private fun book(links: Boolean? = null) = Read(
        "book", "", "The slow village", "", at(0, 9, 0),
        List(75) { Block(if (it == 40) "Ines never hurried. $rise Her neighbors thought she was slow." else if (it == 60) "$wall Nobody asked him why." else line.repeat(10)) },
        view = Read.TEXT, links = links,
    )

    private fun mark(c: VoiceNotesApp, id: String, block: Int, words: String, note: String? = null) {
        val r = c.reads.get("book")!!
        val at = r.blocks[block].text.indexOf(words)
        c.reads.setMoments("book", r.moments + Moment(id, 0, words, 1L, null, Span(block, at, block, at + words.length), note))
    }

    private fun ready(c: VoiceNotesApp, links: Boolean? = null) {
        clear(c)
        File(c.filesDir, "connections").walkTopDown().filter { it.isFile }.forEach { it.delete() }
        val m = c.models.byId("phonon-31m")!!
        (c.connections.models + m).forEach { x -> x.allFiles.forEach { File(c.models.dir(x), it).apply { parentFile?.mkdirs(); writeText("test") } } }
        c.models.rescan()
        c.reads.save(book(links))
        c.connections.reloadAll()
    }

    /** Runs the work with a stand-in model, closed after [upTo] answers. Gives back what it was asked, first line of each. */
    private fun work(c: VoiceNotesApp, upTo: Int = Int.MAX_VALUE): List<String> {
        val asked = ArrayList<String>()
        val ask = Connections.Ask { system, user, _, _ ->
            if (asked.size >= upTo) null
            else {
                asked += if (system == Highlighted.SYSTEM) "highlights:" + listOf(rise, wall, "tide").filter { "Highlighted: \"$it" in user }.map { it.substringBefore(' ') } else "other"
                if (system == Highlighted.SYSTEM) "1 | Slow work keeps what hurry takes away.\n2 | A little every day holds best in the end." else "NONE"
            }
        }
        val none = Connections.Ask { _, _, _, _ -> throw AssertionError("nothing to check or write") }
        try { c.connections.run(ask, {}, none, {}, none, {}, { false }, { _, _ -> }) } catch (_: Connections.Stopped) { assertEquals(upTo, asked.size) }
        return asked
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun aLongBookGivesItsHighlightsWithoutAYes() = run({ ready(it) }) {
        val c = vm.core
        val s = c.connections.status
        assertFalse(c.connections.hasWork)
        mark(c, "a", 40, rise); mark(c, "b", 60, wall, "Same with the garden wall")
        c.connections.refreshStatus()
        assertEquals("it waits for the charger", 1, s.value.waiting)
        assertEquals("both lines in one question, then their labels", listOf("highlights:[She, He]", "other"), work(c))
        assertEquals(Triple(0, 2, 2), s.value.let { Triple(it.waiting, it.points, it.mine) })
        assertTrue("the book itself still waits for a yes", c.connections.asksAbout(c.reads.get("book")!!))
        assertEquals(emptyList<String>(), work(c))

        // One more: only that one is read. One less: nothing to do.
        mark(c, "c", 10, line.trim())
        c.connections.refreshStatus()
        assertEquals(1, s.value.waiting)
        // It's a line that comes again and again, but it's shown to the model once.
        assertEquals(2, work(c).size)
        assertEquals(3, s.value.mine)
        c.reads.setMoments("book", c.reads.get("book")!!.moments.filter { it.id != "a" })
        c.connections.refreshStatus()
        assertEquals(0 to 2, s.value.waiting to s.value.mine)
        assertEquals(emptyList<String>(), work(c))
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun highlightsAreReadFirstAndACloseKeepsThem() = run({ ready(it, links = true) }) {
        val c = vm.core
        mark(c, "a", 40, rise); mark(c, "b", 60, wall)
        assertEquals(listOf("highlights:[She, He]"), work(c, 1))
        // 8 parts for key points and 4 for claims, then the labels.
        assertEquals(List(13) { "other" }, work(c))
        assertEquals(0, c.connections.status.value.waiting)
        // Turned off for the book: its highlights stay in.
        c.connections.answer("book", false)
        assertEquals(1 to 2, c.connections.status.value.let { it.items to it.mine })
    }

    // ---- what it looks like

    private fun seedInsight(c: VoiceNotesApp) {
        ready(c)
        c.reads.save(Read("invest", "", "Why small deposits win", "", at(1, 9, 0), listOf(Block("A modest amount added every month usually ends up larger than a big deposit made ten years later."))))
        mark(c, "a", 40, rise); mark(c, "b", 60, wall)
        fun point(src: String, t: String, q: String, b: Int, mine: Boolean) = JSONObject().put("s", src).put("t", t).put("q", q).put("at", -1).put("b", b).apply { if (mine) put("m", true) }
        val l = JSONObject().put("a", point("read:book", "A little work every day holds better than a lot at once.", wall, 60, true))
            .put("b", point("read:invest", "Small monthly amounts beat one big deposit made later.", "A modest amount added every month", 0, false))
            .put("tag", "steady small steps outlast one big push").put("tagB", "").put("score", 4.7)
            .put("why", "The wall stood because it went up one stone a day. The savings grew because a little went in every month.")
        File(c.filesDir, "connections/links.json").writeText(
            JSONObject().put("v", Connections.VERSION).put("madeAt", System.currentTimeMillis()).put("links", JSONArray().put(l)).put("maybe", JSONArray())
                .put("funnel", JSONObject().put("ideas", 14).put("pairs", 6).put("checked", 6).put("passed", 1).put("maybe", 0).put("unread", 0)).toString(),
        )
        c.connections.reload()
    }

    private fun insight(name: String, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ seedInsight(it) }) {
            val c = vm.core
            work(c, 1)
            c.connections.refreshStatus()
            vm.showTab(com.emilioeh.voicenotes.ui.Tab.TODAY)
            until("the tile") { has("hero-link") }
            compose.onNodeWithText("New insight from your highlight", useUnmergedTree = true).assertExists()
            shot("$name-today")
            vm.showTab(com.emilioeh.voicenotes.ui.Tab.LINKS)
            until("the insight") { has("links-list") && c.connections.shown().isNotEmpty() }
            fun whole() = compose.onAllNodesWithTag("link-marked", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { it.boundsInRoot.height >= it.size.height - 1 } == true
            for (i in 0 until 4) if (!whole()) scrollUp("links-list")
            until("the line") { has("link-marked") }
            assertEquals("only the side that's theirs", 1, compose.onAllNodesWithTag("link-marked", useUnmergedTree = true).fetchSemanticsNodes().size)
            shot("$name-insight")
            // A tap goes to the line in the book.
            compose.onAllNodesWithTag("link-marked", useUnmergedTree = true).onFirst().performClick()
            until("the text") { (vm.stack.value.last() as? Screen.Reading)?.jump?.block == 60 && has("reading-left") }
            compose.mainClock.advanceTimeBy(2_000)
            shot("$name-line")
            vm.back()
            // Not highlighted any more: the insight that came from it goes too.
            c.reads.setMoments("book", c.reads.get("book")!!.moments.filter { it.id != "b" })
            until("it gone") { !has("link-card") }
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun insightFoldedLight() = insight("mine-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun insightFoldedDark() = insight("mine-folded-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun insightOpenLight() = insight("mine-open-light")
    @Test @Config(qualifiers = "$OPEN-night") fun insightOpenDark() = insight("mine-open-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun insightBigText() = insight("mine-folded-bigtext", text = 1.5f)

    /** One they kept stays when the highlight goes, only without the yellow. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun aKeptInsightStays() = run({ seedInsight(it) }) {
        val c = vm.core
        c.connections.keep(c.connections.shown().single().link)
        assertTrue(c.connections.shown().single().markedA)
        c.reads.setMoments("book", emptyList())
        c.connections.shown().single().let { assertTrue(it.kept); assertFalse(it.markedA) }
        // Saved with it, so it comes back from the folder the same.
        c.connections.reloadAll()
        assertTrue(c.connections.shown().single().link.a.mine)
    }
}
