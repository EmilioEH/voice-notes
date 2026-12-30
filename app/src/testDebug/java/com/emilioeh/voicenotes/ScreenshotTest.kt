package com.emilioeh.voicenotes

import android.Manifest
import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.RemoteViews
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.widget.RecordWidget
import com.emilioeh.voicenotes.work.RecorderUiState
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val OUT = "build/outputs/roborazzi"
private const val COVER = "w390dp-h860dp"
private const val UNFOLDED = "w820dp-h900dp"

private fun seedMeeting(app: VoiceNotesApp): Recording {
    val store = app.store
    store.recordings.value.forEach { store.delete(it.id) }
    val rec = store.create("Launch sync with Ana", "recorded", "wav", titleBy = Recording.TITLE_AI)
    store.save(rec.copy(durationMs = 30_000L, bookmarks = listOf(5_000L, 12_000L)))
    store.saveTranscript(
        rec.id,
        listOf(
            Segment(0, 4_000, "Okay, let's talk about the launch.", 0),
            Segment(4_000, 9_000, "I think we can ship the beta on Friday.", 1),
            Segment(9_000, 15_000, "Great. I'll send the beta build to the testers tomorrow.", 0),
        ),
        model = "seeded",
        language = "en",
    )
    store.saveSpeakerNames(rec.id, mapOf(0 to "Ana"))
    store.saveOutput(
        rec.id, OutputType.SUMMARY,
        "## Overview\nAna and the team planned the launch. The beta ships on Friday.\n\n## Key points\n- The beta ships on Friday",
    )
    store.saveOutput(rec.id, OutputType.DECISIONS, "- Speaker 2: Ship the beta on Friday")
    store.saveOutput(
        rec.id, OutputType.TODOS,
        "- [ ] Send the beta build to the testers (who: Ana; by: tomorrow)\n  > 0:09 Ana: Great. I'll send the beta build to the testers tomorrow.\n" +
            "- [ ] Book the room for the launch party (who: Speaker 2)\n  > 0:04 Speaker 2: I think we can ship the beta on Friday.",
    )
    return store.get(rec.id)!!
}

/**
 * The view-model factory keeps the first test's app forever (a static field), so later tests read
 * that app's empty store. Forget it before each test so every screen reads the app the test seeded.
 */
internal fun forgetOldApp() {
    val cls = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory::class.java
    for (f in cls.declaredFields) {
        if (java.lang.reflect.Modifier.isStatic(f.modifiers) && f.type == cls) {
            f.isAccessible = true
            f.set(null, null)
        }
    }
}

