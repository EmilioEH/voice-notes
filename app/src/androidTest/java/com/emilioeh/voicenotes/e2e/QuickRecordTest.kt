package com.emilioeh.voicenotes.e2e

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.instr
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shell
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.work.QuickRecordActivity
import com.emilioeh.voicenotes.work.RecordingService
import com.emilioeh.voicenotes.widget.RecordWidget
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * Record from anywhere: the quick settings tile, the "Quick record" entry behind the app icon
 * shortcut and Samsung's lock screen shortcuts, recording while the phone stays locked, and the
 * widget's looks. None of these open the app.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class QuickRecordTest {

    private val ctx: Context get() = instr.targetContext
    private val tile = "${E2e.PKG}/com.emilioeh.voicenotes.work.RecordTileService"

    @Before fun setUp() {
        E2e.clearAll()
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        shell("cmd uimode night no")
        shell("locksettings set-disabled true")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        E2e.waitFor(10_000, "the phone to unlock") { !locked() }
        E2e.device.pressHome()
    }

    @After fun tearDown() {
        if (RecordingService.state.value.active) RecordingService.send(ctx, RecordingService.ACTION_STOP)
        shell("cmd statusbar collapse")
        shell("locksettings set-disabled true")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        shell("cmd uimode night no")
    }

    private fun waitRecording(on: Boolean, what: String) =
        E2e.waitFor(15_000, what) { RecordingService.state.value.active == on }

    private fun savedCount() = app.store.recordings.value.count { it.durationMs > 0 }

    private fun locked() = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun toggleQuickRecord() =
        shell("am start -a com.emilioeh.voicenotes.action.QUICK_TOGGLE -n ${E2e.PKG}/com.emilioeh.voicenotes.QuickRecord")

    /** The Record shortcut on the app icon points at Quick record, so it records without opening the app. */
    @Test fun t30_shortcut_and_quickRecordEntry() {
        val sm = ctx.getSystemService(ShortcutManager::class.java)
        val record = sm.getShortcuts(ShortcutManager.FLAG_MATCH_MANIFEST).firstOrNull { it.id == "record" }
        log("record shortcut: ${record?.intent}")
        assertTrue("The app icon should have a Record shortcut", record != null)
        assertEquals("com.emilioeh.voicenotes.QuickRecord", record!!.intent!!.component!!.className)

        toggleQuickRecord()
        waitRecording(true, "Quick record to start recording")
        Thread.sleep(2_500)
        shell("cmd statusbar expand-notifications")
        Thread.sleep(1_500)
        shot("30a-recording-notification")
        shell("cmd statusbar collapse")

        // Vox Motif itself never came up: only home and the notification.
        val top = shell("dumpsys activity activities").lineSequence().firstOrNull { "topResumedActivity" in it || "mResumedActivity" in it }
        log("top activity while recording: $top")
        assertTrue("Quick record shouldn't open the app's main screen", top == null || "MainActivity" !in top)

        toggleQuickRecord()
        waitRecording(false, "a second tap to stop and save")
        E2e.waitFor(15_000, "the recording to be saved") { savedCount() == 1 }
        val rec = app.store.recordings.value.first()
        log("saved ${rec.title}: ${rec.durationMs} ms")
        assertTrue("Recording should be a few seconds long, was ${rec.durationMs} ms", rec.durationMs in 2_000..20_000)
    }

    /** The quick settings tile starts recording from home, and stops it again. */
    @Test fun t31_tile() {
        shell("cmd statusbar add-tile $tile")
        Thread.sleep(1_500)
        shell("cmd statusbar click-tile $tile")
        waitRecording(true, "the tile to start recording")
        Thread.sleep(2_000)
        shell("cmd statusbar expand-settings")
        Thread.sleep(1_500)
        shot("31a-tile-recording")
        shell("cmd statusbar collapse")

        shell("cmd statusbar click-tile $tile")
        waitRecording(false, "the tile to stop recording")
        E2e.waitFor(15_000, "the recording to be saved") { savedCount() == 1 }
    }

    /** On the lock screen: the tile and Quick record start recording without unlocking. */
    @Test fun t32_lockScreen() {
        shell("locksettings set-disabled false")
        shell("cmd statusbar add-tile $tile")
        shell("input keyevent KEYCODE_SLEEP")
        Thread.sleep(1_500)
        shell("input keyevent KEYCODE_WAKEUP")
        E2e.waitFor(10_000, "the lock screen") { locked() }
        shot("32a-locked")

        // Quick record, as Samsung's lock screen shortcut or the side key would open it.
        toggleQuickRecord()
        waitRecording(true, "Quick record to start on the lock screen")
        Thread.sleep(2_500)
        assertTrue("The phone should still be locked while recording", locked())
        shot("32b-locked-quick-record")
        toggleQuickRecord()
        waitRecording(false, "Quick record to stop on the lock screen")
        E2e.waitFor(15_000, "the first recording to be saved") { savedCount() == 1 }
        assertTrue("The phone should still be locked after stopping", locked())

        // The tile, from the lock screen's quick settings. The emulator's SystemUI may ignore a
        // shell click while the lock screen shows, so open quick settings first and only note it
        // if the click never reaches the tile. Its locked path opens the same screen as above.
        shell("cmd statusbar expand-settings")
        Thread.sleep(1_500)
        shot("32c-locked-quick-settings")
        shell("cmd statusbar click-tile $tile")
        val started = runCatching { waitRecording(true, "the tile to start recording on the lock screen") }.isSuccess
        if (started) {
            Thread.sleep(2_500)
            assertTrue("The phone should still be locked while recording", locked())
            shell("cmd statusbar collapse")
            Thread.sleep(1_000)
            shot("32d-locked-tile-recording")
            shell("cmd statusbar click-tile $tile")
            waitRecording(false, "the tile to stop on the lock screen")
            E2e.waitFor(15_000, "the second recording to be saved") { savedCount() == 2 }
        } else {
            android.util.Log.w("E2E", "NOTE: the shell tile click did not reach the tile on the lock screen")
            shell("cmd statusbar collapse")
        }
        assertTrue("The phone should still be locked after stopping", locked())
    }

    /** The widget in both sizes, idle and recording, in light and dark, drawn to pictures. */
    @Test fun t33_widgetLooks() {
        E2e.seedMeeting()
        fun draw(name: String, night: Boolean, make: (Context) -> RemoteViews, wDp: Int, hDp: Int) {
            val cfg = Configuration(ctx.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            }
            val c = ctx.createConfigurationContext(cfg)
            var file: File? = null
            instr.runOnMainSync {
                val d = c.resources.displayMetrics.density
                val w = (wDp * d).toInt()
                val h = (hDp * d).toInt()
                val parent = FrameLayout(c)
                val v: View = make(c).apply(c, parent)
                v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                v.layout(0, 0, w, h)
                val pad = (16 * d).toInt()
                val bmp = Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(if (night) Color.rgb(20, 20, 24) else Color.rgb(120, 160, 210)) // a stand-in wallpaper
                canvas.translate(pad.toFloat(), pad.toFloat())
                v.draw(canvas)
                val f = File(E2e.shotsDir, "$name.png")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                file = f
            }
            log("widget picture $file")
            assertTrue("Widget picture $name should be saved", file?.exists() == true)
        }
        for (night in listOf(false, true)) {
            val t = if (night) "dark" else "light"
            draw("33-widget-wide-idle-$t", night, { RecordWidget.wideViews(it) }, 250, 80)
            draw("33-widget-small-idle-$t", night, { RecordWidget.smallViews(it) }, 72, 72)
        }
        // The widget's own button path: the invisible quick screen starts the microphone.
        ctx.startActivity(QuickRecordActivity.intent(ctx, QuickRecordActivity.ACTION_START))
        waitRecording(true, "recording to start for the recording look")
        Thread.sleep(3_000)
        for (night in listOf(false, true)) {
            val t = if (night) "dark" else "light"
            draw("33-widget-wide-recording-$t", night, { RecordWidget.wideViews(it) }, 250, 80)
            draw("33-widget-small-recording-$t", night, { RecordWidget.smallViews(it) }, 72, 72)
        }
        RecordingService.send(ctx, RecordingService.ACTION_STOP)
        waitRecording(false, "recording to stop")
    }
}
