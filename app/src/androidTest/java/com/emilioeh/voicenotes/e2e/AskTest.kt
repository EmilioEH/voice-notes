package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.listen.Asker
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ask a question while listening (backlog item 2): in the player, tap Ask and type a question;
 * the answer is written (not spoken) on the phone from this piece, with its sources, which open
 * where they are and come back to the answer.
 * A second question is only answered by another piece in the same folder.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AskTest {

    @get:Rule val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        E2e.clearAll()
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
        runBlocking { app.knowledge.clear() }
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        // The player, not focus mode, so Ask opens for typing.
        app.getSharedPreferences("listen", android.content.Context.MODE_PRIVATE).edit().putBoolean("focus_mode", false).commit()
    }

    @After fun tearDown() {
        runCatching { log("ask state: " + app.asker.state.value) }
        runCatching { app.asker.close() }
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
        runCatching { app.reads.reads.value.forEach { app.reads.delete(it.id) } }
        // Back to the usual (focus mode), so the tests that run after this one see the app as before.
        runCatching { app.getSharedPreferences("listen", android.content.Context.MODE_PRIVATE).edit().remove("focus_mode").commit() }
        E2e.clearAll()
        runCatching { runBlocking { app.knowledge.clear() } }
    }

    private fun tagged(tag: String) = runCatching {
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    private fun waitTag(tag: String, timeoutMs: Long = 30_000) {
        log("step: wait for tag '$tag'")
        compose.waitUntil(timeoutMs) { tagged(tag) }
    }

    private fun click(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)

    private fun snap(name: String) {
        runCatching { compose.waitForIdle() }
        shot(name)
    }

    /** Types [question] into the Ask panel and waits for the whole answer. */
    private fun ask(question: String): Asker.State {
        compose.onNodeWithTag("ask").performClick()
        waitTag("ask-sheet")
        assertTrue("Still playing while asking", !app.listener.state.value.playing)
        // In the player (not focus mode) Ask opens for typing, without listening first.
        assertEquals("Ask should open for typing in the player", Asker.Phase.IDLE, app.asker.state.value.phase)
        waitTag("ask-input")
        shot("ask-typing")
        compose.onNodeWithTag("ask-input").performTextInput(question)
        click("ask-send")
        val t0 = System.currentTimeMillis()
        var firstSentence = -1L
        var spokeOutLoud = false
        // The answer is written on the app's own threads: poll its state.
        E2e.waitFor(600_000, "the answer to '$question'") {
            val s = app.asker.state.value
            if (firstSentence < 0 && s.lines.isNotEmpty()) firstSentence = System.currentTimeMillis() - t0
            if (s.speaking >= 0) spokeOutLoud = true
            s.phase == Asker.Phase.DONE
        }
        val s = app.asker.state.value
        log("asked '$question': first sentence after ${firstSentence} ms, done after ${System.currentTimeMillis() - t0} ms")
        s.lines.forEach { log("answer line: ${it.text} ${it.sources}") }
        log("note: ${s.note}; error: ${s.error}")
        s.sources.forEachIndexed { i, it -> log("  source ${i + 1}: ${it.label} (sentence ${it.sentence}, read ${it.readId}): ${it.snippet}") }
        assertTrue("Ask failed: ${s.error}", s.error == null)
        assertTrue("No answer", s.lines.isNotEmpty())
        // A typed question gets a written answer: nothing is spoken, and listening doesn't restart by itself.
        assertTrue("A typed question was answered out loud", !s.spoken && !spokeOutLoud)
        assertEquals(null, s.resumeAt)
        // Every answer shows where it came from.
        assertTrue("No sentence of the answer names a source", s.lines.any { it.sources.isNotEmpty() })
        assertTrue("No sources listed", s.sources.isNotEmpty())
        return s
    }

    /** Taps source [i] (from 0) in the list under the answer. */
    private fun openSource(i: Int) {
        compose.waitForIdle()
        compose.onAllNodesWithTag("ask-source", useUnmergedTree = true)[i].performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    /** The Ask pill, which leads back to the answer while a source is open (folded it has no words), brings back the same question and answer. */
    private fun backToAnswer(asked: Asker.State) {
        waitTag("ask")
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithContentDescription("Back to your answer", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
        compose.onNodeWithTag("ask").performClick()
        waitTag("ask-sheet")
        val now = app.asker.state.value
        assertEquals(asked.question, now.question)
        assertEquals(asked.answer, now.answer)
        assertEquals(asked.sources, now.sources)
    }

    @Test fun t01_askWhileListening_answersFromThePieceThenItsFolder() {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "phonon-31m" })
        val llm = ModelCatalog.builtIn.first { it.id == "qwen35-2b" }
        E2e.installModel(llm)
        E2e.installModel(app.models.byId(ModelCatalog.SEARCH_ID)!!)
        app.models.rescan()
        app.settings.update { copy(llmModelId = llm.id, threads = 2, contextSize = 4096) }

        val sleep = app.folders.create("Sleep")
        val nap = Read(
            id = "rasknap", url = "https://example.com/naps", title = "A short nap helps more than coffee",
            site = "example.com", createdAt = System.currentTimeMillis(),
            blocks = listOf(
                Block("A short nap of about twenty minutes lifts alertness for hours. Longer naps leave people groggy, because they wake up from deep sleep."),
                Block("How to nap", heading = true),
                Block("Lie down after lunch, set a timer, and keep the room dark. Even resting with closed eyes helps."),
                Block("Nurses on night shifts who napped made fewer mistakes than those who drank coffee instead."),
            ),
        )
        val caffeine = Read(
            id = "raskcaffeine", url = "https://example.com/caffeine", title = "What caffeine does at night",
            site = "example.com", createdAt = System.currentTimeMillis() - 60_000,
            blocks = listOf(
                Block("Half of the caffeine in a cup of coffee is still in the body about five hours later."),
                Block("So a coffee at four in the afternoon still keeps a quarter of its effect at midnight, and cuts deep sleep."),
            ),
            folderId = sleep.id,
        )
        app.reads.save(nap)
        app.reads.save(caffeine)

        scenario = ActivityScenario.launch(E2e.openIntent(null))
        compose.waitUntil(30_000) {
            runCatching { compose.onAllNodesWithText(nap.title, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
        compose.onNodeWithText(nap.title).performClick()
        waitTag("outline")
        compose.onNodeWithTag("listen").performClick()
        compose.waitForIdle()
        waitTag("ask")
        E2e.waitFor(240_000, "the first words") {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            s.playing && s.sentences.isNotEmpty() && (s.word > 1 || s.sentence > 0)
        }
        // Now that it plays, file it in the Sleep folder, beside the caffeine piece.
        app.reads.save(app.reads.get(nap.id)!!.copy(folderId = sleep.id))

        // 1. Answered by this piece, in writing, with its sources.
        val heardAt = app.listener.state.value.sentence
        val a = ask("How long should a nap be?")
        assertTrue("Answer doesn't give the nap length: ${a.answer}", Regex("twenty|20", RegexOption.IGNORE_CASE).containsMatchIn(a.answer))
        assertTrue("This piece isn't the first source", a.sources.first().fromThisPiece)
        snap("ask-01-answer")
        // Tapping a source in this piece goes there in the player (still paused) and hides the panel.
        val first = a.sources.first()
        openSource(0)
        E2e.waitFor(10_000, "the panel to step aside") { !app.asker.state.value.shown }
        assertTrue("Playing after opening a source", !app.listener.state.value.playing)
        if (first.sentence >= 0) assertEquals(first.sentence, app.listener.state.value.sentence)
        snap("ask-02-source-in-piece")
        backToAnswer(a)
        snap("ask-03-back-to-answer")
        // Keep listening goes back to where the question was asked and plays.
        click("ask-keep-listening")
        E2e.waitFor(20_000, "Keep listening to play") { app.listener.state.value.playing && !app.asker.state.value.open }
        assertTrue("Didn't go back to where the question was asked", app.listener.state.value.sentence >= heardAt)

        // 2. Only the other piece in the folder knows this one.
        val b = ask("How long does caffeine stay in the body?")
        assertTrue("Answer doesn't give the caffeine time: ${b.answer}", Regex("five|5", RegexOption.IGNORE_CASE).containsMatchIn(b.answer))
        val other = b.sources.indexOfFirst { it.readId == caffeine.id }
        assertTrue("The caffeine piece isn't a source", other >= 0)
        snap("ask-04-answer-from-folder")
        // Tapping it opens that piece; coming back brings the answer back.
        openSource(other)
        E2e.waitFor(10_000, "the caffeine piece to open") { app.asker.state.value.away }
        compose.waitUntil(15_000) {
            runCatching { compose.onAllNodesWithText(caffeine.title, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
        Thread.sleep(1_000); compose.waitForIdle()
        snap("ask-05-source-elsewhere")
        E2e.device.pressBack()
        val back = runCatching { compose.waitUntil(15_000) { tagged("ask") } }.isSuccess
        log("after Back: player showing=$back, ask state shown=${app.asker.state.value.shown} away=${app.asker.state.value.away}")
        if (!back) {
            // The key didn't reach the app (the emulator can be slow): use the screen's own back arrow.
            snap("ask-05b-back-didnt-land")
            compose.onAllNodesWithContentDescription("Back").onFirst().performClick()
            waitTag("ask")
        }
        E2e.waitFor(15_000, "the answer to come back") { app.asker.state.value.shown && !app.asker.state.value.away }
        assertEquals(b.question, app.asker.state.value.question)
        assertTrue("Playing after coming back from a source", !app.listener.state.value.playing)
        snap("ask-06-back-from-source")
        click("ask-keep-listening")
        E2e.waitFor(20_000, "Keep listening to play") { app.listener.state.value.playing }
        snap("ask-07-kept-listening")
    }

    /** From the text: a picked line explained, looked for again in the piece, and held against the person's own recordings. */
    @Test fun t03_askAboutALineInTheText() {
        val llm = ModelCatalog.builtIn.first { it.id == "qwen35-2b" }
        E2e.installModel(llm)
        E2e.installModel(app.models.byId(ModelCatalog.SEARCH_ID)!!)
        app.models.rescan()
        app.settings.update { copy(llmModelId = llm.id, threads = 2, contextSize = 4096) }
        val rec = app.store.create("Walk by the river", "recorded", "wav", createdAt = System.currentTimeMillis())
        app.store.saveTranscript(
            rec.id,
            listOf(com.emilioeh.voicenotes.data.Segment(0, 9_000, "Waiting for the bus felt shorter today, because I stopped looking at the clock on my phone.", 0)),
            model = "seeded", language = "en",
        )
        val read = Read(
            id = "raskline", url = "", title = "The Two Clocks", site = "", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = listOf(
                Block("The harbor", heading = true),
                Block("Waiting feels shorter when the clock is kind. Every harbor keeps two clocks, and Miss Plum wound the second one each morning."),
                Block("The boats were late in the winter. Ice held the mouth of the river until March."),
                Block("Slow time", heading = true),
                Block("The second clock ran slow on purpose. Miss Plum had noticed that people wait better when the clock seems to wait with them."),
            ),
        )
        app.reads.save(read)
        runBlocking { app.knowledge.indexPending() }
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
        waitTag("reading-left")
        compose.waitForIdle()
        compose.onNodeWithText(read.blocks[1].text).performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.3f, 20f)); up() }
        waitTag("pick-ask")
        Thread.sleep(500)
        click("pick-ask")
        fun askLine(q: String): Asker.State {
            waitTag("ask-line-$q")
            compose.waitForIdle(); Thread.sleep(600)
            if (q == "explain") snap("ask-line-0-open")
            click("ask-line-$q")
            E2e.waitFor(600_000, "the answer to $q") { app.asker.state.value.phase == Asker.Phase.DONE }
            val s = app.asker.state.value
            log("$q: ${s.answer} | error ${s.error} | note ${s.note}")
            s.sources.forEach { log("  source: ${it.label} (sentence ${it.sentence}, recording ${it.recordingId}): ${it.snippet}") }
            compose.waitForIdle(); Thread.sleep(600)
            snap("ask-line-$q")
            assertTrue("$q failed: ${s.error}", s.error == null && s.lines.isNotEmpty())
            return s
        }
        assertEquals("Waiting feels shorter when the clock is kind.", app.asker.state.value.line)
        askLine("explain")
        click("ask-again")
        val again = askLine("again")
        assertTrue("It names no other place in the piece", (again.sources + again.read).any { it.fromThisPiece && it.sentence > 1 })
        // Going to a source moves the text there, and the answer waits at the top.
        openSource(0)
        E2e.waitFor(10_000, "the panel to step aside") { !app.asker.state.value.shown }
        waitTag("ask")
        Thread.sleep(700)
        snap("ask-line-source")
        click("ask")
        waitTag("ask-sheet")
        click("ask-again")
        val said = askLine("said")
        assertTrue("It didn't find the recording", (said.sources + said.read).any { it.recordingId == rec.id })
        click("ask-back-to-reading")
        E2e.waitFor(10_000, "the text again") { !app.asker.state.value.open }
        assertTrue(tagged("reading"))
    }
}
