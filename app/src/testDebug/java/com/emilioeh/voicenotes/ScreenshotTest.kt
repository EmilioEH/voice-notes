package com.emilioeh.voicenotes

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val OUT = "build/outputs/roborazzi"
private const val COVER = "w390dp-h860dp"
private const val UNFOLDED = "w820dp-h900dp"

/**
 * Fast checks that run on the build server in a few minutes, without an emulator: they draw the
 * main screens and the widget so a broken layout shows up on every push. The full emulator run
 * (androidTest/e2e) still runs once before each test build.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class ScreenshotTest {

    private val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
        app.store.recordings.value.forEach { app.store.delete(it.id) }
    }

    private fun seedMeeting(): Recording {
        val store = app.store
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

    private fun screen(name: String, qualifiers: String, dark: Boolean, intent: Intent? = null) {
        RuntimeEnvironment.setQualifiers("$qualifiers-${if (dark) "night" else "notnight"}")
        val i = intent ?: Intent(app, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(i).use {
            ShadowLooper.idleMainLooper()
            Thread.sleep(300)
            ShadowLooper.idleMainLooper()
            captureScreenRoboImage("$OUT/$name.png")
        }
    }

    @Test fun home() {
        seedMeeting()
        screen("home-cover-light", COVER, dark = false)
        screen("home-cover-dark", COVER, dark = true)
        screen("home-unfolded-light", UNFOLDED, dark = false)
    }

    @Test fun note() {
        val rec = seedMeeting()
        val open = Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_RECORDING)
            .putExtra(MainActivity.EXTRA_RECORDING_ID, rec.id)
        screen("note-cover-light", COVER, dark = false, intent = open)
    }

    /** The Record widget at 1x1 and 2x1, idle and recording, light and dark. */
    @Test fun widget() {
        seedMeeting()
        val idle = RecorderUiState()
        val recording = RecorderUiState(recordingId = "x", elapsedMs = 42_000)
        for (dark in listOf(false, true)) {
            val t = if (dark) "dark" else "light"
            val cfg = Configuration(app.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            }
            val c: Context = app.createConfigurationContext(cfg)
            for ((state, s) in listOf("idle" to idle, "recording" to recording)) {
                draw(c, RecordWidget.wideViews(c, s), 250, 80, "widget-wide-$state-$t", dark)
                draw(c, RecordWidget.smallViews(c, s), 72, 72, "widget-small-$state-$t", dark)
            }
        }
    }

    private fun draw(c: Context, rv: android.widget.RemoteViews, wDp: Int, hDp: Int, name: String, dark: Boolean) {
        val d = c.resources.displayMetrics.density
        val frame = FrameLayout(c).apply {
            setBackgroundColor(if (dark) Color.rgb(20, 20, 24) else Color.rgb(120, 160, 210))
            val pad = (16 * d).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val v: View = rv.apply(c, frame)
        frame.addView(v, FrameLayout.LayoutParams((wDp * d).toInt(), (hDp * d).toInt()))
        val w = ((wDp + 32) * d).toInt()
        val h = ((hDp + 32) * d).toInt()
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, w, h)
        frame.captureRoboImage("$OUT/$name.png")
    }
}
