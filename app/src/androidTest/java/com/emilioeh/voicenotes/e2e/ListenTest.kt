package com.emilioeh.voicenotes.e2e

import android.Manifest
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shell
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.models.ModelCatalog
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Listening (Dec 13): share a link from a browser, get a clean reading page, and hear it read
 * aloud by Kokoro in focus mode. Then the focus mode and reading page in light, dark, folded,
 * unfolded and big text.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ListenTest {

    @get:Rule val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        reset()
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun tearDown() {
        runCatching { diagnose() }
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
        reset()
    }

    private fun reset() {
        shell("cmd uimode night no")
        shell("wm size reset")
        shell("wm density reset")
        shell("settings put system font_scale 1.0")
    }

    private fun seen(text: String) = runCatching {
        compose.onAllNodesWithText(text, useUnmergedTree = true, substring = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    /**
     * Waits on the app's own state. Uses the compose clock, so the screen keeps drawing and its
     * effects keep running while we wait (a plain sleep loop freezes the screen in a compose test).
     */
    private fun waitFor(timeoutMs: Long, what: String, cond: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMs) { cond() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Timed out after ${timeoutMs / 1000}s waiting for $what")
        }
    }

    /** Lets the screen catch up, then takes the picture. */
    private fun snap(name: String) {
        runCatching { compose.waitForIdle() }
        shot(name)
    }

    private fun waitText(text: String, timeoutMs: Long = 30_000) {
        log("step: wait for '$text'")
        compose.waitUntil(timeoutMs) { seen(text) }
    }

    /** What the reading threads are doing, and the end of the engine log, for when something hangs. */
    private fun diagnose() {
        Thread.getAllStackTraces().filterKeys { it.name.startsWith("listen") || it.name == "main" }.forEach { (t, st) ->
            log("thread ${t.name} ${t.state}: " + st.take(12).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        }
        val diag = java.io.File(app.filesDir, "diag")
        runCatching { log("breadcrumb: " + java.io.File(diag, "breadcrumb.txt").readText()) }
        runCatching { java.io.File(diag, "native.log").readLines().takeLast(40).forEach { log("native: $it") } }
        log("state: " + app.listener.state.value.copy(sentences = emptyList()))
    }

    private fun kokoro() = ModelCatalog.builtIn.first { it.id == "kokoro-82m" }

    private fun share(text: String, subject: String? = null): Intent =
        Intent(E2e.instr.targetContext, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun clearReads() {
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
    }

    /** Waits until what's heard moves past [from] (a sentence and word), or fails. */
    private fun waitHeardPast(from: Pair<Int, Int>, timeoutMs: Long, what: String) {
        waitFor(timeoutMs, what) {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            (s.sentence to s.word).let { it.first > from.first || (it.first == from.first && it.second > from.second) }
        }
    }

    /** Share a real web page, read it aloud with Kokoro, and use the buttons. */
    @Test fun t20_shareLink_listenInFocusMode() {
        clearReads()
        E2e.installModel(kokoro())
        app.models.rescan()
        // Read plainly first: the script step is checked on its own in t21.
        val llmIds = app.models.installed.value.filter { id -> ModelCatalog.builtIn.any { it.id == id && it.kind.name == "LLM" } }
        log("summary models on the phone: $llmIds")

        scenario = ActivityScenario.launch(share("Worth a listen https://en.wikipedia.org/wiki/Sleep", "Sleep - Wikipedia"))
        waitText("Listen", 90_000)
        val read = app.reads.reads.value.firstOrNull() ?: throw AssertionError("No page saved")
        log("page: '${read.title}' from ${read.site}, ${read.blocks.size} blocks, ${read.words} words")
        read.blocks.take(8).forEach { log("block${if (it.heading) " (heading)" else ""}: ${it.text.take(160)}") }
        val all = read.blocks.joinToString("\n") { it.text }
        assertTrue("Too little text: ${read.words} words", read.words > 300)
        assertTrue("Footnote marks left in: ${Regex("\\[\\d+]").find(all)?.value}", !Regex("\\[\\d+]").containsMatchIn(all))
        assertTrue("Wikipedia menu left in", !all.contains("Jump to content"))
        snap("20-a-reading-page")

        compose.onNodeWithTag("listen").performClick()
        compose.waitForIdle()
        // Kokoro on the 2-core emulator is several times slower than real time: give it room.
        waitFor(180_000, "the voice to load") { app.listener.state.value.voices.isNotEmpty() || app.listener.state.value.error != null }
        app.listener.state.value.error?.let { throw AssertionError("Listener error: $it") }
        val s0 = app.listener.state.value
        log("voices: ${s0.voices.size}, voice ${s0.voice}, ${s0.sentences.size} sentences; first: ${s0.sentences.take(3)}")
        assertTrue("Not playing after Listen", s0.playing)
        waitHeardPast(0 to 0, 240_000, "the first words to be heard")
        Thread.sleep(1_500)
        snap("20-b-focus-playing")
        val heard = app.listener.state.value
        log("heard: sentence ${heard.sentence} word ${heard.word} '${heard.words.getOrNull(heard.word)}', level ${heard.level}, ahead ${heard.ahead}")

        // Forward a sentence.
        val before = app.listener.state.value.sentence
        compose.onNodeWithTag("forward").performClick()
        waitFor(10_000, "forward to move on a sentence") { app.listener.state.value.sentence == before + 1 }
        waitHeardPast(before + 1 to 0, 240_000, "the next sentence to be heard after forward")
        log("after forward: sentence ${app.listener.state.value.sentence}")

        // Back to the start of it.
        compose.onNodeWithTag("back").performClick()
        Thread.sleep(800)
        log("after back: sentence ${app.listener.state.value.sentence} word ${app.listener.state.value.word}")
        assertTrue("Back went past the start", app.listener.state.value.sentence <= before + 1)

        // Pause, and nothing moves.
        compose.onNodeWithTag("play").performClick()
        waitFor(5_000, "pause") { !app.listener.state.value.playing }
        Thread.sleep(1_000)
        val paused = app.listener.state.value.let { it.sentence to it.word }
        Thread.sleep(3_000)
        val still = app.listener.state.value.let { it.sentence to it.word }
        assertTrue("Kept moving while paused: $paused -> $still", paused == still)
        snap("20-c-focus-paused")

        // The page shows on home with how far it got.
        E2e.device.pressBack(); Thread.sleep(800)
        E2e.device.pressBack(); Thread.sleep(800)
        waitText("To listen")
        snap("20-d-home-to-listen")
    }

    /** With the summary model on the phone, the script step marks tone and pauses ahead of the voice. */
    @Test fun t21_scriptStep() {
        clearReads()
        E2e.installModel(kokoro())
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "qwen35-2b" })
        app.models.rescan()
        val text = "The results surprised everyone. Sales grew by 40% in 2025, the best year so far! " +
            "But the team was worried. Costs rose too, and nobody knew why. " +
            "Then Maria found the answer. It was a billing mistake from March."
        scenario = ActivityScenario.launch(share(text, "Script test"))
        waitText("Listen", 30_000)
        compose.onNodeWithTag("listen").performClick()
        compose.waitForIdle()
        // The listener works on its own threads from here: poll its state without driving the
        // compose clock for ten minutes (that clashed with drawing while the summary model ran).
        E2e.waitFor(600_000, "the script step to mark sentences") {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            if (s.scriptNote != null) throw AssertionError("Script step off: ${s.scriptNote}")
            s.marked >= 4
        }
        val s = app.listener.state.value
        log("script step on: ${s.scriptOn}, marked ${s.marked} of ${s.sentences.size}")
        E2e.waitFor(300_000, "the first words with the script step") {
            app.listener.state.value.let { it.sentence > 0 || it.word > 0 }
        }
        snap("21-focus-script")
    }

    /** Reading page and focus mode in each look and size. */
    @Test fun t22_layouts() {
        clearReads()
        E2e.installModel(kokoro())
        val read = Read(
            id = "rlayout", url = "https://example.com/sleep", title = "Why we sleep less in cities, and what helps",
            site = "example.com", createdAt = System.currentTimeMillis(),
            blocks = listOf(
                Block("City nights are brighter and louder than they used to be, and both cut into sleep."),
                Block("Light and noise", heading = true),
                Block("Streetlights and screens push the body clock later by about 30 minutes, a 2024 study found."),
                Block("Keep the room below 19°C, dark, and quiet, and most people fall asleep about 12 minutes sooner."),
            ),
        )
        app.reads.save(read)
        data class V(val name: String, val dark: Boolean, val size: String?, val font: Float)
        val variants = listOf(
            V("light-folded", false, null, 1f),
            V("dark-folded", true, null, 1f),
            V("dark-folded-bigtext", true, "1080x1900", 1.3f),
            V("light-unfolded", false, "2176x1812", 1f),
            V("dark-unfolded", true, "1812x2176", 1f),
        )
        val problems = mutableListOf<String>()
        for (v in variants) {
            runCatching {
                if (v.dark) shell("cmd uimode night yes")
                v.size?.let { shell("wm size $it") }
                if (v.font != 1f) shell("settings put system font_scale ${v.font}")
                Thread.sleep(2_000)
                scenario = ActivityScenario.launch(E2e.openIntent(null))
                E2e.dismissSystemNotResponding()
                waitText("To listen")
                snap("22-${v.name}-a-home")
                // On a short screen with big text the row can sit under the Record pill: scroll it up first.
                val d = E2e.device
                d.swipe(d.displayWidth / 2, (d.displayHeight * 0.6).toInt(), d.displayWidth / 2, (d.displayHeight * 0.3).toInt(), 20)
                Thread.sleep(800); compose.waitForIdle()
                compose.onNodeWithText(read.title).performClick()
                waitText("Light and noise")
                snap("22-${v.name}-b-reading")
                compose.onNodeWithTag("listen").performClick()
                waitText("Mark moment")
                waitFor(240_000, "words in focus mode") {
                    val s = app.listener.state.value
                    s.error?.let { throw AssertionError("Listener error: $it") }
                    s.playing && !s.waiting && (s.word > 0 || s.sentence > 0)
                }
                Thread.sleep(1_200)
                snap("22-${v.name}-c-focus")
                app.listener.pause()
                // Every big button on screen.
                for (tag in listOf("back", "play", "forward")) {
                    val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                    val root = compose.onNodeWithTag("voice").fetchSemanticsNode().layoutInfo.coordinates.size
                    log("${v.name}: $tag at $b")
                    if (b.width < 40f || b.height < 40f) problems += "${v.name}: $tag is ${b.width}x${b.height}"
                    if (root.width > 0 && b.right > E2e.device.displayWidth + 1) problems += "${v.name}: $tag off screen"
                }
            }.onFailure {
                problems += "${v.name}: ${it.javaClass.simpleName}: ${it.message?.take(200)}"
                runCatching { snap("zz-failed-t22-${v.name}") }
            }
            runCatching { app.listener.close() }
            runCatching { scenario?.close() }
            reset()
            Thread.sleep(1_500)
        }
        log("listen layout problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }
}
