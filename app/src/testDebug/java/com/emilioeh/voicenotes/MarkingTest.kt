package com.emilioeh.voicenotes

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Chapter
import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.ReadStore
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Highlighting, noting and asking from the page, and what the player shows of it. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MarkingTest : HomeStage() {
    @After fun asBefore() { app.settings.update { copy(theme = Theme.PHONE) } }

    private val blocks = listOf(Block("The harbor", heading = true)) + listOf(
        "Every harbor keeps two clocks, one for the ships and one for the people who wait. Miss Plum wound the second one each morning, and she never once looked at the first.",
        "“It runs slow,” she said, “because that is what it's for.” The 3 boats came in on the evening tide with their lamps already lit.",
        "Nobody on the pier spoke until the last rope was tied. Then everyone spoke at once, the way people do when they have been brave for too long.",
        "A clock that is kept for waiting has a softer tick. You can hear it from the rail, if the gulls let you.",
        "She kept a list of every boat that came in late, and what the reason was, and whether she believed it.",
        "Most of them she believed. The sea is a good reason for nearly anything.",
        "On the last page she wrote only one line. It said that the lamps were lit in time.",
        "The winter after that the second clock stopped, and nobody would say who had let it.",
    ).map { Block(it) } + List(14) { Block("Part ${it + 1} of the log is about ropes. It says how each one was tied, and by whom, and how long it held.") }

    private fun ready(c: VoiceNotesApp, theme: Theme = Theme.PHONE, title: String = "The Two Clocks", moments: List<Moment> = emptyList()) {
        seed(c, link = false)
        c.settings.update { copy(theme = theme) }
        val m = c.models.byId("phonon-31m")!!
        m.allFiles.forEach { File(c.models.dir(m), it).apply { parentFile?.mkdirs(); writeText("test") } }
        c.models.rescan()
        c.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", false).commit()
        c.reads.save(Read("book", "", title, "Ann Made-up", at(0, 9, 0), blocks, view = Read.TEXT, contents = listOf(Chapter("The harbor", 0)), moments = moments))
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")
    private fun settle(ms: Long = 1_500) { compose.mainClock.advanceTimeBy(ms); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); compose.mainClock.advanceTimeBy(300) }
    private fun moments() = vm.core.reads.get("book")!!.moments
    private fun layoutOf(text: String): Pair<Offset, TextLayoutResult> {
        val node = compose.onAllNodes(hasText(text), useUnmergedTree = true).onFirst().fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return node.positionInRoot to out[0]
    }

    /** The top of the paragraph being read in the player, and how far down its first line ends. */
    private fun layoutOfPlayer(): Pair<Float, Float> {
        val node = compose.onNode(hasTestTag("para-current"), useUnmergedTree = true).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return node.positionInRoot.y to out[0].getLineBottom(0)
    }

    /** The middle of the first letter of [word] in paragraph [b], on the screen. */
    private fun spot(b: Int, word: String): Offset {
        val (at, l) = layoutOf(blocks[b].text)
        val i = blocks[b].text.indexOf(word).also { assertTrue(word, it >= 0) } + 1
        return at + l.getBoundingBox(i).center
    }
    private fun tapWord(b: Int, word: String) { val p = spot(b, word); compose.onRoot().performTouchInput { down(p); up() }; settle() }
    private fun drag(tag: String, to: Offset) {
        val n = compose.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode()
        val from = n.positionInRoot + Offset(n.size.width / 2f, n.size.height / 2f)
        compose.onRoot().performTouchInput { down(from); for (k in 1..12) moveTo(from + (to - from) * (k / 12f)); up() }
        settle()
    }
    private fun openText() { compose.runOnIdle { vm.openRead("book") }; until("the text") { has("reading") && has("reading-left") }; settle() }

    private fun marking(name: String, theme: Theme = Theme.PHONE, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, theme) }) {
            openText()
            assertTrue(has("listen") && !has("pick-bar"))

            // A tap picks a line, and the bar comes. Again, and it's let go.
            tapWord(1, "Miss Plum")
            assertTrue(has("pick-bar") && has("pick-start") && has("pick-end"))
            shot("$name-picked")
            tapWord(1, "second")
            assertFalse(has("pick-bar"))

            // Highlight it, with more words taken in first.
            tapWord(1, "Miss Plum")
            drag("pick-start", spot(1, "people"))
            drag("pick-end", spot(2, "she said"))
            shot("$name-stretched")
            tag("pick-highlight").performClick(); settle()
            assertEquals("people who wait. Miss Plum wound the second one each morning, and she never once looked at the first.\n“It runs slow,” she", moments().single().text)
            assertFalse(has("pick-bar"))
            whole("$name-kept")

            // A tap on it picks all of it. Its note is typed, and it's marked with a pencil.
            tapWord(2, "It runs")
            assertTrue(has("pick-remove"))
            shot("$name-kept-picked")
            tag("pick-note").performClick(); until("the note") { has("note-text") }
            tag("note-text").performTextInput("Waiting has its own pace. Same as in the interviews.")
            settle()
            whole("$name-note")
            tag("note-save").performClick(); settle()
            assertEquals("Waiting has its own pace. Same as in the interviews.", moments().single().note)
            assertFalse(has("pick-bar") || has("note-text"))

            // Made shorter from its end.
            tapWord(1, "Miss Plum")
            drag("pick-end", spot(1, "morning"))
            assertEquals("people who wait. Miss Plum wound the second one each morning,", moments().single().text)
            assertNotNull(moments().single().note)
            tapWord(3, "Nobody"); tag("pick-highlight").performClick(); settle(6_000)
            shot("$name-two")

            // They're in the outline, in order. One goes from there, and comes back.
            tag("outline").performClick(); until("the outline") { has("outline-marks") }
            tag("outline-marks").performClick(); until("the list") { has("marks-list") }
            settle()
            whole("$name-list")
            assertEquals(2, compose.onAllNodesWithTag("moment", useUnmergedTree = true).fetchSemanticsNodes().size)
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("More options") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("marks-list")), useUnmergedTree = true).onFirst().performClick()
            settle()
            tag("mark-remove").performClick(); settle()
            assertEquals(1, moments().size)
            tag("mark-undo").performClick(); settle()
            assertEquals(2, moments().size)
            assertNotNull(moments().first { it.span!!.from == 1 }.note)
            compose.onAllNodesWithTag("moment").onFirst().performClick(); settle()
            assertFalse(has("marks-list"))

            // Asking about a line.
            tapWord(4, "You can hear")
            tag("pick-ask").performClick(); until("ask") { has("ask-line-explain") }
            settle()
            whole("$name-ask")
            tag("ask-line-said").performClick(); until("an answer") { has("ask-note") }
            whole("$name-ask-none")
            tag("ask-back-to-reading").performClick(); settle()
            assertFalse(has("ask-line"))
            assertTrue("the line is still picked", has("pick-bar"))

            // Removed from the page.
            tapWord(3, "Nobody")
            tag("pick-remove").performClick(); settle(300)
            assertEquals(1, moments().size)
            compose.onNodeWithText("Undo").performClick(); settle()
            assertEquals(2, moments().size)

            // The file on the phone holds it all.
            assertEquals(vm.core.reads.get("book")!!.moments, ReadStore(app).get("book")!!.moments)
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun markLight() = marking("mark-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun markDark() = marking("mark-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun markOled() = marking("mark-oled", Theme.OLED)
    @Test @Config(qualifiers = "$OPEN-notnight") fun markOpen() = marking("mark-open")
    @Test @Config(qualifiers = "$OPEN-night") fun markOpenDark() = marking("mark-open-dark")

    /** With large letters everything is still there, whole. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun markBigText() {
        RuntimeEnvironment.setFontScale(1.5f)
        run({ ready(it) }) {
            openText()
            tapWord(1, "Miss Plum")
            shot("mark-big-picked")
            for (t in listOf("pick-listen", "pick-highlight", "pick-note", "pick-ask")) {
                val n = tag(t).fetchSemanticsNode()
                assertTrue("$t is cut", n.boundsInRoot.width >= n.size.width - 1 && n.boundsInRoot.height >= n.size.height - 1)
            }
            tag("pick-note").performClick(); until("the note") { has("note-text") }; settle()
            whole("mark-big-note")
        }
    }

    /** Nothing covers the page while it's read, and what's offered at the top fits beside the title. */
    private fun plain(name: String, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, title = "The Two Clocks and the People Who Wait for Them") }) {
            openText()
            whole(name)
            val page = tag("reading").fetchSemanticsNode().boundsInRoot
            for (t in listOf("listen", "type", "outline")) {
                val n = tag(t).fetchSemanticsNode()
                assertTrue("$t is over the page", n.boundsInRoot.bottom <= page.top)
                assertTrue("$t is cut", n.boundsInRoot.width >= n.size.width - 1)
            }
            assertTrue(tag("reading-title").fetchSemanticsNode().boundsInRoot.right <= tag("listen").fetchSemanticsNode().boundsInRoot.left)
            assertTrue("the page ends at ${page.bottom}", page.bottom >= compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - 1)
        }
    }
    @Test @Config(qualifiers = "$FOLDED-notnight") fun plainFolded() = plain("mark-plain")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun plainBigText() = plain("mark-plain-big", 1.3f)
    @Test @Config(qualifiers = "$OPEN-notnight") fun plainOpen() = plain("mark-plain-open")

    /** Taps on headphones: two highlight the line, three go back, one plays or pauses. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun headphoneTaps() = run({ ready(it) }) {
        compose.runOnIdle { vm.openRead("book"); vm.replaceTop(Screen.Focus("book")) }
        val l = vm.core.listener
        until("the player") { has("mark") && l.state.value.sentences.isNotEmpty() && !l.state.value.preparing }
        val taps = vm.core.headphones
        fun press(code: Int, times: Int = 1) {
            compose.runOnIdle { repeat(times) { for (a in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) assertTrue(taps.key(android.view.KeyEvent(a, code))) } }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(com.emilioeh.voicenotes.listen.Headphones.BETWEEN_MS + 50))
            settle(800)
        }
        l.seek(5)
        settle()
        // Earbuds that count for themselves.
        press(android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals(l.state.value.sentences[5].trim(), moments().single().text.trim())
        shot("mark-headphones")
        // The same line again changes nothing; Undo takes it back.
        press(android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals(1, moments().size)
        compose.onNodeWithText("Undo").performClick(); settle()
        assertEquals(0, moments().size)
        // A wired button, pressed twice, then three times.
        press(android.view.KeyEvent.KEYCODE_HEADSETHOOK, 2)
        assertEquals(1, moments().size)
        assertEquals(5, l.state.value.sentence)
        press(android.view.KeyEvent.KEYCODE_HEADSETHOOK, 3)
        assertEquals(1, moments().size)
        assertTrue("three taps went to ${l.state.value.sentence}", l.state.value.sentence < 5)
        assertFalse(l.state.value.playing)
        // The volume keys aren't for this app at all.
        assertFalse(taps.key(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP)))
        press(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        assertFalse(l.state.value.playing)
    }

    private fun hold(p: Offset) { compose.onRoot().performTouchInput { down(p); advanceEventTime(900); move(); up() }; until("the word's card") { has("word-card") }; settle(600) }
    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Holding a word shows what it means, from the dictionary in the app, in the text and in the player. */
    private fun meanings(name: String, theme: Theme = Theme.PHONE, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, theme) }) {
            openText()
            hold(spot(1, "harbor"))
            assertTrue(shows("noun"))
            assertFalse("a held word isn't a picked line", has("pick-bar"))
            whole("$name-word")
            for (t in listOf("word-said", "word-copy")) tag(t).fetchSemanticsNode().let { n -> assertTrue("$t is cut", n.boundsInRoot.width >= n.size.width - 1) }
            // Another form of a word leads to the word itself, and there's more to see.
            tag("word-copy").performClick(); until("no card") { !has("word-card") }; settle(6_000)
            hold(spot(1, "wound"))
            assertTrue(shows("from “wind”"))
            tag("word-more").performClick(); settle()
            whole("$name-word-more")
            val card = tag("word-card").fetchSemanticsNode()
            val y = spot(1, "wound").y
            val top = card.positionInWindow.y
            assertTrue("the card is from $top to ${top + card.size.height}, over the word at $y", y < top || y > top + card.size.height)
            // How it's said is a tap away.
            tag("word-said").performClick(); until("the sheet") { has("word-sheet") }; settle()
            whole("$name-word-said")
        }
    }
    @Test @Config(qualifiers = "$FOLDED-notnight") fun meaningsLight() = meanings("mark-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun meaningsOled() = meanings("mark-oled", Theme.OLED)
    @Test @Config(qualifiers = "$FOLDED-notnight") fun meaningsBigText() = meanings("mark-big", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-night") fun meaningsOpen() = meanings("mark-open-dark")

    @Test @Config(qualifiers = "$FOLDED-notnight") fun meaningsInThePlayer() = run({ ready(it) }) {
        compose.runOnIdle { vm.openRead("book"); vm.replaceTop(Screen.Focus("book")) }
        val l = vm.core.listener
        until("the player") { has("mark") && l.state.value.sentences.isNotEmpty() && !l.state.value.preparing }
        l.seek(4); settle()
        val node = compose.onNode(hasTestTag("para-current"), useUnmergedTree = true).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        val i = out[0].layoutInput.text.text.indexOf("evening")
        assertTrue(i >= 0)
        hold(node.positionInRoot + out[0].getBoundingBox(i + 1).center)
        assertTrue(shows("noun"))
        whole("mark-player-word")
        tag("word-highlight").performClick(); settle()
        assertEquals(1, moments().size)
        assertTrue(moments().single().text, "evening" in moments().single().text)
        assertFalse(has("word-card"))
    }

    /** A line low on the screen comes up from under the bar that its tap brings. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun aLowLineStaysInView() = run({ ready(it) }) {
        openText()
        tapWord(6, "good reason")
        val end = compose.onNode(hasTestTag("pick-end"), useUnmergedTree = true).fetchSemanticsNode()
        val bar = tag("pick-bar").fetchSemanticsNode().boundsInRoot
        shot("mark-low")
        assertTrue("the line ends at ${end.positionInRoot.y + end.size.height}, the bar starts at ${bar.top}", end.positionInRoot.y + end.size.height <= bar.top + 2)
        // Nothing lost of a line that's in view already.
        tapWord(4, "You can hear")
        val y = spot(4, "You can hear").y
        settle(); assertEquals(y, spot(4, "You can hear").y, 0.5f)
    }

    /** Held at the bottom, the end of the picked words takes the text along with it. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun longerThanTheScreen() = run({ ready(it) }) {
        openText()
        tapWord(2, "It runs")
        val n = compose.onNode(hasTestTag("pick-end"), useUnmergedTree = true).fetchSemanticsNode()
        val from = n.positionInRoot + Offset(n.size.width / 2f, n.size.height / 2f)
        compose.onRoot().performTouchInput { down(from); for (k in 1..10) moveTo(Offset(width / 2f, from.y + (height * 0.97f - from.y) * k / 10f)) }
        settle(1_000); shot("mark-long-1")
        settle(3_000); shot("mark-long-2")
        compose.onRoot().performTouchInput { up() }
        settle()
        assertTrue("still picked", has("pick-bar"))
        tag("pick-highlight").performClick(); settle()
        shot("mark-long")
        val s = moments().single().span!!
        assertEquals(2 to 0, s.from to s.start)
        assertTrue("reached only paragraph ${s.to}", s.to > 10)
    }

    /** Marks from before this build are read as they were kept, and new ones come back the same. */
    @Test fun keptAsBefore() {
        val old = Moment.fromJson(org.json.JSONObject("""{"id":"m1","s":4,"t":"Most of them she believed.","at":5,"note":"rec1"}"""))
        assertEquals(Moment("m1", 4, "Most of them she believed.", 5, "rec1"), old)
        val new = old.copy(span = com.emilioeh.voicenotes.listen.Span(1, 2, 3, 4), note = "Two\nlines").withRecordings(listOf("rec1", "rec2"))
        assertEquals(new, Moment.fromJson(org.json.JSONObject(new.toJson().toString())))
    }

    private fun player(name: String, theme: Theme = Theme.PHONE, title: String = "The Two Clocks", lines: Int = 1) = run({ c ->
        val old = Moment("old", 4, blocks[2].text, 5)
        val s = Marks.trimmed(blocks[1].text, 1, 0, blocks[1].text.indexOf(" Miss Plum"))
        ready(c, theme, title, listOf(old, Moment("new", 1, Marks.text(blocks, s), 6, null, s, "A note")))
    }) {
        val l = vm.core.listener
        openText()
        shot("$name-text")
        compose.runOnIdle { vm.replaceTop(Screen.Focus("book")) }
        until("the player") { has("para-current") && l.state.value.sentences.isNotEmpty() }
        settle(4_000); l.clearError()

        shot("$name-first")
        // The Read button is above the text and covers none of it.
        val read = compose.onNode(hasTestTag("read-text"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val text = compose.onNode(hasTestTag("reading-text"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Read is at $read, the text at $text", read.bottom <= text.top)
        // The title is whole, on two lines when it's long.
        val t = mutableListOf<TextLayoutResult>()
        compose.onNode(hasTestTag("bar-title"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(t)
        assertFalse("the title is cut", t[0].isLineEllipsized(t[0].lineCount - 1))
        assertEquals(lines, t[0].lineCount)

        // Highlight keeps the line that's lit, once.
        compose.runOnIdle { l.seek(5) }; settle()
        shot("$name-usual")
        val lit = l.state.value.sentences[5]
        tag("mark").performClick(); settle(300)
        val m = moments().first { it.id != "old" && it.id != "new" }
        assertEquals("Nobody on the pier spoke until the last rope was tied.", m.text)
        assertEquals(m.text, lit)
        shot("$name-highlighted")
        // The message about it covers no button, nor the line.
        val said = compose.onNodeWithText("Undo", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        for (x in listOf("progress", "mark", "play")) {
            val b = compose.onNode(hasTestTag(x), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("the message is at $said, $x at $b", said.bottom <= b.top || said.left >= b.right)
        }
        val (at, line) = layoutOfPlayer()
        assertTrue("the message is at $said, the line ends at ${at + line}", said.top >= at + line)
        settle(8_000)
        tag("mark").performClick(); settle(8_000)
        assertEquals(3, moments().size)
        // On a line that's highlighted already.
        compose.runOnIdle { l.seek(1) }; settle()
        shot("$name-on-yellow")
        tag("record-note").performClick(); until("the note") { has("note-text") }; settle()
        compose.onNodeWithText("Your note").fetchSemanticsNode()
        whole("$name-note")
        l.close()
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun playerLight() = player("mark-player-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun playerOled() = player("mark-player-oled", Theme.OLED)
    @Test @Config(qualifiers = "$OPEN-notnight") fun playerOpen() = player("mark-player-open")
    @Test @Config(qualifiers = "$FOLDED-night") fun playerLongTitle() = player("mark-player-long", title = "The Clock Keeper of the Lower Harbor and the Winter", lines = 2)
    @Test @Config(qualifiers = "$OPEN-night") fun playerOpenLongTitle() = player("mark-player-open-long", title = "The Clock Keeper of the Lower Harbor and the Winter It Stopped, as Told by the People Who Waited on the Pier Until the Last Lamp Was Lit", lines = 2)
}
