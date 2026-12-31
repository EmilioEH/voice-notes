package com.emilioeh.voicenotes

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import com.emilioeh.voicenotes.data.ReadFont
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.data.TimeLeft
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Chapter
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Written
import com.emilioeh.voicenotes.ui.AWAKE_MS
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
import kotlin.math.abs

/** Text size and font, the time left, the way back after a jump, and a screen that stays on. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ReadingComfortsTest : HomeStage() {
    @After fun asBefore() {
        app.settings.update { copy(theme = Theme.PHONE, readSize = Settings.READ_SIZE, readFont = ReadFont.USUAL, timeLeft = TimeLeft.CHAPTER) }
        AWAKE_MS = 10 * 60_000L
    }

    private val lines = listOf(
        "Every harbor keeps two clocks, one for the ships and one for the people who wait.",
        "Miss Plum wound the second one each morning, and she never once looked at the first.",
        "“It runs slow,” she said, “because that is what it's for.”",
        "The 3 boats came in on the evening tide with their lamps already lit.",
        "Nobody on the pier spoke until the last rope was tied.",
        "Then everyone spoke at once, the way people do when they have been brave for too long.",
    )

    private fun ready(c: VoiceNotesApp, theme: Theme) {
        seed(c, link = false)
        c.settings.update { copy(theme = theme, twoPages = false) }
        val m = c.models.byId("phonon-31m")!!
        m.allFiles.forEach { File(c.models.dir(m), it).apply { parentFile?.mkdirs(); writeText("test") } }
        c.models.rescan()
        c.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", false).commit()
        fun chapter(name: String, n: Int) = listOf(Block(name, heading = true)) + List(14) { k -> Block(List(3 + k % 3) { lines[(it + k + n) % lines.size] }.joinToString(" ")) }
        c.reads.save(
            Read(
                "book", "", "The Two Clocks", "Ann Made-up", at(0, 9, 0), chapter("The harbor", 0) + chapter("Slow time", 2) + chapter("What the lamps said", 4), view = Read.TEXT,
                contents = listOf(Chapter("The harbor", 0), Chapter("Slow time", 15), Chapter("What the lamps said", 30)),
            ),
        )
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")
    private fun place() = vm.core.reads.get("book")!!.position
    private fun settle(ms: Long = 1_500) { compose.mainClock.advanceTimeBy(ms); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); compose.mainClock.advanceTimeBy(300) }
    private fun swipe(from: Float = 0.75f, to: Float = 0.35f) {
        compose.onRoot().performTouchInput { swipeUp(startY = height * from, endY = height * to) }
        settle(3_000)
    }
    private fun left(): String? = if (!has("reading-left")) null else compose.onNode(androidx.compose.ui.test.hasTestTag("reading-left"), useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("")

    /** Where the line that sentence [i] starts on is, down the screen. */
    private fun lineOf(i: Int): Float {
        val r = vm.core.reads.get("book")!!
        val p = runBlocking { vm.textOf(r) }
        val b = p.paragraphs[i]
        val text = r.blocks[b].text
        val first = p.paragraphs.indexOf(b)
        val at = Written.starts(text, p.sentences.subList(first, p.paragraphs.lastIndexOf(b) + 1))[i - first]
        val node = compose.onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes().first()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return node.positionInRoot.y + out[0].getLineTop(out[0].getLineForOffset(at))
    }

    private fun read(name: String, theme: Theme = Theme.PHONE, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, theme) }) {
            compose.runOnIdle { vm.openRead("book") }
            until("the text") { has("reading") && has("reading-left") }
            swipe()
            val here = place()
            assertTrue("scrolled", here > 0)
            shot("$name-text")

            // Every size and font: the line of the place stays on the screen where it was, and the place is kept.
            val y = lineOf(here)
            tag("type").performClick()
            until("the choices") { has("type-choices") }
            settle()
            whole("$name-type")
            for (s in listOf("type-size-29", "type-size-15", "type-bigger", "type-font-literata", "type-size-25", "type-font-easy", "type-smaller")) {
                tag(s).performClick()
                settle(400)
                assertEquals("the place after $s", here, place())
                assertTrue("the line moved after $s: $y to ${lineOf(here)}", abs(lineOf(here) - y) < 3f)
            }
            assertEquals(22 to ReadFont.EASY, vm.core.settings.current.let { it.readSize to it.readFont })
            whole("$name-type-easy")
            tag("type-font-literata").performClick()
            tag("type-size-25").performClick()
            settle(400)
            whole("$name-type-literata")
            compose.runOnIdle { screen.onActivity { it.onBackPressedDispatcher.onBackPressed() } }
            settle()
            assertEquals(here, place())
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = read("comfort-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = read("comfort-folded-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedOled() = read("comfort-folded-oled", Theme.OLED)
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedBigText() = read("comfort-folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-notnight") fun openLight() = read("comfort-open-light")
    @Test @Config(qualifiers = "$OPEN-night") fun openDark() = read("comfort-open-dark")
    @Test @Config(qualifiers = "$OPEN-night") fun openOled() = read("comfort-open-oled", Theme.OLED)

    /** A picked sentence halfway down keeps its line too, and the last lines of the book don't lose the place. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun pickedAndLast() = run({ ready(it, Theme.PHONE) }) {
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        swipe(); swipe()
        // Wherever a line is, not in the room between two paragraphs.
        for (y in listOf(0.6f, 0.62f, 0.64f)) if (!has("sentence-here")) {
            compose.onRoot().performTouchInput { down(Offset(width * 0.4f, height * y)); up() }
            settle()
        }
        assertTrue("a sentence is picked", has("sentence-here"))
        val here = place()
        assertTrue(here > 0)
        val y = lineOf(here)
        for (s in listOf(29, 15, 22)) {
            compose.runOnIdle { vm.core.settings.update { copy(readSize = s) } }
            settle(400)
            assertEquals(here, place())
            assertTrue("the picked line moved at $s: $y to ${lineOf(here)}", abs(lineOf(here) - y) < 3f)
        }
        assertTrue("still picked", has("sentence-here"))
        shot("comfort-picked")
        repeat(14) { swipe(0.8f, 0.2f) }
        val last = place()
        for (s in listOf(15, 29, 19)) {
            compose.runOnIdle { vm.core.settings.update { copy(readSize = s) } }
            settle(400)
            assertEquals("at the end, size $s", last, place())
        }
    }

    /** Tapping the title goes from the chapter's time to the book's, to none, and round again. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun timeLeft() = run({ ready(it, Theme.PHONE) }) {
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        assertTrue("${left()}", left()!!.endsWith("min left in chapter"))
        tag("reading-title").performClick(); settle(300)
        assertTrue("${left()}", left()!!.endsWith("min left in book"))
        shot("comfort-left-book")
        tag("reading-title").performClick(); settle(300)
        assertEquals(null, left())
        shot("comfort-left-hidden")
        tag("reading-title").performClick(); settle(300)
        assertTrue("${left()}", left()!!.endsWith("in chapter"))
    }

    private fun jumpTo(title: String) {
        tag("outline").performClick()
        until("the outline") { has("contents-list") }
        compose.onNode(androidx.compose.ui.test.hasText(title) and androidx.compose.ui.test.hasClickAction()).performClick()
        until("the way back") { has("came-from") }
        settle()
    }

    private fun jumps(name: String, theme: Theme = Theme.PHONE) = run({ ready(it, theme) }) {
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        swipe()
        val here = place()
        val y = lineOf(here)
        jumpTo("Slow time")
        assertTrue(place() > here)
        shot("$name-jumped")
        assertTrue("the way back covers words", tag("came-from").fetchSemanticsNode().boundsInRoot.top >= tag("reading").fetchSemanticsNode().boundsInRoot.bottom)
        // A look around there, and another jump: it still leads back to the reading.
        swipe(0.6f, 0.5f)
        assertTrue("a small move keeps the way back", has("came-from"))
        jumpTo("What the lamps said")
        tag("came-from-back").performClick()
        settle()
        assertEquals(here, place())
        assertFalse(has("came-from"))
        assertTrue("back near the top: ${lineOf(here)}, it was at $y", lineOf(here) <= y + 40f)
        shot("$name-back")
        // Reading on over there lets it go.
        jumpTo("Slow time")
        swipe(0.75f, 0.1f); swipe(0.75f, 0.1f)
        assertFalse("still offered after reading on", has("came-from"))
        // And so does the cross.
        jumpTo("What the lamps said")
        val there = place()
        tag("came-from-stay").performClick()
        settle()
        assertFalse(has("came-from"))
        assertEquals(there, place())
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun jumpsLight() = jumps("comfort-jump-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun jumpsOled() = jumps("comfort-jump-oled", Theme.OLED)
    @Test @Config(qualifiers = "$OPEN-night") fun jumpsOpen() = jumps("comfort-jump-open")

    private fun player(name: String, theme: Theme = Theme.PHONE) = run({ ready(it, theme) }) {
        val l = vm.core.listener
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        swipe()
        val here = place()
        compose.runOnIdle { vm.replaceTop(com.emilioeh.voicenotes.ui.Screen.Focus("book")) }
        until("the player") { has("read-text") && has("para-current") && l.state.value.sentences.isNotEmpty() }
        settle()
        shot("$name-usual")
        tag("type").performClick()
        until("the choices") { has("type-choices") }
        tag("type-font-literata").performClick()
        tag("type-size-25").performClick()
        settle()
        whole("$name-type")
        assertEquals(here, l.state.value.sentence)
        assertEquals(here, place())
        assertTrue("the sentence being read left the view", has("para-current"))
        l.close()
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun playerFolded() = player("comfort-player-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun playerFoldedDark() = player("comfort-player-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun playerOpen() = player("comfort-player-open")

    /** Where the line being read is in the player's text, from 0 at its top to 1 at its bottom. */
    private fun lineInPlayer(): Float {
        val st = vm.core.listener.state.value
        val node = compose.onNode(androidx.compose.ui.test.hasTestTag("para-current"), useUnmergedTree = true).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        val at = out[0].layoutInput.text.text.indexOf(st.sentences[st.sentence])
        val line = out[0].getLineForOffset(at)
        val pane = compose.onNode(androidx.compose.ui.test.hasTestTag("reading-text"), useUnmergedTree = true).fetchSemanticsNode()
        return (node.positionInRoot.y + (out[0].getLineTop(line) + out[0].getLineBottom(line)) / 2 - pane.positionInRoot.y) / pane.size.height
    }
    private fun bar(at: Float) { tag("progress").performTouchInput { down(Offset(width * at, height / 2f)); up() }; settle() }

    private fun playerJumps(name: String, theme: Theme = Theme.PHONE) = run({ ready(it, theme) }) {
        val l = vm.core.listener
        vm.core.settings.update { copy(readFont = ReadFont.EASY) }
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        swipe()
        val here = place()
        compose.runOnIdle { vm.replaceTop(com.emilioeh.voicenotes.ui.Screen.Focus("book")) }
        until("the player") { has("para-current") && l.state.value.sentences.isNotEmpty() }
        settle(4_000)
        l.clearError()
        assertFalse("no way back before a jump", has("came-from"))

        // Along the bar, anywhere in the chapter: the line it lands on is clear of the soft edges.
        for (at in listOf(0.45f, 0.52f, 0.6f, 0.67f, 0.73f, 0.81f, 0.9f)) {
            bar(at)
            assertTrue("moved", l.state.value.sentence > here + 3)
            assertTrue("after $at the line is at ${lineInPlayer()}", lineInPlayer() in 0.25f..0.75f)
            assertTrue("the way back after $at", has("came-from"))
            assertFalse("only one button", has("back-to-here"))
        }
        shot("$name-jumped")
        tag("came-from-back").performClick(); settle()
        assertEquals("back where it was, past every jump", here, l.state.value.sentence)
        assertFalse(has("came-from"))
        assertTrue("back at ${lineInPlayer()}", lineInPlayer() in 0.25f..0.75f)

        // A sentence close by in the text is no jump.
        compose.runOnIdle { l.seek(here) }; settle()
        tag("para-current").performClick(); settle()
        assertFalse("a tap close by", has("came-from"))

        // From the outline, then on to the text: the way back goes along.
        compose.runOnIdle { l.seek(here) }; settle()
        jumpTo("What the lamps said")
        assertTrue("the outline's line at ${lineInPlayer()}", lineInPlayer() in 0.25f..0.75f)
        tag("read-text").performClick()
        until("the text") { has("reading") && has("came-from") }
        settle()
        tag("came-from-back").performClick(); settle()
        assertEquals(here, place())
        assertFalse(has("came-from"))

        // The cross stays there. Scrolled away, the other button comes, on its own.
        compose.runOnIdle { vm.replaceTop(com.emilioeh.voicenotes.ui.Screen.Focus("book")) }
        until("the player") { has("para-current") }
        settle(); l.clearError(); settle()
        bar(0.7f)
        val there = l.state.value.sentence
        repeat(3) { tag("reading-text").performTouchInput { swipeUp(startY = height * 0.6f, endY = height * 0.05f) }; settle(2_000) }
        assertTrue(has("came-from") && !has("back-to-here"))
        tag("came-from-stay").performClick(); settle()
        assertEquals(there, l.state.value.sentence)
        assertTrue(!has("came-from") && has("back-to-here"))
        shot("$name-scrolled")

        // In focus mode it's above the bar.
        tag("focus-toggle").performClick(); settle(2_000)
        bar(0.1f)
        assertTrue("in focus mode", has("came-from"))
        shot("$name-focus")
        tag("focus-toggle").performClick(); settle(2_000)
        assertTrue(has("came-from"))

        // Closed and opened again, it's forgotten.
        compose.runOnIdle { vm.back() }
        until("home") { has("overflow") && !has("read-text") }
        compose.runOnIdle { vm.openRead("book") }
        until("the player") { has("read-text") }
        settle()
        assertFalse("after closing it", has("came-from"))
        l.close()
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun playerJumpsOled() = playerJumps("comfort-playerjump-oled", Theme.OLED)
    @Test @Config(qualifiers = "$FOLDED-notnight") fun playerJumpsLight() = playerJumps("comfort-playerjump-light")
    @Test @Config(qualifiers = "$OPEN-night") fun playerJumpsOpen() = playerJumps("comfort-playerjump-open")

    private fun staysOn(v: View): Boolean = v.keepScreenOn || v is ViewGroup && (0 until v.childCount).any { staysOn(v.getChildAt(it)) }

    /** On while reading, off after a long time without a touch, on again with one, and left alone elsewhere. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun screenStaysOn() = run({ ready(it, Theme.PHONE) }) {
        AWAKE_MS = 20_000L
        fun on(): Boolean { var r = false; screen.onActivity { r = staysOn(it.window.decorView) }; return r }
        assertFalse("home", on())
        compose.runOnIdle { vm.openRead("book") }
        until("the text") { has("reading") && has("reading-left") }
        assertTrue("reading", on())
        settle(21_000)
        assertFalse("nobody touched it", on())
        swipe()
        assertTrue("touched", on())
        // The player takes over as the text leaves, and gives it back.
        compose.runOnIdle { vm.replaceTop(com.emilioeh.voicenotes.ui.Screen.Focus("book")) }
        until("the player") { has("read-text") && !has("reading") }
        settle(25_000)
        assertTrue("the player keeps it on", on())
        compose.runOnIdle { vm.back() }
        until("home") { has("overflow") && !has("read-text") }
        settle()
        assertFalse("home again", on())
        vm.core.listener.close()
    }

    /** The choices are kept like the other settings. */
    @Test fun kept() {
        app.settings.update { copy(readSize = 25, readFont = ReadFont.EASY, timeLeft = TimeLeft.WHOLE) }
        val s = Settings(app).current
        assertEquals(Triple(25, ReadFont.EASY, TimeLeft.WHOLE), Triple(s.readSize, s.readFont, s.timeLeft))
        app.getSharedPreferences("settings", 0).edit().putInt("read_size", 20).commit()
        assertEquals("a size there isn't goes to the nearest", 19, Settings(app).current.readSize)
    }

    /** Both fonts come with their licenses. */
    @Test fun licensesInTheApp() {
        for (f in listOf("literata", "atkinsonhyperlegiblenext")) assertTrue(app.assets.open("fonts/$f-OFL.txt").bufferedReader().readText().contains("SIL OPEN FONT LICENSE"))
    }
}
