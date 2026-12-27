package com.emilioeh.voicenotes

import android.content.Context
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.emilioeh.voicenotes.data.Connections
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Links and fact checks in long pieces: they wait for a yes, and the work goes on where it stopped when
 * Android closes the app (Dec 27: a book was started over every night). The models are stand-ins that find nothing.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LongPiecesTest : HomeStage() {
    private val line = "The tide came in twice that day, and nobody on the pier looked at the clock. "

    /** A made-up piece of about [words] words. */
    private fun piece(id: String, words: Int, links: Boolean? = null) =
        Read(id, "", "The tide table and other quiet books", "", at(0, 9, 0), List(words / 160) { Block(line.repeat(10)) }, position = 5, links = links)

    private fun ready(c: VoiceNotesApp, vararg reads: Read) {
        clear(c)
        val m = c.models.byId("phonon-31m")!!
        (c.connections.models + m).forEach { x -> x.allFiles.forEach { File(c.models.dir(x), it).apply { parentFile?.mkdirs(); writeText("test") } } }
        c.models.rescan()
        reads.forEach { c.reads.save(it) }
        c.connections.reloadAll()
        assertTrue(c.connections.modelsReady)
    }

    /** Runs the work, closed after [upTo] answers. Returns how many answers the model gave. */
    private fun work(c: VoiceNotesApp, upTo: Int = Int.MAX_VALUE): Int {
        var n = 0
        val ask = Connections.Ask { _, _, _, _ -> if (n >= upTo) null else { n++; "NONE" } }
        val none = Connections.Ask { _, _, _, _ -> throw AssertionError("nothing to check or write") }
        try {
            c.connections.run(ask, {}, none, {}, none, {}, { false }, { _, _ -> })
            assertTrue("it should have been closed", upTo == Int.MAX_VALUE)
        } catch (_: Connections.Stopped) {
            assertEquals(upTo, n)
        }
        return n
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun aCloseNeverStartsAPieceOver() = run({ ready(it, piece("tide", 9_700)) }) {
        val c = vm.core
        assertEquals(1, c.connections.status.value.waiting)
        // 8 parts for key points, then 4 for claims: 12 answers in all, however often it's closed.
        assertEquals(12, work(c, 3) + work(c, 2) + work(c, 1) + work(c, 4) + work(c))
        assertEquals(0, c.connections.status.value.waiting)
        assertEquals(0, work(c))
        // A changed piece is read again.
        c.reads.save(piece("tide", 9_700).copy(title = "Another title"))
        assertEquals(12, work(c, 11) + work(c))
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun aLongPieceWaitsForAYes() = run({ ready(it, piece("tide", 12_000), piece("note", 900)) }) {
        val c = vm.core
        val links = c.connections
        assertTrue(links.asksAbout(c.reads.get("tide")!!))
        assertFalse(links.asksAbout(c.reads.get("note")!!))
        // The short one gets everything by itself: one part for key points, one for claims.
        assertEquals(1, links.status.value.waiting)
        assertEquals(2, work(c))
        assertFalse("nothing to do until there's an answer", links.hasWork)

        links.answer("tide", false)
        assertFalse(links.asksAbout(c.reads.get("tide")!!))
        assertEquals(0, work(c))

        // Changed his mind from the menu, closed halfway, changed it back and forth: what was read stays read.
        links.answer("tide", true)
        assertTrue(links.hasWork)
        work(c, 5)
        links.answer("tide", false)
        assertFalse(links.hasWork)
        assertEquals(0, work(c))
        links.answer("tide", true)
        assertEquals(7, work(c))
        assertFalse(links.hasWork)
    }

    /** One that was already done before there was a question isn't asked about; a half-done one is. */
    @Test @Config(qualifiers = "$FOLDED-night") fun piecesFromBefore() = run({ ready(it, piece("done", 12_000, links = true)) }) {
        val c = vm.core
        work(c)
        c.reads.save(c.reads.get("done")!!.copy(links = null))
        assertFalse(c.connections.asksAbout(c.reads.get("done")!!))
        c.reads.save(piece("half", 13_000, links = true))
        work(c, 9)
        c.reads.save(c.reads.get("half")!!.copy(links = null))
        c.connections.refreshStatus()
        assertTrue(c.connections.asksAbout(c.reads.get("half")!!))
        assertFalse(c.connections.hasWork)
    }

    /** The answer sits in the piece's own file, which is what's saved to his folder and brought back. */
    @Test fun theAnswerIsSavedWithThePiece() {
        fun back(r: Read) = Read.fromJson(JSONObject(r.toJson().toString()))
        assertNull(back(piece("tide", 320)).links)
        assertEquals(true, back(piece("tide", 320, true)).links)
        assertEquals(false, back(piece("tide", 320, false)).links)
    }

    private fun question(name: String, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        app.getSharedPreferences("listen", Context.MODE_PRIVATE).edit().putBoolean("focus_mode", false).commit()
        run({ ready(it, piece("tide", 12_000)) }) {
            vm.navigate(Screen.Focus("tide"))
            until("the question") { has("links-question") && vm.core.listener.state.value.sentences.isNotEmpty() }
            // There's no engine for the voice on the computer that draws these.
            until("the voice to give up") { vm.core.listener.state.value.error != null }
            vm.core.listener.clearError()
            compose.mainClock.advanceTimeBy(1_000)
            for (t in listOf("links-yes", "links-no", "links-question")) {
                val n = tag(t).fetchSemanticsNode()
                assertTrue("$t is cut off", n.boundsInRoot.height >= n.size.height - 1 && n.boundsInRoot.width >= n.size.width - 1)
            }
            // It has its own place: neither the voice nor the word being said is under it.
            fun box(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode().let { androidx.compose.ui.geometry.Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }
            for (t in listOf("voice", "word")) assertTrue("$t starts at ${box(t).top}, the question ends at ${box("links-question").bottom}", box(t).top >= box("links-question").bottom - 1)
            shot("$name-player")
            // The Links page asks too, and names it.
            vm.back()
            vm.showTab(com.emilioeh.voicenotes.ui.Tab.LINKS)
            until("the question on Links") { has("links-question") && has("links-list") }
            shot("$name-links")
            tag("links-no").performClick()
            until("the answer") { vm.core.reads.get("tide")!!.links == false && !has("links-question") }
            // Later, from the piece's menu.
            vm.navigate(Screen.Focus("tide"))
            until("the player") { has("voice-chip") }
            assertFalse(has("links-question"))
            vm.core.listener.clearError()
            compose.onNodeWithContentDescription("More options").performClick()
            until("the menu") { has("menu-links") }
            tag("menu-links").performClick()
            until("the other answer") { vm.core.reads.get("tide")!!.links == true }
            until("the menu gone") { !has("menu-links") }
            vm.core.listener.clearError()
            compose.onNodeWithContentDescription("More options").performClick()
            until("the menu") { has("menu-links") }
            captureScreenRoboImage("$PICTURES/$name-menu.png")
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun questionFoldedLight() = question("longpiece-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun questionFoldedDark() = question("longpiece-folded-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun questionOpenLight() = question("longpiece-open-light")
    @Test @Config(qualifiers = "$OPEN-night") fun questionOpenDark() = question("longpiece-open-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun questionBigText() = question("longpiece-folded-bigtext", text = 1.5f)
}
