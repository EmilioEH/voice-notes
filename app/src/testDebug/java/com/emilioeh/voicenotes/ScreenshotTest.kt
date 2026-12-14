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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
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
    store.saveOutput(rec.id, OutputType.SUMMARY, "Ana and the team planned the launch. The beta ships on Friday.")
    store.saveOutput(rec.id, OutputType.TODOS, "- [ ] Send the beta build to the testers (Ana, by: tomorrow)")
    return store.get(rec.id)!!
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

    /** Work › Clients with a recording and a page in Clients, and a meeting on home. Returns Clients' id. */
    private fun seedFolders(): String {
        seedMeeting(app)
        app.folders.folders.value.forEach { app.folders.delete(it.id) }
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
        val work = app.folders.create("Work")
        app.folders.create("Ideas")
        val clients = app.folders.create("Clients", work.id)
        val client = app.store.create("Call with Northwind", "recorded", "wav")
        app.store.save(client.copy(durationMs = 95_000L))
        app.store.setFolder(listOf(client.id), clients.id)
        val read = kotlinx.coroutines.runBlocking { app.reads.addText("Pricing notes for Northwind. They want the yearly plan.", "Northwind pricing notes") }
        app.reads.setFolder(read.id, clients.id)
        return clients.id
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun foldersHomeCoverLight() {
        seedFolders()
        check(app.folders.folders.value.size == 3) { "folders after seeding: ${app.folders.folders.value}" }
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { s ->
            compose.mainClock.advanceTimeBy(1_500)
            s.onActivity { a ->
                val vm = androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java]
                error("FOLDERS-DEBUG same=${app === vm.core} app=${System.identityHashCode(app)} vmcore=${System.identityHashCode(vm.core)} folders=${vm.core.folders.folders.value.map { it.name }} reads=${vm.core.reads.reads.value.map { it.title + "@" + it.folderId }} stack=${vm.stack.value}")
            }
            compose.onRoot().captureRoboImage("$OUT/folders-home-cover-light.png")
            compose.onNodeWithText("Work").assertExists()
        }
    }

    @Test @Config(qualifiers = "$COVER-night") fun foldersInsideCoverDark() {
        val clients = seedFolders()
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { s ->
            s.onActivity { a -> androidx.lifecycle.ViewModelProvider(a)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openFolder(clients) }
            compose.mainClock.advanceTimeBy(1_500)
            compose.onRoot().captureRoboImage("$OUT/folders-inside-cover-dark.png")
        }
    }

    @Test @Config(qualifiers = "$COVER-notnight") fun noteCoverLight() {
        val rec = seedMeeting(app)
        screen(
            "note-cover-light",
            Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_RECORDING)
                .putExtra(MainActivity.EXTRA_RECORDING_ID, rec.id),
        )
    }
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
