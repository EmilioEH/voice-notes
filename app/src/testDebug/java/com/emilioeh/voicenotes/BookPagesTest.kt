package com.emilioeh.voicenotes

import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Chapter
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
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

/** A book opens to its text, reading and listening share one place, and the outline is the book's own. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BookPagesTest : HomeStage() {
    @After fun asBefore() = app.settings.update { copy(theme = Theme.PHONE) }

    private val said = "“Not today,” said Miss Plum. The tide came in twice in 1984, and nobody on the pier looked at the clock. By evening the 3 boats were level with the wall — all of them."

    private fun ready(c: VoiceNotesApp, theme: Theme) {
        seed(c, link = false)
        c.settings.update { copy(theme = theme) }
        val m = c.models.byId("phonon-31m")!!
        m.allFiles.forEach { File(c.models.dir(m), it).apply { parentFile?.mkdirs(); writeText("test") } }
        c.models.rescan()
        c.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", false).commit()
        fun chapter(name: String) = listOf(Block(name)) + List(9) { Block(said) }
        val blocks = listOf(Block("MARIGOLD"), Block("BOOKS FOR CHILDREN"), Block("The Paper Boat")) + chapter("The Reader of Maps") + chapter("Miss Plum") + chapter("The Hat and the Glue") + Block("Ann Made-up lives by the sea.")
        c.reads.save(
            Read(
                "book", "", "Marigold", "Ann Made-up", at(0, 9, 0), blocks, view = Read.TEXT, position = 3,
                contents = listOf(
                    Chapter("Marigold", 0, extra = true), Chapter("Books for Children", 1, extra = true),
                    Chapter("Part One", 3), Chapter("The Reader of Maps", 3, 1), Chapter("Miss Plum", 13, 1), Chapter("Part Two", 23), Chapter("The Hat and the Glue", 23, 1),
                    Chapter("About the Author", 33, extra = true),
                ),
            ),
        )
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")
    private fun place() = vm.core.reads.get("book")!!.position

    private fun book(name: String, theme: Theme = Theme.PHONE, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, theme) }) {
            val l = vm.core.listener
            vm.openRead("book")
            until("the text") { has("reading") && has("sentence-here") }
            assertEquals("it stays where it was left", 3, place())
            assertFalse(l.state.value.playing)
            shot("$name-text")
            // Scrolled: that's the place now, a little further on.
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.3f) }
            compose.mainClock.advanceTimeBy(3_000)
            until("a new place") { place() > 3 }
            val read = place()
            shot("$name-scrolled")
            // The outline: the book's own list, with the pages around it closed.
            tag("outline").performClick()
            until("the outline") { has("contents-here") && has("contents-front") && has("contents-back") }
            whole("$name-outline")
            tag("contents-front").performClick()
            until("the front pages") { runCatching { compose.onNodeWithTagText("contents-item", "Books for Children") }.isSuccess }
            whole("$name-outline-front")
            compose.onNodeWithTagText("contents-item", "The Hat and the Glue").performClick()
            until("the last chapter") { place() > read + 10 }
            shot("$name-jumped")
            // Listen goes on from there, in the player, and comes back to the text at the same place.
            val here = place()
            tag("listen").performClick()
            until("the player") { has("read-text") && l.state.value.let { it.readId == "book" && it.sentences.isNotEmpty() } }
            assertEquals(here, l.state.value.sentence)
            assertEquals(Read.PLAYER, vm.core.reads.get("book")!!.view)
            until("the voice to give up") { l.state.value.error != null }
            l.clearError()
            compose.mainClock.advanceTimeBy(1_000)
            shot("$name-player")
            l.seek(here - 5)
            tag("read-text").performClick()
            until("the text again") { has("reading") && !has("read-text") }
            assertEquals("trail " + com.emilioeh.voicenotes.ui.Trail.log.joinToString(" // "), here - 5, place())
            assertFalse(l.state.value.playing)
            // Left in the text, it opens in the text; left in the player, in the player.
            compose.runOnIdle { vm.back() }
            until("home") { has("overflow") }
            compose.runOnIdle { vm.openRead("book") }
            until("the text") { has("reading") }
            compose.runOnIdle { vm.replaceTop(Screen.Focus("book")) }
            until("the player") { has("read-text") }
            compose.runOnIdle { vm.back() }
            until("home") { has("overflow") }
            compose.runOnIdle { vm.openRead("book") }
            until("the player") { has("read-text") }
            assertFalse("opening it makes no sound", l.state.value.playing)
            l.close()
        }
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onNodeWithTagText(tag: String, text: String) =
        onNode(androidx.compose.ui.test.hasTestTag(tag) and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(text)) or (androidx.compose.ui.test.hasTestTag(tag) and androidx.compose.ui.test.hasText(text)))
            .also { it.fetchSemanticsNode() }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = book("book-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = book("book-folded-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedOled() = book("book-folded-oled", Theme.OLED)
    @Test @Config(qualifiers = "$FOLDED-notnight") fun bigText() = book("book-folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-notnight") fun openLight() = book("book-open-light")

    /** A sentence picked by hand: lit, and Listen starts from it. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun pickedSentence() = run({ ready(it, Theme.PHONE) }) {
        vm.openRead("book")
        until("the text") { has("reading") && has("sentence-here") }
        compose.mainClock.advanceTimeBy(4_000)
        compose.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.4f, height * 0.6f)); up() }
        compose.mainClock.advanceTimeBy(1_000)
        until("the sentence lit") { has("sentence-here") }
        assertTrue("moved on", place() > 3)
        shot("book-picked")
    }

    /** What a new book, a piece from before this version, and a shared page open to. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun opensTheWayItWasLeft() = run({ ready(it, Theme.PHONE) }) {
        val r = vm.core.reads.get("book")!!
        fun opens(x: Read): String { vm.core.reads.save(x); compose.runOnIdle { vm.openRead("book") }; val on = vm.stack.value.last(); compose.runOnIdle { vm.back() }; return if (on is Screen.Reading) "text" else "player" }
        assertEquals("text", opens(r.copy(view = null, sentences = 0, position = 0)))
        assertEquals("heard before this version", "player", opens(r.copy(view = null, sentences = 90, position = 12)))
        assertEquals("text", opens(r.copy(view = Read.TEXT, sentences = 90)))
        assertEquals("player", opens(r.copy(view = Read.PLAYER, sentences = 90)))
    }

    /** The outline and how it was left are saved, and pieces from before this version still open. */
    @Test fun kept() {
        val r = Read("r", "", "Low Water", "Ann", 5, listOf(Block(said)), contents = listOf(Chapter("One", 0), Chapter("Two", 0, 1), Chapter("Notes", 0, 0, true)), view = Read.PLAYER, openedAt = 7)
        assertEquals(r, Read.fromJson(org.json.JSONObject(r.toJson().toString())))
        val before = org.json.JSONObject(r.toJson().toString()).apply { remove("contents"); remove("view"); remove("openedAt") }
        assertEquals(r.copy(contents = null, view = null, openedAt = 0), Read.fromJson(before))
    }
}
