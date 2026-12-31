package com.emilioeh.voicenotes

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.emilioeh.voicenotes.data.ReadFont
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Chapter
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/** The open phone as an open book: every word on its pages, turned by a swipe, a finger or a tap, and all the marks on them. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TwoPagesTest : HomeStage() {
    @After fun asBefore() { app.settings.update { copy(theme = Theme.PHONE, readSize = Settings.READ_SIZE, readFont = ReadFont.USUAL, twoPages = true) } }

    private val lines = listOf(
        "Every harbor keeps two clocks, one for the ships and one for the people who wait.",
        "Miss Plum wound the second one each morning, and she never once looked at the first.",
        "“It runs slow,” she said, “because that is what it's for.”",
        "The 3 boats came in on the evening tide with their lamps already lit.",
        "Nobody on the pier spoke until the last rope was tied.",
        "Then everyone spoke at once, the way people do when they have been brave for too long.",
        "A clock that is kept for waiting has a softer tick.",
    )

    private fun ready(c: VoiceNotesApp, theme: Theme = Theme.PHONE, book: Boolean = true) {
        seed(c, link = false)
        c.settings.update { copy(theme = theme, twoPages = true) }
        val m = c.models.byId("phonon-31m")!!
        m.allFiles.forEach { File(c.models.dir(m), it).apply { parentFile?.mkdirs(); writeText("test") } }
        c.models.rescan()
        c.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", false).commit()
        fun chapter(name: String, n: Int) = listOf(Block(name, heading = true)) + List(16) { k -> Block(List(2 + (k * 3 + n) % 5) { lines[(it + k + n) % lines.size] }.joinToString(" ") + " That was part ${k + 1} of $name.") }
        c.reads.save(
            Read(
                "book", "", "The Two Clocks", "Ann Made-up", at(0, 9, 0), chapter("The harbor", 0) + chapter("Slow time", 2) + chapter("What the lamps said", 4), view = Read.TEXT,
                contents = if (book) listOf(Chapter("The harbor", 0), Chapter("Slow time", 17), Chapter("What the lamps said", 34)) else null,
            ),
        )
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")
    private fun settle(ms: Long = 1_500) {
        repeat(3) { compose.mainClock.advanceTimeBy(ms / 3); Thread.sleep(15); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        compose.mainClock.advanceTimeBy(300)
    }
    private fun read() = vm.core.reads.get("book")!!
    private fun place() = read().position
    private fun openPages() {
        compose.runOnIdle { vm.openRead("book") }
        until("the pages") { has("page-left") && has("page-right") && has("reading-left") }
        settle()
    }

    private fun words(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("").orEmpty()
    private fun pieces(page: String) = compose.onAllNodes(hasAnyAncestor(hasTestTag(page)) and (hasTestTag("text-block") or hasTestTag("sentence-here")), useUnmergedTree = true).fetchSemanticsNodes()
    private fun shownWords() = (pieces("page-left") + pieces("page-right")).joinToString(" ") { words(it) }
    private fun flat(t: String) = t.replace(Regex("\\s+"), " ").trim()
    /** As it stands on the page: what's said spells its numbers out. */
    private fun sentence(i: Int) = runBlocking { vm.textOf(read()) }!!.sentences[i].replace("The three", "The 3")

    /** Everything on the pages is inside them, clear of the edges and the bottom. */
    private fun inside() {
        val all = tag("reading").fetchSemanticsNode().boundsInRoot
        for (page in listOf("page-left", "page-right")) {
            val at = compose.onNode(hasTestTag(page), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            var y = 0f
            for (n in pieces(page)) {
                val b = Rect(n.positionInRoot, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat()))
                assertTrue("$b is over the piece above it", b.top >= y - 1.5f)
                y = b.bottom
                assertTrue("$b runs off $at", b.left >= at.left && b.right <= at.right && b.bottom <= all.bottom - 50)
            }
        }
    }

    private fun turning(name: String, theme: Theme = Theme.PHONE, text: Float = 1f, book: Boolean = true) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, theme, book) }) {
            openPages()
            shot("$name-first")
            inside()
            assertFalse("nothing before the first page", has("page-before"))
            // Through the whole book with taps on the edge: every word comes once, in order.
            val seen = mutableListOf(shownWords())
            var at = place()
            for (i in 0 until 60) {
                if (!has("page-next")) break
                tag("page-next").performClick(); settle()
                inside()
                assertTrue("the place went from $at to ${place()}", place() > at)
                at = place()
                assertTrue("the place is on the pages: $at ${sentence(at)}, on ${shownWords()}", flat(sentence(at)).take(12) in flat(shownWords()) || flat(shownWords()).endsWith(flat(sentence(at)).takeLast(6)))
                seen += shownWords()
                if (i == 0) shot("$name-second")
            }
            assertEquals(flat(read().blocks.joinToString(" ") { it.text }), flat(seen.joinToString(" ")))
            shot("$name-last")
            // And back again, by swiping: the same pages.
            for (k in seen.size - 2 downTo 0) {
                compose.onRoot().performTouchInput { down(Offset(width * 0.3f, height * 0.6f)); for (j in 1..6) moveTo(Offset(width * (0.3f + j * 0.07f), height * 0.6f)); up() }
                settle()
                assertEquals("page $k on the way back", flat(seen[k]), flat(shownWords()))
            }
            assertEquals(0, place())
            assertFalse(has("page-before"))
            // Past the first page there's nothing to turn.
            compose.onRoot().performTouchInput { down(Offset(width * 0.3f, height * 0.6f)); for (j in 1..6) moveTo(Offset(width * (0.3f + j * 0.07f), height * 0.6f)); up() }
            settle()
            assertEquals(flat(seen[0]), flat(shownWords()))
        }
    }

    @Test @Config(qualifiers = "$OPEN-notnight") fun turnLight() = turning("pages-light")
    @Test @Config(qualifiers = "$OPEN-night") fun turnDark() = turning("pages-dark")
    @Test @Config(qualifiers = "$OPEN-night") fun turnOled() = turning("pages-oled", Theme.OLED)
    @Test @Config(qualifiers = "$OPEN-notnight") fun turnBigText() = turning("pages-bigtext", text = 1.4f)
    @Test @Config(qualifiers = "$OPEN-notnight") fun turnNoChapters() = turning("pages-article", book = false)

    /** A page follows the finger, and lies down on the side it's let go. */
    private fun dragging(name: String, theme: Theme = Theme.PHONE) = run({ ready(it, theme) }) {
        openPages()
        tag("page-next").performClick(); settle()
        val here = shownWords()
        fun pull(from: Float, to: List<Float>, pictures: Boolean) {
            compose.onRoot().performTouchInput { down(Offset(width * from, height * 0.6f)) }
            to.forEachIndexed { i, x ->
                compose.onRoot().performTouchInput { advanceEventTime(200); moveTo(Offset(width * x, height * 0.6f)) }
                compose.mainClock.advanceTimeBy(64)
                if (pictures) shot("$name-turn-${i + 1}")
            }
        }
        // Only a little: it falls back.
        pull(0.9f, listOf(0.86f, 0.82f), false)
        compose.onRoot().performTouchInput { advanceEventTime(300); move(); up() }; settle()
        assertEquals(here, shownWords())
        pull(0.95f, listOf(0.9f, 0.75f, 0.55f, 0.42f, 0.2f), true)
        compose.onRoot().performTouchInput { advanceEventTime(300); move(); up() }; settle()
        val next = shownWords()
        assertTrue(next != here)
        // Pulled back over from the left.
        pull(0.05f, listOf(0.1f, 0.4f, 0.8f), false)
        compose.onRoot().performTouchInput { advanceEventTime(300); move(); up() }; settle()
        assertEquals(here, shownWords())
        // Two quick taps are two pages, whatever's still in the air. One on each side changes nothing.
        tag("page-next").performClick(); compose.mainClock.advanceTimeBy(96)
        tag("page-before").performClick(); settle()
        assertEquals(here, shownWords())
        tag("page-next").performClick(); compose.mainClock.advanceTimeBy(96)
        tag("page-next").performClick(); settle()
        tag("page-before").performClick(); settle()
        assertEquals(next, shownWords())
        // Two swipes, the second while the first page is still coming down: two pages. A pull back catches the one in the air.
        tag("page-before").performClick(); settle()
        fun flick(on: Boolean) = compose.onRoot().performTouchInput { down(Offset(width * 0.6f, height * 0.6f)); for (j in 1..5) { advanceEventTime(12); moveBy(Offset((if (on) -1 else 1) * width * 0.05f, 0f)) }; up() }
        flick(true); compose.mainClock.advanceTimeBy(96); flick(true); settle()
        assertTrue("two swipes turned one page", shownWords() != next && shownWords() != here)
        flick(false); compose.mainClock.advanceTimeBy(96); flick(false); settle()
        assertEquals("two swipes back", here, shownWords())
        flick(true); compose.mainClock.advanceTimeBy(96); flick(false); settle()
        assertEquals("a change of mind", here, shownWords())
    }

    @Test @Config(qualifiers = "$OPEN-notnight") fun dragLight() = dragging("pages-light")
    @Test @Config(qualifiers = "$OPEN-night") fun dragDark() = dragging("pages-dark")
    @Test @Config(qualifiers = "$OPEN-night") fun dragOled() = dragging("pages-oled", Theme.OLED)

    private fun tapOn(n: SemanticsNode, x: Float, y: Float) {
        val p = n.positionInRoot + Offset(n.size.width * x, n.size.height * y)
        compose.onRoot().performTouchInput { down(p); up() }
        settle()
    }
    private fun drag(tag: String, to: Offset) {
        val n = compose.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode()
        val from = n.positionInRoot + Offset(n.size.width / 2f, n.size.height / 2f)
        compose.onRoot().performTouchInput { down(from); for (k in 1..12) moveTo(from + (to - from) * (k / 12f)); up() }
        settle()
    }

    /** Highlights over the fold, words held at every edge, and notes. */
    private fun marks(name: String, theme: Theme = Theme.PHONE) = run({ ready(it, theme) }) {
        openPages()
        fun moments() = read().moments
        // The last line of the left page, taken on into the right one.
        tapOn(pieces("page-left").last(), 0.3f, 0.95f)
        assertTrue(has("pick-bar") && has("pick-start") && has("pick-end"))
        val bar = tag("pick-bar").fetchSemanticsNode().boundsInRoot
        val low = pieces("page-left").last().let { it.positionInRoot.y + it.size.height }
        assertTrue("the buttons $bar cover the line at $low", bar.bottom < low - 60 || bar.top > low)
        shot("$name-low")
        val right = pieces("page-right").first()
        drag("pick-end", right.positionInRoot + Offset(right.size.width * 0.5f, 60f))
        shot("$name-over")
        tag("pick-highlight").performClick(); settle(300)
        val m = moments().single()
        assertTrue("runs onto the next page: ${m.text}", m.span!!.to > m.span!!.from || m.text.length > 60)
        assertFalse(has("pick-bar"))
        settle(6_000)
        shot("$name-kept")
        // From the other page it's the same highlight.
        tapOn(pieces("page-right").first(), 0.1f, 10f / pieces("page-right").first().size.height)
        assertTrue(has("pick-remove"))
        tapOn(pieces("page-right").first(), 0.1f, 10f / pieces("page-right").first().size.height)
        assertFalse(has("pick-bar"))
        // A line that runs on over the page stays picked when it's turned, and one that doesn't is let go.
        tapOn(pieces("page-right")[2], 0.3f, 0.2f)
        assertTrue(has("pick-bar"))
        tag("page-next").performClick(); settle()
        assertFalse(has("pick-bar"))
        tag("page-before").performClick(); settle()
        assertEquals("no change to the highlight", listOf(m), moments())
        // A note on the last line of the right page: its pencil stands in the text, and the buttons leave the line in sight.
        tapOn(pieces("page-right").last(), 0.3f, 0.97f)
        until("the buttons") { has("pick-note") }
        val under = pieces("page-right").last().let { it.positionInRoot.y + it.size.height }
        settle()
        val buttons = tag("pick-bar").fetchSemanticsNode().boundsInRoot
        assertTrue("the buttons $buttons cover the line at $under", buttons.bottom < under - 30 || buttons.top > under)
        tag("pick-note").performClick(); until("the note") { has("note-text") }; settle()
        whole("$name-noting")
        tag("note-text").performTextInput("She sounds like my grandmother.")
        tag("note-save").performClick(); settle(3_000)
        assertEquals(2, moments().size)
        shot("$name-note")

        // Words held in the four corners: the card is whole, and beside its word.
        val root = compose.onRoot().fetchSemanticsNode().size
        for ((k, spot) in listOf(pieces("page-left")[1] to Offset(8f, 12f), pieces("page-right").first() to Offset(-14f, 12f), pieces("page-left").last() to Offset(8f, -14f), pieces("page-right").last() to Offset(-60f, -14f)).withIndex()) {
            val (n, by) = spot
            val p = n.positionInRoot + Offset(if (by.x < 0) n.size.width + by.x else by.x, if (by.y < 0) n.size.height + by.y else by.y)
            compose.onRoot().performTouchInput { down(p); advanceEventTime(900); move(); up() }
            until("the card of word $k") { has("word-card") }
            settle(600)
            whole("$name-word-${k + 1}")
            val c = compose.onNode(hasTestTag("word-card"), useUnmergedTree = true).fetchSemanticsNode()
            assertTrue("card $k is cut", c.size.width <= root.width && c.boundsInRoot.height >= c.size.height - 1)
            tag("word-copy").performClick(); until("no card") { !has("word-card") }
        }
    }

    @Test @Config(qualifiers = "$OPEN-notnight") fun marksLight() = marks("pages-mark-light")
    @Test @Config(qualifiers = "$OPEN-night") fun marksDark() = marks("pages-mark-dark")

    /** Sizes, fonts, one page or two, jumps, and folding: the place stays. */
    private fun places(name: String, theme: Theme = Theme.PHONE) = run({ ready(it, theme) }) {
        openPages()
        repeat(2) { tag("page-next").performClick(); settle() }
        val here = place()
        val words = flat(sentence(here)).take(14)
        tag("type").performClick(); until("the choices") { has("type-choices") }; settle()
        assertTrue(has("type-two") && has("type-one"))
        whole("$name-type")
        for (s in listOf("type-size-29", "type-size-15", "type-font-literata", "type-size-25", "type-font-easy", "type-size-19")) {
            tag(s).performClick(); settle()
            assertEquals("the place after $s", here, place())
            until("the line after $s") { words in flat(shownWords()) }
            inside()
        }
        whole("$name-type-easy")
        tag("type-one").performClick(); settle()
        assertTrue(!has("page-left") && has("reading"))
        assertEquals(here, place())
        whole("$name-one")
        tag("type-two").performClick(); until("two pages") { has("page-left") }; settle()
        assertEquals(here, place())
        assertTrue(words in flat(shownWords()))
        compose.runOnIdle { screen.onActivity { it.onBackPressedDispatcher.onBackPressed() } }
        settle()

        // Folded and opened again, wherever it is.
        fun size(q: String) { RuntimeEnvironment.setQualifiers("+$q"); screen.recreate(); compose.mainClock.advanceTimeBy(500); screen.onActivity { a -> vm = androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java] }; compose.runOnIdle { vm.openRead("book") }; settle() }
        size(FOLDED)
        until("one page") { has("reading") && !has("page-left") && has("reading-left") }
        assertEquals(here, place())
        size(OPEN)
        until("two pages again") { has("page-left") }
        settle()
        assertEquals(here, place())
        assertTrue("opened at the same words", words in flat(shownWords()))

        // Another chapter from the outline, with the way back under the pages. Two pages on, it goes.
        fun jump(title: String) {
            tag("outline").performClick(); until("the outline") { has("contents-list") }
            compose.onNode(hasText(title) and hasClickAction()).performClick()
            until("the way back") { has("came-from") }; settle()
        }
        jump("What the lamps said")
        assertTrue(shownWords().startsWith("What the lamps said"))
        shot("$name-jumped")
        inside()
        val back = tag("came-from").fetchSemanticsNode().boundsInRoot
        assertTrue("the way back covers words", (pieces("page-left") + pieces("page-right")).all { it.positionInRoot.y + it.size.height <= back.top + 1 })
        tag("page-next").performClick(); settle()
        assertTrue("one page on it's still there", has("came-from"))
        tag("came-from-back").performClick(); settle()
        assertEquals(here, place())
        assertTrue(words in flat(shownWords()))
        assertFalse(has("came-from"))
        jump("What the lamps said")
        repeat(2) { tag("page-next").performClick(); settle() }
        assertFalse("reading on lets it go", has("came-from"))

        // Read aloud in the player, then back in the text: open where the voice got to.
        val l = vm.core.listener
        tag("listen").performClick()
        until("the player") { has("read-text") && l.state.value.let { it.readId == "book" && it.sentences.isNotEmpty() } }
        assertFalse("the player's Aa has no pages to choose", has("page-left"))
        until("the voice to give up") { l.state.value.error != null }
        l.clearError()
        l.seek(20); settle()
        tag("read-text").performClick()
        until("the pages again") { has("page-left") && !has("read-text") }
        settle(600)
        assertEquals(20, place())
        assertTrue("the voice's line is on the pages", flat(sentence(20)).take(14) in flat(shownWords()))
        assertTrue("and lit", has("sentence-here"))
        shot("$name-from-player")
        l.close()
    }

    @Test @Config(qualifiers = "$OPEN-notnight") fun placesLight() = places("pages-place-light")
    @Test @Config(qualifiers = "$OPEN-night") fun placesOled() = places("pages-place-oled", Theme.OLED)

    /** A folded phone has no two pages, and nothing to choose about them. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedHasOne() = run({ ready(it) }) {
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        assertFalse(has("page-left"))
        tag("type").performClick(); until("the choices") { has("type-choices") }
        assertFalse(has("type-two"))
        compose.runOnIdle { vm.replaceTop(Screen.Focus("book")) }
        until("the player") { has("read-text") }
        vm.core.listener.close()
    }
}
