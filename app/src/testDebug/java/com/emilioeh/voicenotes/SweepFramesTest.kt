package com.emilioeh.voicenotes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emilioeh.voicenotes.ui.SweepText
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The live words sweeping in, frame by frame, with made-up words at a real recording's timing
 * (when each word first showed, and when it settled). One "finish" grows into "finished".
 * The frames go to build/outputs/roborazzi as sweep-<ms>.png to be looked at side by side.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h860dp")
class SweepFramesTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() { forgetOldApp() }

    // Made-up words; shown at (s), settled at (s): the timing from the design demo.
    private val words = listOf(
        Triple("Okay", 2.35, 2.5), Triple("so", 2.78, 2.83), Triple("a", 2.83, 3.0), Triple("plan", 3.2, 3.8),
        Triple("to", 3.88, 3.9), Triple("move", 4.08, 4.13), Triple("all", 4.13, 4.4), Triple("of", 4.55, 4.6),
        Triple("the", 4.8, 5.5), Triple("big", 5.65, 5.7), Triple("box", 5.98, 6.03), Triple("and", 6.03, 6.3),
        Triple("finished", 6.45, 7.1), Triple("the", 7.25, 7.8), Triple("furniture", 8.05, 8.2), Triple("by", 8.35, 8.7),
        Triple("noon", 8.85, 10.6),
    )

    /** What the screen is handed at [t] seconds: the settled words, and the newest one if it hasn't settled. */
    private fun at(t: Double): Pair<String, String> {
        val shown = words.filter { it.second <= t }.map { w ->
            if (w.first == "finished" && t < 6.75) "finish" else w.first
        }
        if (shown.isEmpty()) return "" to ""
        val last = words.filter { it.second <= t }.last()
        return if (t < last.third) shown.dropLast(1).joinToString(" ") to shown.last() else shown.joinToString(" ") to ""
    }

    @Test fun sweepFrames() {
        var state by mutableStateOf("" to "")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.width(390.dp).background(Color(0xFFFFF8F0)).padding(16.dp).testTag("sweep")) {
                SweepText(
                    text = state.first, tail = state.second, unsure = emptyList(),
                    style = TextStyle(fontSize = 20.sp, lineHeight = 30.sp),
                    ink = Color(0xFF1B1530), faded = Color(0xFF6E6680).copy(alpha = 0.75f), underline = Color(0xFF6B3BFF),
                    animateFirst = true,
                )
            }
        }
        val shots = ((2300..3700 step 50) + (6350..7400 step 50) + (8800..9300 step 100)).toSet()
        var t = 2_200
        var lastUpdate = -1
        while (t <= 9_300) {
            // The live model hands over new words every 0.16 s.
            val tick = t / 160
            if (tick != lastUpdate) {
                lastUpdate = tick
                state = at(t / 1000.0)
                // Hand the change to the screen now, not at the next picture.
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            }
            compose.mainClock.advanceTimeBy(10)
            t += 10
            if (t in shots) compose.onNodeWithTag("sweep").captureRoboImage("build/outputs/roborazzi/sweep-%05d.png".format(t))
        }
    }
}
