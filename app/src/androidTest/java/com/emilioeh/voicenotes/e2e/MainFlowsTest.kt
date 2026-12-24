package com.emilioeh.voicenotes.e2e

import android.Manifest
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.audio.Importer
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.NotesFormat
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.e2e.E2e.AGREEMENT_1
import com.emilioeh.voicenotes.e2e.E2e.AGREEMENT_2
import com.emilioeh.voicenotes.e2e.E2e.MEETING_TITLE
import com.emilioeh.voicenotes.e2e.E2e.TODO_1
import com.emilioeh.voicenotes.e2e.E2e.TODO_2
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shell
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.models.ModelCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end flows through the real app on an emulator. The workflow runs each test on its own
 * (one instrumentation call per test), first-launch first, so one crash doesn't hide the rest.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MainFlowsTest {

    @get:Rule val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        shell("cmd uimode night no")
        E2e.device.setOrientationNatural()
        shell("wm size reset")
    }

    @After fun tearDown() {
        runCatching { scenario?.close() }
        runCatching { E2e.device.setOrientationNatural(); E2e.device.unfreezeRotation() }
        shell("wm size reset")
        shell("cmd uimode night no")
    }

    private fun launch(recordingId: String? = null) {
        scenario = ActivityScenario.launch(E2e.openIntent(recordingId))
        E2e.dismissSystemNotResponding()
        compose.waitForIdle()
    }

    // False while another window (a permission prompt) covers the app and Compose has no screen to read.
    private fun seen(text: String, substring: Boolean = false) = runCatching {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    private fun waitText(text: String, timeoutMs: Long = 10_000, substring: Boolean = false) =
        compose.waitUntil(timeoutMs) { seen(text, substring) }

    private fun waitDesc(desc: String, timeoutMs: Long = 10_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().isNotEmpty() }

    /** Opens the seeded note from the list on Today once its row is clear of the bar, which would take the tap. */
    private fun openMeeting() {
        val row = hasTestTag("rec-row") and hasText(MEETING_TITLE)
        repeat(6) {
            val pill = runCatching { compose.onNodeWithTag("record").fetchSemanticsNode().boundsInRoot }.getOrNull()
            val r = compose.onAllNodes(row).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            if (r != null && (pill == null || r.bottom < pill.top)) {
                compose.onNode(row).performClick()
                return
            }
            val d = E2e.device
            d.swipe(d.displayWidth / 2, (d.displayHeight * 0.6).toInt(), d.displayWidth / 2, (d.displayHeight * 0.15).toInt(), 20)
            Thread.sleep(800)
            compose.waitForIdle()
        }
        compose.onNode(row).performClick()
    }

    /** The player's "0:07 / 0:30" text, as milliseconds played. */
    private fun playerPositionMs(): Long {
        val nodes = compose.onAllNodes(hasText(" / ", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        val t = nodes.firstNotNullOfOrNull { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString("")?.takeIf { Regex("""^\d+:\d\d / \d+:\d\d$""").matches(it) }
        } ?: return -1
        val (m, s) = t.substringBefore(" /").split(":").map { it.toLong() }
        return (m * 60 + s) * 1000
    }

    private fun tagged(tag: String) = runCatching { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        .getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    /** From Today to the to-dos page, by the words at the top of its tile (its rows tick to-dos off). */
    private fun openTodos(picture: String? = null) {
        compose.waitUntil(20_000) { tagged("todo-tick") }
        picture?.let { shot(it) }
        compose.onNode(hasText("To-dos") and hasAnyAncestor(hasTestTag("todos")), useUnmergedTree = true).performClick()
    }

    private fun isPlaying() = compose.onAllNodesWithContentDescription("Pause").fetchSemanticsNodes().isNotEmpty()

    private fun grantAll() = E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)

    // ------------------------------------------------------------------------------------------

    /** Fresh install: the notification and microphone prompts, the empty home, then a real recording. */
    @Test fun t01_firstLaunch_permissions_andRecording() {
        E2e.clearAll()
        launch()
        val askedNotif = E2e.answerPermission(allow = true, timeoutMs = 20_000)
        log("notification prompt shown: $askedNotif")
        waitText("Record your first note")
        assertTrue("The setup card should show with no models", seen("Two downloads and you’re set"))
        shot("01a-first-launch-home")

        compose.onNodeWithTag("record").performClick()
        val askedMic = E2e.answerPermission(allow = true, timeoutMs = 20_000)
        assertTrue("Android should ask for the microphone the first time", askedMic)
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("record-stop").fetchSemanticsNodes().isNotEmpty() }
        shot("01b-recorder")
        Thread.sleep(3_000)
        compose.onNodeWithTag("record-mark").performClick()
        Thread.sleep(2_500)
        shot("01c-recorder-marked")
        // Stop is held to end a recording; its click action stops it straight away.
        compose.onNodeWithTag("record-stop").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)

        E2e.waitFor(20_000, "the recording to be saved") { app.store.recordings.value.any { it.durationMs > 0 } }
        val rec = app.store.recordings.value.first()
        waitText(rec.title, 15_000)
        waitText("Make notes from this recording", 10_000)
        shot("01d-new-note")
        log("recorded ${rec.durationMs} ms, bookmarks ${rec.bookmarks}, file ${app.store.audioFile(rec).length()} bytes")
        assertTrue("Recording should be about 5 s long, was ${rec.durationMs} ms", rec.durationMs in 4_000..15_000)
        assertEquals("One marked moment", 1, rec.bookmarks.size)
        assertTrue("Audio file should have sound data", app.store.audioFile(rec).length() > 16_000)
    }

    /** The note: title, people, marked moments, summary, transcript and the player. */
    @Test fun t02_noteScreen_andPlayer() {
        grantAll(); E2e.clearAll()
        val rec = E2e.seedMeeting()
        launch(rec.id)
        waitText(MEETING_TITLE)
        val problems = mutableListOf<String>()
        fun check(what: String, ok: Boolean) { if (!ok) problems += what }
        check("people chip Ana", seen("Ana"))
        check("people chip Speaker 2", seen("Speaker 2"))
        check("marked moment 0:05", seen("0:05"))
        check("marked moment 0:12", seen("0:12"))
        check("summary text", seen("The beta ships on Friday", substring = true))
        check("Overview section", seen("Overview"))
        check("Key points section", seen("Key points"))
        check("Decisions section", seen("Decisions"))
        check("To-dos section", seen("To-dos"))
        check("to-do source line", seen("▶ 0:09", substring = true))
        check("decision source line", seen("▶ 0:22", substring = true))
        check("theme shows how many moments", seen("2 moments"))
        check("theme moments start closed", !seen("▶ 0:00", substring = true))
        runCatching { compose.onNodeWithText(E2e.KEY_POINT_1, useUnmergedTree = true).performScrollTo().performClick() }
        runCatching { waitText("▶ 0:00", 5_000, substring = true) }
        check("tapping a theme shows its moments", seen("▶ 0:00", substring = true))
        check("no old Agreements section", !seen("Agreements"))
        check("Transcript section", seen("Transcript"))
        check("transcript line", seen("we can ship the beta", substring = true))
        shot("02a-note-top")

        compose.onNodeWithContentDescription("Play").performClick()
        compose.waitUntil(5_000) { isPlaying() }
        // Audio on the emulator takes a few seconds to start; a phone starts at once.
        val t0 = System.currentTimeMillis()
        runCatching { compose.waitUntil(10_000) { playerPositionMs() >= 1_000 } }
        val pos = playerPositionMs()
        log("position $pos ms after ${System.currentTimeMillis() - t0} ms")
        check("player moves forward (was $pos ms after 10 s)", pos >= 1_000)
        shot("02b-note-playing")

        // Does the emulator's audio clock move at all? Sample it for 3 s while playing.
        val samples = (0 until 6).map { Thread.sleep(500); playerPositionMs() }
        val clockMoves = samples.last() > samples.first()
        log("position while playing: $samples (clock moves: $clockMoves)")

        // "Follow the audio" scrolls the note to the transcript while it plays; the mark is at the top.
        compose.onNodeWithText("0:12", useUnmergedTree = true).performScrollTo().performClick()
        shot("02b2-after-mark-tap")
        runCatching { compose.waitUntil(6_000) { playerPositionMs() in 11_000..15_000 } }
        val jumped = playerPositionMs()
        log("after tapping 0:12: position $jumped ms, playing ${isPlaying()}")
        if (jumped !in 11_000..15_000) {
            if (clockMoves) check("tapping the 0:12 mark jumps there (at $jumped ms)", false)
            else log("NOT VERIFIED: the emulator's audio clock is stuck at ${samples.last()} ms, so the jump to 0:12 can't be checked here")
        }

        compose.onNodeWithContentDescription("Pause").performClick()
        Thread.sleep(800)
        check("pause stops playback", !isPlaying())

        compose.onNodeWithText("Transcript").performScrollTo()
        shot("02c-note-transcript")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /**
     * The to-dos page: opened from its tile on Today, groups by when, the person filter, ticking off with
     * Undo, the tick in the note, and a source line that opens the note and plays from there.
     */
    @Test fun t03_todosPage_andCheckboxes() {
        grantAll(); E2e.clearAll()
        val rec = E2e.seedMeeting()
        launch()
        openTodos("03a-today-with-todos")
        waitText("2 things to do from your recordings.")
        // "by tomorrow" lands in the next 7 days; the other has no time.
        assertTrue("Next 7 days group", seen("Next 7 days"))
        assertTrue("Unscheduled group", seen("Unscheduled"))
        assertTrue("time chip", seen("by tomorrow", substring = true))
        shot("03b-todos-page")

        // Schedule the unscheduled one from its calendar button: a quick pick, Undo, then the calendar.
        compose.onNodeWithTag("schedule").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("schedule-sheet").fetchSemanticsNodes().isNotEmpty() }
        shot("03b2-schedule-sheet")
        compose.onNodeWithTag("pick-Tomorrow").performClick()
        waitText("Scheduled for tomorrow")
        compose.waitUntil(5_000) { !seen("Unscheduled") }
        assertTrue("due chip", seen("due tomorrow"))
        assertTrue("day kept with the note", app.store.schedules(rec.id).isNotEmpty())
        compose.onNodeWithText("Undo").performClick()
        waitText("Unscheduled")
        compose.onNodeWithTag("schedule").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("pick-calendar").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pick-calendar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("schedule-ok").fetchSemanticsNodes().isNotEmpty() }
        shot("03b3-schedule-calendar")
        compose.onNodeWithTag("schedule-ok").performClick()
        waitText("Scheduled for today")
        waitText("Today")
        // A tap on the day chip changes it; clearing puts it back under Unscheduled.
        compose.onNodeWithText("due today", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("pick-clear").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pick-clear").performClick()
        waitText("Unscheduled")
        assertTrue("day cleared", app.store.schedules(rec.id).isEmpty())

        // Filter by person.
        compose.onNodeWithTag("person-Ana").performClick()
        waitText("1 thing for Ana.")
        assertTrue(seen(TODO_1)); assertTrue(!seen(TODO_2))
        shot("03c-todos-ana")
        compose.onNodeWithText("All").performClick()
        waitText("2 things to do from your recordings.")

        // Tick one off, with Undo.
        compose.onNodeWithText(TODO_1, useUnmergedTree = true).performClick()
        waitText("1 thing to do from your recordings.")
        assertNotNull("Tick saved with the note", app.store.ticks(rec.id)[NoteItems.key(TODO_1)])
        waitText("Marked done")
        compose.onNodeWithText("Undo").performClick()
        waitText("2 things to do from your recordings.")
        compose.onNodeWithText(TODO_1, useUnmergedTree = true).performClick()
        waitText("1 thing to do from your recordings.")
        compose.onNodeWithTag("toggle-done").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(TODO_1, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        shot("03d-todos-ticked")

        // The source line opens the note there and plays.
        compose.onNodeWithText("0:15", substring = true, useUnmergedTree = true).performScrollTo().performClick()
        waitText("Overview")
        compose.waitUntil(5_000) { isPlaying() }
        shot("03e-note-from-todo")

        // The same tick shows in the note, and unticking there brings it back.
        E2e.device.pressBack()
        waitText("1 thing to do from your recordings.")
        E2e.device.pressBack()
        waitText("Recent")
        compose.waitUntil(15_000) { !seen("Marked done") } // the message sits over the list and takes the tap
        openMeeting()
        waitText("Overview") // Today has a To-dos tile of its own
        waitText("To-dos")
        val boxes = compose.onAllNodes(isToggleable())
        boxes[0].performScrollTo().assertIsOn()
        boxes[1].assertIsOff()
        boxes[0].performClick()
        compose.waitUntil(5_000) { app.store.ticks(rec.id).isEmpty() }
        boxes[0].assertIsOff()

        scenario?.close()
        launch()
        openTodos()
        waitText("2 things to do from your recordings.")
    }

    /** Decisions with who, to-dos with by when, and naming a speaker once updates both. */
    @Test fun t04_agreements_andSpeakerNames() {
        grantAll(); E2e.clearAll()
        val rec = E2e.seedMeeting()
        launch(rec.id)
        waitText(MEETING_TITLE)
        compose.onNodeWithText(AGREEMENT_1, useUnmergedTree = true).performScrollTo()
        assertTrue(seen(AGREEMENT_2))
        assertTrue("by-when chip", seen("by tomorrow"))
        assertTrue("Everyone chip", seen("Everyone"))
        shot("04a-agreements")

        compose.onAllNodesWithText("Speaker 2").onFirst().performScrollTo().performClick()
        waitText("Name this speaker")
        compose.onNode(hasText("Speaker 2") and androidx.compose.ui.test.hasSetTextAction()).performTextReplacement("Ben")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { app.store.speakerNames(rec.id)[1] == "Ben" }
        compose.waitUntil(5_000) { !seen("Speaker 2") }
        compose.onNodeWithText(AGREEMENT_1, useUnmergedTree = true).performScrollTo()
        assertTrue("The decision now shows Ben", seen("Ben"))
        shot("04b-agreements-ben")
    }

    /** Voice Confetti (light) and Night Glow (dark), including switching while the app is open. */
    @Test fun t05_lightAndDarkThemes() {
        grantAll(); E2e.clearAll()
        val rec = E2e.seedMeeting()
        val problems = mutableListOf<String>()

        launch()
        waitText(MEETING_TITLE)
        // Across the top of the page, above the colored tiles.
        val light = E2e.brightnessOf(shot("05a-home-light"), 0.06f)
        openMeeting()
        waitText("Overview")
        shot("05b-note-light")
        scenario?.close()

        shell("cmd uimode night yes")
        Thread.sleep(1_500)
        launch()
        waitText(MEETING_TITLE)
        val dark = E2e.brightnessOf(shot("05c-home-dark"), 0.06f)
        openMeeting()
        waitText("Overview")
        shot("05d-note-dark")

        // Switch back to light while the note is open.
        shell("cmd uimode night no")
        Thread.sleep(2_500)
        compose.waitForIdle()
        if (!seen("Overview")) problems += "after switching to light while open, the note closed"
        val back = E2e.brightnessOf(shot("05e-note-switched-to-light"), 0.45f)

        log("brightness light=$light dark=$dark switched=$back (rec ${rec.id})")
        if (light < 0.6f) problems += "light theme looks dark (brightness $light)"
        if (dark > 0.35f) problems += "dark theme looks light (brightness $dark)"
        if (back < 0.6f) problems += "after switching back, still dark (brightness $back)"
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /** Rotating or unfolding during playback: the note should stay open and keep playing. */
    @Test fun t06_configChange_duringPlayback() {
        grantAll(); E2e.clearAll()
        val rec = E2e.seedMeeting(seconds = 40)
        launch(rec.id)
        waitText(MEETING_TITLE)
        val problems = mutableListOf<String>()

        compose.onNodeWithContentDescription("Play").performClick()
        compose.waitUntil(5_000) { isPlaying() }
        runCatching { compose.waitUntil(10_000) { playerPositionMs() >= 1_000 } } // emulator audio starts slowly
        val before = playerPositionMs()

        E2e.device.setOrientationLeft()
        Thread.sleep(2_500)
        compose.waitForIdle()
        shot("06a-rotated-landscape")
        if (!seen(MEETING_TITLE)) problems += "rotating closed the note"
        if (!isPlaying()) problems += "rotating stopped playback"
        val afterRotate = playerPositionMs()
        if (afterRotate < before) problems += "rotating moved playback back to ${afterRotate}ms (was ${before}ms)"
        log("rotate: before=$before after=$afterRotate playing=${isPlaying()}")

        E2e.device.setOrientationNatural()
        Thread.sleep(2_000)
        compose.waitForIdle()
        if (!isPlaying()) {
            compose.onNodeWithContentDescription("Play").performClick()
            compose.waitUntil(5_000) { isPlaying() }
        }
        runCatching { compose.waitUntil(10_000) { playerPositionMs() >= 1_000 } }
        val beforeFold = playerPositionMs()

        // A Fold-sized inner screen, then back: the same screen size change as unfolding the phone.
        shell("wm size 1812x2176")
        Thread.sleep(3_000)
        compose.waitForIdle()
        shot("06b-unfolded")
        if (!seen(MEETING_TITLE)) problems += "unfolding closed the note"
        if (!isPlaying()) problems += "unfolding stopped playback"
        val afterFold = playerPositionMs()
        if (afterFold < beforeFold) problems += "unfolding moved playback back to ${afterFold}ms (was ${beforeFold}ms)"
        log("fold: before=$beforeFold after=$afterFold playing=${isPlaying()}")
        shell("wm size reset")
        Thread.sleep(2_000)
        compose.waitForIdle()
        if (!seen(MEETING_TITLE)) problems += "folding back closed the note"
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /** Real speech to text with the smallest model (Whisper Tiny, 32 MB) on a short speech clip. */
    @Test fun t07_makeNotes_whisperTiny() {
        grantAll(); E2e.clearAll()
        app.settings.update { copy(llmModelId = null) }
        val tiny = ModelCatalog.builtIn.first { it.id == "whisper-tiny-q5" }
        E2e.installModel(tiny)
        app.models.installedOf(com.emilioeh.voicenotes.models.ModelKind.LLM).forEach { app.models.delete(it) }
        assertEquals(tiny.id, app.models.selected(com.emilioeh.voicenotes.models.ModelKind.WHISPER)?.id)

        val clip = File(app.cacheDir, "jfk.wav")
        E2e.download("https://raw.githubusercontent.com/ggml-org/whisper.cpp/master/samples/jfk.wav", clip)
        val rec = Importer.import(app, app.store, Uri.fromFile(clip))
        launch(rec.id)
        waitText("Make notes")
        shot("07a-before-make-notes")
        val t0 = System.currentTimeMillis()
        compose.onNodeWithText("Make notes").performClick()
        E2e.waitFor(6 * 60_000L, "the transcript") {
            app.store.transcript(rec.id) != null && app.jobs.current.value == null && app.jobs.queue.value.isEmpty()
        }
        val secs = (System.currentTimeMillis() - t0) / 1000
        val text = app.store.transcript(rec.id)!!.joinToString(" ") { it.text }
        log("whisper tiny took ${secs}s: $text")
        assertNull("Error: ${app.jobs.errors.value[rec.id]}", app.jobs.errors.value[rec.id])
        assertTrue("Transcript should contain 'country': $text", text.lowercase().contains("country"))
        waitText("country", 10_000, substring = true)
        shot("07b-transcript")
    }

    /** The smallest summary model (Qwen3.5 2B): overview, key points, decisions, to-dos and a title from one read. */
    @Test fun t08_summaryModel_agreementsSummaryTodos() {
        grantAll(); E2e.clearAll()
        val llm = ModelCatalog.builtIn.first { it.id == "qwen35-2b" }
        E2e.installModel(llm)
        app.settings.update { copy(threads = 2, contextSize = 4096) } // the CI emulator has 2 cores; more threads only fight
        val store = app.store
        val rec = store.create("Recording 12/12", "recorded", "wav", titleBy = Recording.TITLE_APP)
        E2e.writeWav(store.audioFile(rec), 30)
        store.save(rec.copy(durationMs = 30_000))
        store.saveTranscript(
            rec.id,
            listOf(
                Segment(0, 5_000, "Hi, this is Maria from Northside Dental calling about your appointment.", 0),
                Segment(5_000, 10_000, "Hi Maria. Can we move the cleaning to next Tuesday afternoon?", 1),
                Segment(10_000, 16_000, "Yes, Tuesday at three works. I'll email you the new time today.", 0),
                Segment(16_000, 22_000, "Great. And I'll bring my new insurance card when I come in.", 1),
                Segment(22_000, 30_000, "Perfect. We agreed: Tuesday at three, and you bring the insurance card.", 0),
            ),
            "seeded", "en",
        )
        launch(rec.id)
        val makeAll = "Make the notes"
        waitText(makeAll, 15_000)
        shot("08a-before")
        // One button makes every section from one read of the transcript.
        val t0 = System.currentTimeMillis()
        compose.onNodeWithText(makeAll).performScrollTo().performClick()
        var lastLog = 0L
        E2e.waitFor(30 * 60_000L, "the notes from the summary model") {
            if (System.currentTimeMillis() - lastLog > 60_000) {
                lastLog = System.currentTimeMillis()
                log("notes: ${(lastLog - t0) / 1000}s, now ${app.jobs.current.value}")
            }
            store.output(rec.id, OutputType.TODOS) != null
        }
        val secs = (System.currentTimeMillis() - t0) / 1000
        assertNull("Error: ${app.jobs.errors.value[rec.id]}", app.jobs.errors.value[rec.id])
        E2e.waitFor(5 * 60_000L, "the summary model to finish") { app.jobs.current.value == null && app.jobs.queue.value.isEmpty() }
        compose.waitForIdle()
        shot("08b-notes")
        compose.onNodeWithText("To-dos").performScrollTo()
        shot("08c-todos")
        val after = store.get(rec.id)!!
        val summary = store.output(rec.id, OutputType.SUMMARY)
        log("notes took ${secs}s, stats ${app.jobs.lastNotesStats}, title now '${after.title}' (${after.titleBy})")
        log("summary:\n$summary")
        log("decisions:\n${store.output(rec.id, OutputType.DECISIONS)}")
        log("to-dos:\n${store.output(rec.id, OutputType.TODOS)}")
        val split = NotesFormat.splitSummary(summary)
        assertTrue("The summary should have an Overview and Key points: $summary", split != null)
        assertTrue("The overview should not be empty", split!!.first.isNotBlank())
        assertTrue("Decisions should be saved", store.output(rec.id, OutputType.DECISIONS) != null)
        val themes = NotesFormat.keyPoints(split.second)
        assertTrue("Key points should be themes with moments behind them: $themes", themes.any { it.moments.isNotEmpty() })
        val decided = NoteItems.decisions(store.output(rec.id, OutputType.DECISIONS))
        assertTrue("Each decision should point at where it was said: $decided", decided.isEmpty() || decided.any { it.atMs != null })
        assertNull("Agreements are replaced by Decisions", store.output(rec.id, OutputType.AGREEMENTS))
        val (asks, reused) = app.jobs.lastNotesStats!!
        assertTrue("Later questions should carry on from the first read ($reused tokens over $asks questions)", reused > 0)
        val todos = NoteItems.todos(store.output(rec.id, OutputType.TODOS))
        assertTrue("To-dos should list a promise", todos.isNotEmpty())
        assertTrue("A to-do should point at the line it came from: $todos", todos.any { it.atMs != null })
        assertTrue("The placeholder title should be replaced (still '${after.title}')", after.titleBy != Recording.TITLE_APP)
    }

    /**
     * A long recording, longer than the model holds at once: the notes are made in parts, in order,
     * and a promise made in the last minute still makes it into the to-dos.
     */
    @Test fun t10_longRecording_readInParts_keepsTheEnd() {
        grantAll(); E2e.clearAll()
        val llm = ModelCatalog.builtIn.first { it.id == "qwen35-2b" }
        E2e.installModel(llm)
        app.settings.update { copy(threads = 2, contextSize = 4096) } // smaller memory so a shorter transcript still needs parts
        val talk = listOf(
            "Let's go through the store opening plan one more time, starting with the floor layout.",
            "The shelving for the front room came in last week, and two of the units were the wrong height.",
            "The supplier said they can swap them, but it takes about ten days to get new ones out here.",
            "We could open with the short units in the corner and move them later, nobody will notice.",
            "I'd rather not, the corner is where the coffee bar goes and it needs the tall ones for the cups.",
            "Then the coffee bar opens a week late, which is fine, the soft opening is mostly the bookshop anyway.",
            "On staffing, we have four people trained on the register and two more starting next month.",
            "The weekend shifts are the problem, everyone wants Saturday off because of the farmers market.",
            "Maybe we rotate it, each person gets one Saturday off a month and we tell them up front.",
            "The window display is mostly done, it just needs the lights and the new sign from the printer.",
            "The printer sent a proof yesterday and the colors look washed out compared to the logo.",
            "The budget for the opening party is still around two thousand, most of it is food and the band.",
            "The band asked whether they can play outside if the weather is good, it would draw people in.",
            "The city permit for the sidewalk covers tables but I am not sure it covers live music outside.",
            "For the first month we will keep the hours short, ten to six, and see when people actually come.",
        )
        val segs = mutableListOf<Segment>()
        var at = 0L
        var k = 0
        while (segs.sumOf { it.text.split(' ').size } < 3_200) {
            val text = talk[k % talk.size] + " " + talk[(k * 4 + 3) % talk.size]
            segs += Segment(at, at + 12_000, text, k % 2)
            at += 12_000; k++
        }
        segs += Segment(at, at + 6_000, "Before we wrap up, Lucia still needs the signed lease for the bank.", 0)
        segs += Segment(at + 6_000, at + 12_000, "Right. I'll send Lucia the signed lease on Friday.", 1)
        at += 12_000
        val store = app.store
        val rec = store.create("Recording 12/14", "recorded", "wav", titleBy = Recording.TITLE_APP)
        E2e.writeWav(store.audioFile(rec), 30)
        store.save(rec.copy(durationMs = at))
        store.saveTranscript(rec.id, segs, "seeded", "en")
        launch(rec.id)
        waitText("Make the notes", 15_000)
        val t0 = System.currentTimeMillis()
        compose.onNodeWithText("Make the notes").performScrollTo().performClick()
        var lastLog = 0L
        E2e.waitFor(45 * 60_000L, "the notes for the long recording") {
            if (System.currentTimeMillis() - lastLog > 60_000) {
                lastLog = System.currentTimeMillis()
                log("long notes: ${(lastLog - t0) / 1000}s, now ${app.jobs.current.value}")
            }
            store.output(rec.id, OutputType.TODOS) != null || app.jobs.errors.value[rec.id] != null
        }
        assertNull("Error: ${app.jobs.errors.value[rec.id]}", app.jobs.errors.value[rec.id])
        E2e.waitFor(5 * 60_000L, "the summary model to finish") { app.jobs.current.value == null && app.jobs.queue.value.isEmpty() }
        val summary = store.output(rec.id, OutputType.SUMMARY)
        val todosMd = store.output(rec.id, OutputType.TODOS)
        log("long notes took ${(System.currentTimeMillis() - t0) / 1000}s for ${segs.sumOf { it.text.split(' ').size }} words, stats ${app.jobs.lastNotesStats}")
        log("summary:\n$summary")
        log("decisions:\n${store.output(rec.id, OutputType.DECISIONS)}")
        log("to-dos:\n$todosMd")
        val (asks, _) = app.jobs.lastNotesStats!!
        assertTrue("A transcript this long should be read in more than one part ($asks questions)", asks > 7)
        val split = NotesFormat.splitSummary(summary)
        assertTrue("The summary should have an Overview and Key points: $summary", split != null && split.first.isNotBlank())
        val todos = NoteItems.todos(todosMd)
        assertTrue("The promise in the last minute should be a to-do: $todos", todos.any { it.text.contains("lease", ignoreCase = true) })
        compose.waitForIdle()
        compose.onNodeWithText("To-dos").performScrollTo()
        shot("10a-long-todos")
    }

    /**
     * Speaker labels with the English voice model on real two-person English speech, then a re-run
     * of the transcript that keeps the user's fixed line and the name they gave.
     */
    @Test fun t09_speakerLabels_english_andRerunKeepsWork() {
        grantAll(); E2e.clearAll()
        app.voiceprints.all().forEach { app.voiceprints.forget(it.name) }
        app.settings.update { copy(llmModelId = null, speakerLabels = true, speakerCount = 0, threads = 2) }
        val tiny = ModelCatalog.builtIn.first { it.id == "whisper-tiny-q5" }
        E2e.installModel(tiny)
        val speaker = ModelCatalog.builtIn.first { it.id == ModelCatalog.SPEAKER_ID }
        E2e.installModel(speaker)
        app.models.installedOf(com.emilioeh.voicenotes.models.ModelKind.LLM).forEach { app.models.delete(it) }
        assertEquals(speaker.id, app.models.selected(com.emilioeh.voicenotes.models.ModelKind.SPEAKER)?.id)

        val clip = File(app.cacheDir, "two-speakers-en.wav")
        E2e.download("https://huggingface.co/csukuangfj/speaker-embedding-models/resolve/main/2-two-speakers-en.wav", clip)
        val rec = Importer.import(app, app.store, Uri.fromFile(clip))
        fun idle() = app.jobs.current.value == null && app.jobs.queue.value.isEmpty()
        app.jobs.transcribe(rec.id)
        E2e.waitFor(10 * 60_000L, "the transcript with speakers") { app.store.transcript(rec.id) != null && idle() }
        assertNull("Error: ${app.jobs.errors.value[rec.id]}", app.jobs.errors.value[rec.id])
        val first = app.store.transcript(rec.id)!!
        val ids = com.emilioeh.voicenotes.data.Speakers.ids(first)
        log("speakers ${ids.size}: " + first.joinToString(" | ") { "${it.speaker}: ${it.text.trim()}" })
        assertTrue("Expected 2 or 3 speakers, found ${ids.size}", ids.size in 2..3)

        // Name the first voice and fix a line, then make the transcript again.
        app.store.saveSpeakerNames(rec.id, mapOf(first[0].speaker to "Ana"))
        val fixed = first.mapIndexed { i, s -> if (i == 1) s.copy(text = "A line I fixed by hand.") else s }
        app.store.editTranscript(rec.id, fixed)
        app.jobs.transcribe(rec.id)
        Thread.sleep(1_000)
        E2e.waitFor(10 * 60_000L, "the second transcript") { idle() }
        assertNull("Error: ${app.jobs.errors.value[rec.id]}", app.jobs.errors.value[rec.id])
        val second = app.store.transcript(rec.id)!!
        log("after re-run: " + second.joinToString(" | ") { "${it.speaker}: ${it.text.trim()}" } + " names=" + app.store.speakerNames(rec.id))
        assertTrue("The fixed line should stay", second.any { it.text == "A line I fixed by hand." })
        assertTrue("The name should stay", app.store.speakerNames(rec.id).containsValue("Ana"))
        assertTrue("Undo should still be offered", app.store.isEdited(rec.id))
        launch(rec.id)
        waitText("Ana", 15_000)
        shot("09-speakers-after-rerun")

        // The named voice is remembered: the same people in a new recording get the name by themselves.
        val voices = app.store.voices(rec.id)
        log("voices for speakers ${voices.keys}")
        val anaKey = app.store.speakerNames(rec.id).entries.first { it.value == "Ana" }.key
        app.voiceprints.learn("Ana", voices[anaKey] ?: error("No voiceprint saved for Ana's speaker"))
        val clip2 = File(app.cacheDir, "two-speakers-en-again.wav")
        clip.copyTo(clip2, overwrite = true)
        val rec2 = Importer.import(app, app.store, Uri.fromFile(clip2))
        app.jobs.transcribe(rec2.id)
        Thread.sleep(1_000)
        E2e.waitFor(10 * 60_000L, "the second recording's transcript") { app.store.transcript(rec2.id) != null && idle() }
        assertNull("Error: ${app.jobs.errors.value[rec2.id]}", app.jobs.errors.value[rec2.id])
        log("second recording names=" + app.store.speakerNames(rec2.id))
        assertTrue("Ana should be recognized by voice", app.store.speakerNames(rec2.id).containsValue("Ana"))
        app.voiceprints.forget("Ana")
    }

    /**
     * What opens the app from outside lands in the right place: a finished note's notification, the
     * Search shortcut and shared text; Back goes to Today from each.
     */
    @Test fun t12_waysIn_landRight_andBackGoesToToday() {
        grantAll(); E2e.clearAll()
        val rec = E2e.seedMeeting()
        val problems = mutableListOf<String>()
        fun backToToday(from: String) {
            E2e.device.pressBack(); Thread.sleep(1_000); compose.waitForIdle()
            if (!runCatching { compose.waitUntil(10_000) { tagged("today-list") } }.isSuccess) { problems += "back from $from didn't go to Today"; shot("zz-12-$from") }
        }
        fun send(intent: android.content.Intent) = E2e.app.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        fun open(action: String) = android.content.Intent(E2e.app, MainActivity::class.java).setAction(action)
        launch()
        compose.waitUntil(20_000) { tagged("today-list") }

        send(E2e.openIntent(rec.id))
        waitText("Overview", 20_000)
        backToToday("a note's notification")

        send(open(MainActivity.ACTION_SEARCH))
        compose.waitUntil(20_000) { tagged("search-field") }
        compose.onNodeWithTag("search-field").performTextInput("launch")
        compose.waitUntil(20_000) { tagged("rec-row") }
        shot("12a-search-shortcut")
        compose.onNodeWithTag("search-field").performTextInput(" zebra")
        waitText("Nothing matches")
        E2e.device.pressBack() // closes the keyboard, if it's up
        Thread.sleep(1_000)
        if (tagged("search-field")) backToToday("search") else if (!tagged("today-list")) problems += "back from search didn't go to Today"

        send(open(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, "Water the tomatoes in the morning. The leaves dry faster that way.\n\nPick them when they come off with a light twist."))
        E2e.waitFor(30_000, "the shared text to be saved") { app.reads.reads.value.isNotEmpty() }
        compose.waitUntil(30_000) { !tagged("today-list") }
        shot("12b-shared-text")
        app.listener.pause()
        backToToday("shared text")

        // A tap on Record from inside a folder keeps what's recorded in that folder.
        val folder = app.folders.create("Garden")
        compose.onNodeWithTag("tab-library").performClick()
        compose.waitUntil(20_000) { tagged("folder-Garden") }
        compose.onNodeWithTag("folder-Garden").performClick()
        waitText("This folder is empty")
        compose.onNodeWithTag("record").performClick()
        compose.waitUntil(20_000) { tagged("record-stop") }
        Thread.sleep(2_500)
        E2e.device.pressBack()
        compose.waitUntil(10_000) { tagged("folder-list") }
        shot("12c-recording-in-folder")
        compose.onNodeWithTag("record").performClick()
        compose.waitUntil(20_000) { tagged("record-stop") }
        compose.onNodeWithTag("record-stop").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        E2e.waitFor(20_000, "the recording to be saved") { app.store.recordings.value.any { it.folderId == folder.id && it.durationMs > 0 } }
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /**
     * The Recap page: today's recording with what was decided and what to follow up, the arrow to
     * the day before, and a tap on a recording that opens its note.
     */
    @Test fun t11_recapPage() {
        grantAll(); E2e.clearAll()
        E2e.seedMeeting()
        E2e.seedMeeting(title = "Budget call", ageMs = 24 * 3_600_000L)
        launch()
        // With no recap written for today yet, the card on Today starts at yesterday; step on to today.
        compose.waitUntil(20_000) { tagged("recap-open") && tagged("recap-newer") }
        shot("11-today-with-recap")
        compose.onNodeWithTag("recap-newer").performClick()
        waitText("Today so far")
        compose.onNodeWithTag("recap-open").performClick()
        waitText("What you talked about")
        compose.onNodeWithTag("page-title").assertTextEquals("Today")
        assertTrue("today's recording", seen(MEETING_TITLE))
        // Yesterday's call isn't one of today's recordings; its to-do "by tomorrow" is due today, so that's listed.
        compose.onAllNodesWithTag("recap-rec").assertCountEquals(1)
        shot("11a-recap-today")
        compose.onNodeWithTag("recap-list").performScrollToNode(hasText("To follow up"))
        compose.onNodeWithTag("recap-list").performScrollToNode(hasText(TODO_1, substring = true))
        shot("11b-recap-follow-up")

        // Back to the top, where the day arrows are.
        compose.onNodeWithTag("recap-list").performScrollToIndex(0)
        compose.onNodeWithTag("recap-older").performClick()
        waitText("Budget call")
        compose.onNodeWithTag("page-title").assertTextEquals("Yesterday")
        compose.waitUntil(5_000) { !seen(MEETING_TITLE) } // only that day
        shot("11c-recap-yesterday")
        compose.onNodeWithTag("recap-newer").performClick()
        waitText(MEETING_TITLE)

        compose.onNodeWithTag("recap-list").performScrollToNode(hasText(MEETING_TITLE))
        compose.onNode(hasTestTag("recap-rec") and hasText(MEETING_TITLE)).performClick()
        waitText("Overview")
        E2e.device.pressBack()
        waitText("What you talked about")
    }
}
