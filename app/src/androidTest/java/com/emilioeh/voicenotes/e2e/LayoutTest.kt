package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.MEETING_TITLE
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shell
import com.emilioeh.voicenotes.e2e.E2e.shot
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screens Emilio marked up (Dec 13): home's + next to Record, the note's Advanced in the
 * three-dot menu, and the recorder's controls fully on screen. Light and dark, folded (with big
 * text and display size, like his phone) and unfolded. Takes a screenshot of each.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LayoutTest {

    @get:Rule val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    private data class Variant(val name: String, val dark: Boolean, val size: String?, val density: Int?, val font: Float)

    private val variants = listOf(
        Variant("light-folded", dark = false, size = null, density = null, font = 1f),
        Variant("dark-folded", dark = true, size = null, density = null, font = 1f),
        Variant("dark-folded-bigtext", dark = true, size = "1080x1900", density = null, font = 1.3f),
        Variant("light-unfolded", dark = false, size = "1812x2176", density = null, font = 1f),
        Variant("dark-unfolded", dark = true, size = "1812x2176", density = null, font = 1f),
    )

    @Before fun setUp() = reset()

    @After fun tearDown() {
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
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    private fun waitText(text: String, timeoutMs: Long = 20_000) {
        log("step: wait for '$text'")
        compose.waitUntil(timeoutMs) { seen(text) }
    }

    /** The list scrolls up past the Record pill; on a tall screen the row can sit under it until then. */
    private fun openMeeting() {
        log("step: open meeting")
        val row = hasText(MEETING_TITLE) and hasText(" · 0:", substring = true)
        // Big text pushes the row below the screen, and it can sit under the Record pill: scroll until it's clear.
        repeat(6) {
            val pill = runCatching { bounds("Record") }.getOrNull()
            val r = compose.onAllNodes(row).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            if (r != null && (pill == null || r.bottom < pill.top)) {
                compose.onNode(row).performClick()
                return
            }
            scrollDown()
        }
        compose.onNode(row).performClick()
    }

    private fun bounds(text: String): Rect = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    @Test fun t10_markedUpScreens() {
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val problems = mutableListOf<String>()
        for (v in variants) {
            runCatching { check(v, problems) }.onFailure {
                problems += "${v.name}: ${it.javaClass.simpleName}: ${it.message?.take(200)}"
                runCatching { shot("zz-failed-${v.name}") }
            }
            runCatching { scenario?.close() }
            reset()
            Thread.sleep(1_500)
        }
        log("layout problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /** Screenshots of the other screens, scrolled top and bottom, to look for the same kinds of problems. */
    @Test fun t11_otherScreens() {
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val problems = mutableListOf<String>()
        for (v in variants.filter { it.name != "dark-folded" }) {
            runCatching { tour(v) }.onFailure {
                problems += "${v.name}: ${it.javaClass.simpleName}: ${it.message?.take(200)}"
                runCatching { shot("zz-failed-${v.name}") }
            }
            runCatching { scenario?.close() }
            reset()
            Thread.sleep(1_500)
        }
        log("tour problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    private fun scrollDown() {
        val d = E2e.device
        d.swipe(d.displayWidth / 2, (d.displayHeight * 0.8).toInt(), d.displayWidth / 2, (d.displayHeight * 0.2).toInt(), 20)
        Thread.sleep(800)
        compose.waitForIdle()
    }

    private fun setUpVariant(v: Variant) {
        E2e.clearAll()
        E2e.seedMeeting()
        if (v.dark) shell("cmd uimode night yes")
        v.size?.let { shell("wm size $it") }
        v.density?.let { shell("wm density $it") }
        if (v.font != 1f) shell("settings put system font_scale ${v.font}")
        Thread.sleep(2_000)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        E2e.dismissSystemNotResponding()
        compose.waitForIdle()
        waitText("Voice Notes")
    }

    private fun tour(v: Variant) {
        setUpVariant(v)
        val n = v.name
        scrollDown(); shot("11-$n-a-home-bottom")
        // Note, scrolled to the end.
        runCatching {
            openMeeting()
            waitText("Summary")
            repeat(4) { scrollDown() }
            shot("11-$n-b-note-bottom")
            E2e.device.pressBack()
            waitText("Voice Notes")
        }
        // Still to do.
        runCatching {
            compose.onNodeWithText("See all").performClick()
            Thread.sleep(1_000); compose.waitForIdle()
            shot("11-$n-c-still-to-do")
            E2e.device.pressBack()
            waitText("Voice Notes")
        }
        // Models and settings, each tab, top and bottom.
        compose.onNodeWithContentDescription("Models and settings").performClick()
        waitText("Speech")
        for ((i, tab) in listOf("Speech", "Summaries", "Settings").withIndex()) {
            compose.onNodeWithText(tab).performClick()
            Thread.sleep(800); compose.waitForIdle()
            shot("11-$n-d$i-models-$tab-top")
            repeat(3) { scrollDown() }
            shot("11-$n-d$i-models-$tab-bottom")
        }
        runCatching {
            compose.onNodeWithText("Transcript runs").performClick()
            Thread.sleep(1_000); compose.waitForIdle()
            shot("11-$n-e-runs")
            E2e.device.pressBack()
        }
        E2e.device.pressBack()
        waitText("Voice Notes")
        // Storage and BOYA Notra, from the home menu.
        runCatching {
            compose.onNodeWithContentDescription("More options").performClick()
            waitText("Storage and BOYA Notra")
            shot("11-$n-f-home-menu")
            compose.onNodeWithText("Storage and BOYA Notra").performClick()
            Thread.sleep(1_000); compose.waitForIdle()
            shot("11-$n-g-storage")
            scrollDown(); shot("11-$n-g-storage-bottom")
        }
    }

    private fun check(v: Variant, problems: MutableList<String>) {
        E2e.clearAll()
        E2e.seedMeeting()
        if (v.dark) shell("cmd uimode night yes")
        v.size?.let { shell("wm size $it") }
        v.density?.let { shell("wm density $it") }
        if (v.font != 1f) shell("settings put system font_scale ${v.font}")
        Thread.sleep(2_000)

        scenario = ActivityScenario.launch(E2e.openIntent(null))
        E2e.dismissSystemNotResponding()
        compose.waitForIdle()
        waitText("Voice Notes")

        // Home: one Import audio, the + down by the Record pill, nothing in the top bar.
        val rootH = compose.onRoot().fetchSemanticsNode().size.height
        val imports = compose.onAllNodesWithContentDescription("Import audio").fetchSemanticsNodes()
        if (imports.size != 1) problems += "${v.name}: ${imports.size} Import audio buttons on home"
        imports.firstOrNull()?.let { plus ->
            val rec = bounds("Record")
            val b = plus.boundsInRoot
            if (b.top < rootH / 2f) problems += "${v.name}: + is not at the bottom (top ${b.top} of $rootH)"
            if (kotlin.math.abs(b.center.y - rec.center.y) > 40f) problems += "${v.name}: + not level with Record"
        }
        shot("10-${v.name}-a-home")

        // Note: Advanced lives in the three-dot menu, not on the page.
        openMeeting()
        waitText("Summary")
        if (seen("Advanced")) problems += "${v.name}: Advanced still shows on the note page"
        compose.onNodeWithContentDescription("More options").performClick()
        waitText("Advanced")
        shot("10-${v.name}-b-note-menu")
        compose.onNodeWithText("Advanced").performClick()
        runCatching { waitText("Copy the transcript with times") }
            .onFailure { problems += "${v.name}: Advanced sheet didn't open" }
        shot("10-${v.name}-c-advanced-sheet")
        E2e.device.pressBack()
        Thread.sleep(1_000)
        compose.waitForIdle()
        if (!seen("Summary")) problems += "${v.name}: closing the sheet left the note"
        E2e.device.pressBack()
        waitText("Voice Notes")

        // Recorder: every control whole, tappable, above the gesture bar and not overlapping.
        compose.onNodeWithText("Record").performClick()
        waitText("Stop and save", 15_000)
        Thread.sleep(1_500)
        compose.waitForIdle()
        var navBottom = 0
        scenario?.onActivity { a ->
            navBottom = ViewCompat.getRootWindowInsets(a.window.decorView)
                ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        }
        val h = compose.onRoot().fetchSemanticsNode().size.height
        val minPx = 48f * app.resources.displayMetrics.density
        val mark = bounds("Mark this moment")
        val pause = bounds("Pause")
        val stop = bounds("Stop and save")
        log("${v.name}: root=$h nav=$navBottom mark=$mark pause=$pause stop=$stop")
        for ((name, b) in listOf("Mark this moment" to mark, "Pause" to pause, "Stop and save" to stop)) {
            if (b.height < minPx - 1f) problems += "${v.name}: $name only ${b.height}px tall"
            if (b.bottom > h - navBottom + 1f) problems += "${v.name}: $name runs under the gesture bar (${b.bottom} > ${h - navBottom})"
        }
        if (mark.bottom > pause.top - 1f) problems += "${v.name}: Mark this moment overlaps Pause"
        val hint = runCatching { bounds("Keeps recording with the screen off. Marks show up in the transcript.") }.getOrNull()
        if (hint != null && hint.overlaps(mark)) problems += "${v.name}: the hint overlaps Mark this moment"
        shot("10-${v.name}-d-recorder")
        compose.onNodeWithText("Stop and save").performClick()
        E2e.waitFor(20_000, "the recording to be saved") { app.store.recordings.value.size >= 2 }
        Thread.sleep(1_500)
    }
}
