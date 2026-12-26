package com.emilioeh.voicenotes

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.ui.LocalLook
import com.emilioeh.voicenotes.ui.Opening
import com.emilioeh.voicenotes.ui.OpeningFilm
import com.emilioeh.voicenotes.ui.OpeningLayer
import com.emilioeh.voicenotes.ui.PetalMotion
import com.emilioeh.voicenotes.ui.PetalShape
import com.emilioeh.voicenotes.ui.VoiceNotesTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

/** The recording's shape and the opening by themselves. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w480dp-h758dp-notnight")
class ShapeMotionTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() { forgetOldApp() }

    private val colors = listOf(0xFF6B3BFF, 0xFFFF6B4A, 0xFF12C99A, 0xFF2E9BFF, 0xFFFF5FAE).map { Color(it) }

    private fun picture(side: Int, draw: DrawScope.() -> Unit): Bitmap {
        val b = ImageBitmap(side, side)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(b), Size(side.toFloat(), side.toFloat())) { draw() }
        return b.asAndroidBitmap()
    }

    private fun look(m: PetalMotion) = picture(208) { with(m) { draw(colors, Color.Gray) } }

    /** People and work coming and going at any moment, hundreds of times: it always ends as the still shape. */
    @Test fun petalsAlwaysSettle() {
        val r = Random(7)
        repeat(300) { round ->
            var people = List(r.nextInt(0, 8)) { it }
            val m = PetalMotion(people)
            assertTrue(m.resting)
            repeat(r.nextInt(1, 8)) {
                if (r.nextBoolean()) people = List(r.nextInt(0, 8)) { i -> if (r.nextInt(6) == 0) (i + 1) % 5 else i }
                m.show(people, animate = true)
                m.work(r.nextBoolean(), animate = true)
                repeat(r.nextInt(0, 60)) { m.step(r.nextInt(4, 34).toFloat()) }
            }
            m.work(false, animate = true)
            var ms = 0
            while (!m.resting && ms < 8_000) { m.step(16f); ms += 16 }
            assertTrue("round $round never came to rest", m.resting)
            assertEquals("round $round ended different", 0, differ(look(m), look(PetalMotion(people))))
        }
    }

    /** A jump that's cut off still lands. */
    @Test fun finishesTheJump() {
        val m = PetalMotion(listOf(0, 1))
        m.work(true, animate = true)
        repeat(30) { m.step(16f) }
        m.work(false, animate = true)
        m.step(16f)
        assertFalse(m.resting)
        assertTrue("it stopped in the air", differ(look(m), look(PetalMotion(listOf(0, 1)))) > 200)
    }

    @Test fun animationsOffIsStill() {
        val m = PetalMotion(emptyList())
        m.show(listOf(0, 1, 2), animate = false)
        m.work(true, animate = false)
        assertTrue(m.resting)
        assertEquals(0, differ(look(m), look(PetalMotion(listOf(0, 1, 2)))))
    }

    /** The opening's last frame is the app's icon, line for line. */
    @Test fun openingEndsOnTheIcon() {
        val side = 432
        val cream = Color(0xFFFFF8F0)
        val icon = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b)
            c.drawColor(0xFFFFF8F0.toInt())
            ContextCompat.getDrawable(ApplicationProvider.getApplicationContext(), R.drawable.ic_launcher_foreground)!!.apply { setBounds(0, 0, side, side) }.draw(c)
        }
        listOf("long" to OpeningFilm.LONG, "short" to OpeningFilm.SHORT).forEach { (name, film) ->
            val last = picture(side) { drawRect(cream); with(film) { draw(film.end, side / 108f, cream, Color(0xFF1B1530)) } }
            val both = Bitmap.createBitmap(side * 2, side, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(both).apply { drawBitmap(icon, 0f, 0f, null); drawBitmap(last, side.toFloat(), 0f, null) }
            File(PICTURES).mkdirs()
            File(PICTURES, "motion-icon-$name.png").outputStream().use { both.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val off = differ(icon, last, by = 40)
            assertTrue("$name ends $off pixels away from the icon", off < side * side / 400)
        }
    }

    private fun films(name: String, times: List<Int>, wide: Int) {
        var now = 0
        strip(name, times.map { t ->
            while (now < t) { compose.mainClock.advanceTimeBy(10, ignoreFrameDuration = true); now += 10 }
            val f = File("build/frames/$name-$t.png").apply { parentFile?.mkdirs() }
            compose.onRoot().captureRoboImage(f.path)
            t to f
        }, wide)
    }

    private fun opening(name: String, film: OpeningFilm, times: List<Int>) {
        compose.mainClock.autoAdvance = false
        val o = Opening(film)
        compose.setContent { VoiceNotesTheme { Box(Modifier.fillMaxSize().background(LocalLook.current.canvas)) { OpeningLayer(o) } } }
        films(name, times, 240)
        compose.mainClock.advanceTimeBy(5_000)
        assertTrue("the opening never ends", o.over)
    }

    private val long = listOf(0, 200, 560, 700, 900, 1150, 1400, 1700, 1850, 2000, 2200, 2400, 2900)
    @Test fun openingLong() = opening("motion-opening-long-light", OpeningFilm.LONG, long)
    @Test @Config(qualifiers = "w942dp-h711dp-night") fun openingLongDark() = opening("motion-opening-long-open-dark", OpeningFilm.LONG, long)
    @Test @Config(qualifiers = "+night") fun openingShort() = opening("motion-opening-short-dark", OpeningFilm.SHORT, listOf(0, 100, 220, 350, 480, 600, 750, 900, 1100, 1550))

    /** At the size it has in the list: working, then two people found, then done. */
    @Test @Config(qualifiers = "w120dp-h80dp") fun shapeAtWork() {
        var people by mutableStateOf(listOf(0))
        var working by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            VoiceNotesTheme {
                Row(Modifier.fillMaxSize().background(LocalLook.current.canvas).padding(12.dp).testTag("row"), Arrangement.spacedBy(16.dp)) {
                    PetalShape(people, LocalLook.current.speakers, Color.Gray, 40.dp, working = working)
                    PetalShape(people, LocalLook.current.speakers, Color.Gray, 40.dp, working = working, trail = true)
                }
            }
        }
        compose.onNodeWithTag("row").assertExists()
        films("motion-shape-jump", listOf(0, 100, 200, 300, 450, 600, 750, 900, 1000), 240)
        people = listOf(0, 1, 2)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        working = false
        films("motion-shape-voices", listOf(0, 100, 200, 300, 400, 550, 700, 900, 1200, 1800), 240)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }
}
