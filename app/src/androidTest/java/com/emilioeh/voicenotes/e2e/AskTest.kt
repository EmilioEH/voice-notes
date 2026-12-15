package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ask a question while listening (backlog item 2): in the player, tap Ask, type a question,
 * get an answer written on the phone from this piece and spoken back, and listening carries on.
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
    }

    @After fun tearDown() {
        runCatching { log("ask state: " + app.asker.state.value) }
        runCatching { app.asker.close() }
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
        runCatching { app.reads.reads.value.forEach { app.reads.delete(it.id) } }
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
        // On the emulator there's nobody to speak: type instead. The panel is a sheet that slides
        // in while the mic animates, so press its buttons by their click action, not by a touch.
        if (app.asker.state.value.phase == Asker.Phase.LISTENING) {
            shot("ask-listening")
            if (tagged("ask-type")) click("ask-type")
        }
        waitTag("ask-input")
        compose.onNodeWithTag("ask-input").performTextInput(question)
        click("ask-send")
        val t0 = System.currentTimeMillis()
        var firstSentence = -1L
        // The answer is written and spoken on the app's own threads: poll its state.
        E2e.waitFor(600_000, "the answer to '$question'") {
            val s = app.asker.state.value
            if (firstSentence < 0 && s.sentences.isNotEmpty()) firstSentence = System.currentTimeMillis() - t0
            s.phase == Asker.Phase.DONE
        }
        val s = app.asker.state.value
        log("asked '$question': first sentence after ${firstSentence} ms, done after ${System.currentTimeMillis() - t0} ms")
        log("answer: ${s.answer}")
        log("note: ${s.note}; error: ${s.error}")
        s.sources.forEach { log("  source: ${it.where} / ${it.title} (${"%.2f".format(it.score)}): ${it.text.take(80)}") }
        assertTrue("Ask failed: ${s.error}", s.error == null)
        assertTrue("No answer", s.sentences.isNotEmpty())
        return s
    }

    @Test fun t01_askWhileListening_answersFromThePieceThenItsFolder() {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "kokoro-82m" })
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
        compose.waitForIdle()
        waitTag("ask")
        E2e.waitFor(240_000, "the first words") {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            s.playing && s.sentences.isNotEmpty() && (s.word > 1 || s.sentence > 0)
        }
        // Now that it plays, file it in the Sleep folder, beside the caffeine piece.
        app.reads.save(app.reads.get(nap.id)!!.copy(folderId = sleep.id))

        // 1. Answered by this piece.
        val a = ask("How long should a nap be?")
        assertTrue("Answer doesn't give the nap length: ${a.answer}", Regex("twenty|20", RegexOption.IGNORE_CASE).containsMatchIn(a.answer))
        assertTrue("This piece isn't the first source", a.sources.firstOrNull()?.fromThisPiece == true)
        snap("ask-01-answer")
        // Listening picks up by itself after the countdown.
        E2e.waitFor(30_000, "listening to pick up again") { app.listener.state.value.playing && !app.asker.state.value.open }
        snap("ask-02-listening-again")

        // 2. Only the other piece in the folder knows this one.
        app.listener.pause()
        compose.waitForIdle()
        val b = ask("How long does caffeine stay in the body?")
        assertTrue("Answer doesn't give the caffeine time: ${b.answer}", Regex("five|5", RegexOption.IGNORE_CASE).containsMatchIn(b.answer))
        assertTrue("The caffeine piece isn't a source", b.sources.any { it.readId == caffeine.id })
        snap("ask-03-answer-from-folder")
        // It wasn't playing when asked, so it waits; Keep listening plays it.
        assertTrue("Picked up by itself though it was paused", !app.listener.state.value.playing)
        click("ask-keep-listening")
        E2e.waitFor(20_000, "Keep listening to play") { app.listener.state.value.playing }
        snap("ask-04-kept-listening")
    }
}