/**
 * Fast checks that run on the build server in a few minutes, without an emulator: they draw the
 * main screens so a broken layout shows up on every push. The clock is held still, so endless
 * animations can't keep the test busy. The full emulator run (androidTest/e2e) still runs once
 * before each test build.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class ScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
        compose.mainClock.autoAdvance = false
        forgetOldApp()
        savesToATestFolder(app)
    }

    private fun screen(name: String, intent: Intent? = null) {
        ActivityScenario.launch<MainActivity>(intent ?: Intent(app, MainActivity::class.java)).use {
            compose.mainClock.advanceTimeBy(1_500)
            compose.onRoot().captureRoboImage("$OUT/$name.png")
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun homeCoverLight() { seedMeeting(app); screen("home-cover-light") }
    @Test @Config(qualifiers = "$COVER-night") fun homeCoverDark() { seedMeeting(app); screen("home-cover-dark") }
    @Test @Config(qualifiers = "$UNFOLDED-notnight") fun homeUnfoldedLight() { seedMeeting(app); screen("home-unfolded-light") }

    /**
     * Work › Clients with a recording and a page in Clients, and Ideas, on [a], the app object the screen's view model holds (under Robolectric
     * the test's application object can be a different copy). Returns Clients' id.
     */
    private fun seedFolders(a: VoiceNotesApp): String {
        seedMeeting(a)
        a.folders.folders.value.forEach { a.folders.delete(it.id) }
        a.reads.reads.value.forEach { a.reads.delete(it.id) }
        val work = a.folders.create("Work")
        a.folders.create("Ideas")
        val clients = a.folders.create("Clients", work.id)
        val client = a.store.create("Call with Northwind", "recorded", "wav")
        a.store.save(client.copy(durationMs = 95_000L))
        a.store.setFolder(listOf(client.id), clients.id)
        val read = kotlinx.coroutines.runBlocking { a.reads.addText("Pricing notes for Northwind. They want the yearly plan.", "Northwind pricing notes") }
        a.reads.setFolder(read.id, clients.id)
        return clients.id
    }

    /** Seeds folders in the running app, optionally opens [inside] Clients, and takes the picture. */
    private fun folderScreen(name: String, inside: Boolean) {
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { s ->
            compose.mainClock.advanceTimeBy(500)
            s.onActivity { a ->
                val vm = androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java]
                val clients = seedFolders(vm.core)
                if (inside) vm.openFolder(clients)
            }
            if (!inside) compose.onNodeWithTag("tab-library").performClick()
            // The list is worked out off the main thread, so step the paused clock until it shows.
            for (i in 0 until 120) {
                if (compose.onAllNodesWithTag("rec-row").fetchSemanticsNodes().isNotEmpty()) break
                Thread.sleep(50)
                compose.mainClock.advanceTimeBy(100)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onRoot().captureRoboImage("$OUT/$name.png")
            if (inside) {
                compose.onNodeWithText("Northwind pricing notes").assertExists()
                compose.onNodeWithText("Clients").assertExists()
            } else {
                compose.onNodeWithText("Work").assertExists()
            }
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun foldersHomeCoverLight() = folderScreen("folders-home-cover-light", inside = false)
    @Test @Config(qualifiers = "$COVER-night") fun foldersInsideCoverDark() = folderScreen("folders-inside-cover-dark", inside = true)

    /** The to-dos page, opened from its tile on Today. */
    private fun todosScreen(name: String) {
        seedMeeting(app)
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use {
            compose.mainClock.advanceTimeBy(1_000)
            for (i in 0 until 120) {
                if (compose.onAllNodesWithTag("todo-tick", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) break
                Thread.sleep(50)
                compose.mainClock.advanceTimeBy(100)
            }
            // By the words at the top of the tile: its rows tick to-dos off.
            compose.onNode(hasText("To-dos") and hasAnyAncestor(hasTestTag("todos")), useUnmergedTree = true).performClick()
            // The list is worked out off the main thread, so step the paused clock until it shows.
            for (i in 0 until 120) {
                if (compose.onAllNodesWithText("Next 7 days").fetchSemanticsNodes().isNotEmpty()) break
                Thread.sleep(50)
                compose.mainClock.advanceTimeBy(100)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onRoot().captureRoboImage("$OUT/$name.png")
            compose.onNodeWithText("Next 7 days").assertExists()
            compose.onNodeWithTag("schedule").assertExists()
            compose.onNodeWithText("Send the beta build to the testers").assertExists()
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun todosCoverLight() = todosScreen("todos-cover-light")
    @Test @Config(qualifiers = "$COVER-night") fun todosCoverDark() = todosScreen("todos-cover-dark")
    @Test @Config(qualifiers = "$UNFOLDED-notnight") fun todosUnfoldedLight() = todosScreen("todos-unfolded-light")

    /**
     * The daily recap: today's meeting, a written "In short",
     * and a piece listened to today with a marked passage.
     */
    private fun recapScreen(name: String) {
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { s ->
            compose.mainClock.advanceTimeBy(500)
            s.onActivity { a ->
                val vm = androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java]
                val c = vm.core
                val rec = seedMeeting(c)
                c.reads.reads.value.forEach { c.reads.delete(it.id) }
                val read = kotlinx.coroutines.runBlocking {
                    c.reads.addText("Sleep pressure builds the longer you are awake. A short nap resets some of it.", "Why naps work")
                }
                c.reads.setPosition(read.id, 1, 2)
                c.reads.addMoment(read.id, com.emilioeh.voicenotes.listen.Moment("m1", 0, "Sleep pressure builds the longer you are awake.", System.currentTimeMillis()))
                val today = java.time.LocalDate.now()
                c.recaps.save(
                    today,
                    com.emilioeh.voicenotes.data.WrittenRecap(
                        "Mostly about the launch with Ana. The beta ships on Friday, and Ana is sending the build to the testers tomorrow.",
                        com.emilioeh.voicenotes.data.DayRecap.stamp(c.store, listOf(rec.id)),
                        System.currentTimeMillis(), "seeded",
                    ),
                )
            }
            compose.mainClock.advanceTimeBy(1_000)
            s.onActivity { a -> androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].navigate(com.emilioeh.voicenotes.ui.Screen.Recap()) }
            for (i in 0 until 120) {
                if (compose.onAllNodesWithTag("recap-short-text").fetchSemanticsNodes().isNotEmpty()) break
                Thread.sleep(50)
                compose.mainClock.advanceTimeBy(100)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onRoot().captureRoboImage("$OUT/$name.png")
            compose.onNodeWithTag("page-title").assertTextEquals("Today")
            compose.onNodeWithTag("recap-short-text").assertExists()
            compose.onAllNodesWithText("Launch sync with Ana").onFirst().assertExists()
            compose.onNodeWithText("What you learned").assertExists()
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun recapCoverLight() = recapScreen("recap-cover-light")
    @Test @Config(qualifiers = "$COVER-night") fun recapCoverDark() = recapScreen("recap-cover-dark")
    @Test @Config(qualifiers = "$UNFOLDED-notnight") fun recapUnfoldedLight() = recapScreen("recap-unfolded-light")

    /**
     * The Links page (connections), opened from the bar. With [linked], both models count as
     * downloaded and one made-up link between a meeting and a reading is shown; without, the page asks
     * for the two models.
     */
    private fun linksScreen(name: String, linked: Boolean) {
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { s ->
            compose.mainClock.advanceTimeBy(500)
            s.onActivity { a ->
                val vm = androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java]
                val c = vm.core
                val rec = seedMeeting(c)
                c.reads.reads.value.forEach { c.reads.delete(it.id) }
                val read = kotlinx.coroutines.runBlocking {
                    c.reads.addText(
                        "Cities that grow one street at a time adapt better than cities built from one grand plan. " +
                            "Each small change shows what people actually use.",
                        "How towns grow",
                    )
                }
                // Files stay between tests here, so set the models up (or take two away) each time. The checker
                // model is also the notes model other tests use, so it's only ever added.
                val cat = com.emilioeh.voicenotes.models.ModelCatalog
                for (id in listOf(cat.LINKS_LLM_ID, cat.LINKS_EMBED_ID, cat.LINKS_JUDGE_ID, cat.LINKS_WRITER_ID)) {
                    val f = c.models.file(c.models.byId(id)!!)
                    if (linked) { if (!f.exists()) f.apply { parentFile?.mkdirs(); writeText("test") } }
                    else if (id != cat.LINKS_JUDGE_ID && id != cat.LINKS_WRITER_ID) f.delete()
                }
                c.models.rescan()
                if (!linked) java.io.File(c.filesDir, "connections/links.json").delete()
                c.connections.reload()
                if (linked) {
                    val dir = java.io.File(c.filesDir, "connections").apply { mkdirs() }
                    fun point(src: String, t: String, q: String, at: Long, b: Int) =
                        org.json.JSONObject().put("s", src).put("t", t).put("q", q).put("at", at).put("b", b)
                    val link = org.json.JSONObject()
                        .put("a", point("rec:${rec.id}", "Ship a small beta first and learn from the testers.", "I think we can ship the beta on Friday.", 4_000L, -1))
                        .put("b", point("read:${read.id}", "Towns that grow in small steps adapt better than planned ones.", "Each small change shows what people actually use.", -1L, 0))
                        .put("tag", "small steps beat big plans").put("tagB", "learning by small changes").put("score", 0.61)
                        .put("why", "The team learns from a small beta each week, and a town learns from each new street what people use.")
                    java.io.File(dir, "links.json").writeText(
                        org.json.JSONObject().put("v", com.emilioeh.voicenotes.data.Connections.VERSION).put("madeAt", System.currentTimeMillis())
                            .put("links", org.json.JSONArray().put(link))
                            .put("maybe", org.json.JSONArray().put(org.json.JSONObject(link.toString()).put("a", link.getJSONObject("b")).put("b", link.getJSONObject("a")).put("tag", "trying it out before deciding").put("score", 3.4)))
                            .put("funnel", org.json.JSONObject().put("ideas", 12).put("pairs", 6).put("checked", 6).put("passed", 1).put("maybe", 1).put("unread", 0))
                            .toString(),
                    )
                    c.connections.reload()
                }
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag("tab-links").performClick()
            val want = if (linked) "link-card" else "links-models"
            for (i in 0 until 120) {
                if (compose.onAllNodesWithTag(want).fetchSemanticsNodes().isNotEmpty()) break
                Thread.sleep(50)
                compose.mainClock.advanceTimeBy(100)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onRoot().captureRoboImage("$OUT/$name.png")
            compose.onNodeWithTag(want).assertExists()
            if (linked) {
                compose.onNodeWithText("Both about: small steps beat big plans").assertExists()
                compose.onAllNodesWithTag("link-why").onFirst().assertExists()
                compose.onAllNodesWithTag("link-keep").onFirst().assertExists()
                compose.onNodeWithText("Last look: 12 ideas, 6 possible insights. The checker read them: 1 passed, 1 close call.").assertExists()
                compose.onNodeWithTag("links-find").assertExists()
            } else {
                compose.onNodeWithTag("links-get").assertExists()
            }
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun linksCoverLight() = linksScreen("links-cover-light", linked = true)
    @Test @Config(qualifiers = "$COVER-night") fun linksCoverDark() = linksScreen("links-cover-dark", linked = true)
    @Test @Config(qualifiers = "$UNFOLDED-notnight") fun linksUnfoldedLight() = linksScreen("links-unfolded-light", linked = true)
    @Test @Config(qualifiers = "$COVER-notnight") fun linksModelsCoverLight() = linksScreen("links-models-cover-light", linked = false)

    @Test @Config(qualifiers = "$COVER-notnight") fun noteCoverLight() {
        val rec = seedMeeting(app)
        screen(
            "note-cover-light",
            Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_RECORDING)
                .putExtra(MainActivity.EXTRA_RECORDING_ID, rec.id),
        )
    }
}

/**
 * The recorder pictures, in a class of their own: the recorder's endless animations left the next
 * picture in the same class (the to-dos page) stale on the build server.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class RecorderScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
        compose.mainClock.autoAdvance = false
        forgetOldApp()
    }

    /**
     * The recorder with live text: made-up words and state put straight on screen (no mic, no
     * models). Finished lines with speakers, an underlined word, to-do and decision tags, a mark
     * with a note, the draft after them and the line being heard.
     */
    private fun recorderScreen(name: String) {
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { sc ->
            compose.mainClock.advanceTimeBy(500)
            com.emilioeh.voicenotes.work.RecordingService.show(
                RecorderUiState(
                    recordingId = "live-test", elapsedMs = 751_000, level = 0.35f,
                    bookmarks = listOf(724_000L),
                    mic = com.emilioeh.voicenotes.audio.EarbudsMic.PHONE,
                ),
            )
            val todo = com.emilioeh.voicenotes.data.LiveTags.Tag.TODO
            val decision = com.emilioeh.voicenotes.data.LiveTags.Tag.DECISION
            com.emilioeh.voicenotes.work.LiveSession.show(
                com.emilioeh.voicenotes.work.LiveState(
                    recordingId = "live-test", words = true, pieces = true,
                    lines = listOf(
                        com.emilioeh.voicenotes.work.LiveLine(690_000, 700_000, "I think the Hartley space works best since it's closer for everyone.", 0, decision, listOf(12..18)),
                        com.emilioeh.voicenotes.work.LiveLine(701_000, 712_000, "Sounds good. I'll send the contract to Dana tomorrow morning.", 1, todo),
                        com.emilioeh.voicenotes.work.LiveLine(728_000, 750_000, "Can we also check whether catering fits in the budget and whether the stage screens still need", 1, draft = true),
                    ),
                    current = "and whether the stage screens still need",
                    tail = "a",
                    lastWordAtMs = 750_000, doneMs = 712_000, voices = 2,
                ),
            )
            sc.onActivity { a ->
                val vm = androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java]
                vm.navigate(com.emilioeh.voicenotes.ui.Screen.Recorder)
            }
            compose.mainClock.advanceTimeBy(6_000)
            compose.onRoot().captureRoboImage("$OUT/$name.png")
            compose.onNodeWithTag("record-stop").assertExists()
            compose.onNodeWithTag("record-pause").assertExists()
            compose.onNodeWithTag("record-mark").assertExists()
            compose.onNodeWithTag("record-mic").assertExists()
            compose.onNodeWithTag("record-time", useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("live-now").assertExists()
            compose.onAllNodesWithTag("tag-todo").onFirst().assertExists()
            // Leave the recorder (its animations run forever) before the next picture starts.
            sc.onActivity { a ->
                androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].back()
            }
            com.emilioeh.voicenotes.work.RecordingService.show(RecorderUiState())
            com.emilioeh.voicenotes.work.LiveSession.show(com.emilioeh.voicenotes.work.LiveState())
            compose.mainClock.advanceTimeBy(1_000)
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun recorderCoverLight() = recorderScreen("recorder-cover-light")
    @Test @Config(qualifiers = "$COVER-night") fun recorderCoverDark() = recorderScreen("recorder-cover-dark")
    @Test @Config(qualifiers = "$UNFOLDED-notnight") fun recorderUnfoldedLight() = recorderScreen("recorder-unfolded-light")
    @Test @Config(qualifiers = "$UNFOLDED-night") fun recorderUnfoldedDark() = recorderScreen("recorder-unfolded-dark")
}

/** The Record widget at 1x1 and 2x1, idle and recording, drawn the way the launcher would. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class WidgetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()

    private fun widgets(name: String, dark: Boolean) {
        seedMeeting(app)
        val idle = RecorderUiState()
        val recording = RecorderUiState(recordingId = "x", elapsedMs = 42_000)
        compose.setContent {
            Column(
                Modifier.background(if (dark) Color(0xFF141418) else Color(0xFF78A0D2)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                for (s in listOf(idle, recording)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Widget(250, 80) { RecordWidget.wideViews(it, s) }
                        Widget(72, 72) { RecordWidget.smallViews(it, s) }
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("$OUT/$name.png")
    }

    @Composable private fun Widget(w: Int, h: Int, make: (Context) -> RemoteViews) {
        AndroidView(
            modifier = Modifier.size(w.dp, h.dp),
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    addView(make(ctx).apply(ctx, this), FrameLayout.LayoutParams(-1, -1))
                }
            },
        )
    }

    @Test @Config(qualifiers = "w420dp-notnight") fun widgetsLight() = widgets("widgets-light", dark = false)
    @Test @Config(qualifiers = "w420dp-night") fun widgetsDark() = widgets("widgets-dark", dark = true)
}
