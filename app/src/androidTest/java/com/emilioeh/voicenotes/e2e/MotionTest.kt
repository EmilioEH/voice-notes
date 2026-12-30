package com.emilioeh.voicenotes.e2e

import android.content.Intent
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.device
import com.emilioeh.voicenotes.e2e.E2e.shell
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** The other flows run with the phone's animations off. This one has them on: the opening, the moves, and rest after them. */
@RunWith(AndroidJUnit4::class)
class MotionTest {
    @Before fun on() {
        shell("settings put global animator_duration_scale 1")
        shell("cmd uimode night no")
        E2e.grant(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS)
        E2e.clearAll()
        repeat(3) { E2e.seedMeeting(if (it == 0) E2e.MEETING_TITLE else "Bench meeting $it", ageMs = it * 86_400_000L) }
    }

    @After fun off() { shell("settings put global animator_duration_scale 0") }

    private fun frames(): Int = Regex("Total frames rendered: (\\d+)").find(shell("dumpsys gfxinfo ${E2e.PKG}"))!!.groupValues[1].toInt()

    /** Frames drawn in five quiet seconds. */
    private fun atRest(): Int { val a = frames(); Thread.sleep(5_000); return frames() - a }

    @Test fun t01_movesOn_opensAndComesToRest() {
        val start = Intent(E2e.instr.targetContext, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // The slow emulator may still have its own "isn't responding" box up.
        repeat(5) { if (E2e.dismissSystemNotResponding()) Thread.sleep(2_000) }
        E2e.instr.targetContext.startActivity(start)
        repeat(4) { device.takeScreenshot(java.io.File(E2e.shotsDir, "motion-opening-$it.png")); Thread.sleep(250) }
        E2e.waitFor(90_000, "Today") { E2e.dismissSystemNotResponding(); device.hasObject(By.text("To-dos")) }
        Thread.sleep(4_000)
        E2e.shot("motion-today")
        val still = atRest()
        E2e.log("frames at rest on Today: $still")

        device.findObject(By.text("To-dos")).click()
        assertNotNull(device.wait(Until.findObject(By.text(E2e.TODO_1)), 10_000))
        E2e.shot("motion-todos")
        device.pressBack()
        assertNotNull(device.wait(Until.findObject(By.text("Library")), 10_000))

        // Quick taps all over the bar, the cards and Back, without waiting for anything to finish.
        val r = Random(3)
        val bar = listOf("Today", "Library", "Insights").map { t -> device.wait(Until.findObject(By.text(t)), 10_000).visibleBounds }
        val w = device.displayWidth
        val h = device.displayHeight
        // Don't let the test tool wait for the screen to go quiet before each tap.
        val tool = Configurator.getInstance()
        val patient = tool.waitForIdleTimeout
        tool.waitForIdleTimeout = 0
        var steps = 0
        val until = System.currentTimeMillis() + 90_000
        while (steps < 150 && System.currentTimeMillis() < until) {
            steps++
            when (r.nextInt(5)) {
                0, 1 -> bar[r.nextInt(3)].let { b: Rect -> device.click(b.centerX(), b.centerY()) }
                2 -> device.click(w / 2, (h * (0.45f + 0.3f * r.nextFloat())).toInt()) // a card or a row
                else -> if (app.packageName == device.currentPackageName) device.findObject(By.desc("Back"))?.click()
            }
            Thread.sleep(r.nextLong(0, 160))
        }
        tool.waitForIdleTimeout = patient
        E2e.log("$steps quick steps")
        // Back to Today from wherever that ended.
        repeat(8) {
            if (device.findObject(By.text("Library")) == null || device.findObject(By.desc("Back")) != null) { device.pressBack(); Thread.sleep(500) }
        }
        if (device.currentPackageName != app.packageName) E2e.instr.targetContext.startActivity(start)
        device.wait(Until.findObject(By.text("Today")), 10_000)!!.click()
        assertNotNull("Today didn't come back", device.wait(Until.findObject(By.text("To-dos")), 10_000))
        Thread.sleep(3_000)
        E2e.shot("motion-after-taps")
        val after = atRest()
        E2e.log("frames at rest after the taps: $after")
        assertTrue("Today keeps drawing at rest: $still frames before, $after after, in 5 seconds", still < 30 && after < 30)
    }
}
