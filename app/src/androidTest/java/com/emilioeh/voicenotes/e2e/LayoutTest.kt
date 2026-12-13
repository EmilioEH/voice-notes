package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
        // Unfolded and held sideways: the widest screen, where long lines showed most.
        Variant("light-unfolded", dark = false, size = "2176x1812", density = null, font = 1f),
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
            val pill = runCatching { addBounds() }.getOrNull()
            val r = compose.onAllNodes(row).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            if (r != null && (pill == null || r.bottom < pill.top)) {
                compose.onNode(row).performClick()
                return
            }
            scrollDown()
        }
        compose.onNode(row).performClick()
    }

    /** Back out to home, one step at a time: a back press while a sheet is still closing gets lost. */
    private fun backToHome() {
        repeat(4) {
            if (seenAdd() && seen("Voice Notes")) return
            E2e.device.pressBack()
            Thread.sleep(1_500)
            compose.waitForIdle()
        }
        compose.waitUntil(20_000) { seenAdd() }
    }

    private fun bounds(text: String): Rect = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    /** The + button at the bottom of home, which opens Paste text, Paste link, Upload file and Record. */
    private fun addBounds(): Rect = compose.onNodeWithContentDescription("Add").fetchSemanticsNode().boundsInRoot

    private fun seenAdd() = runCatching {
        compose.onAllNodesWithContentDescription("Add").fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false)

    @Test fun t10_markedUpScreens() {
        val tag = "t10"
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val problems = mutableListOf<String>()
        for (v in variants) {
            runCatching { check(v, problems) }.onFailure {
                problems += "${v.name}: ${it.javaClass.simpleName}: ${it.message?.take(200)}"
                runCatching { shot("zz-failed-$tag-${v.name}") }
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
        val tag = "t11"
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val problems = mutableListOf<String>()
        for (v in variants.filter { it.name != "dark-folded" }) {
            runCatching { tour(v) }.onFailure {
                problems += "${v.name}: ${it.javaClass.simpleName}: ${it.message?.take(200)}"
                runCatching { shot("zz-failed-$tag-${v.name}") }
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
        // Start above the Record pill: on a wide screen held sideways it covers the lower part.
        d.swipe(d.displayWidth / 2, (d.displayHeight * 0.6).toInt(), d.displayWidth / 2, (d.displayHeight * 0.15).toInt(), 20)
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
        // Copy or share, from the note's menu.
        runCatching {
            openMeeting()
            waitText("Summary")
            compose.onNodeWithContentDescription("More options").performClick()
            waitText("Copy or share text")
            compose.onNodeWithText("Copy or share text").performClick()
            Thread.sleep(1_000); compose.waitForIdle()
            shot("11-$n-b2-copy-share")
            backToHome()
        }
        // Models and settings, from the home menu: each tab, top and bottom.
        compose.onNodeWithContentDescription("More options").performClick()
        waitText("Models and settings")
        shot("11-$n-f-home-menu")
        compose.onNodeWithText("Models and settings").performClick()
        waitText("Speech")
        for ((i, tab) in listOf("Speech", "Summaries", "Settings").withIndex()) {
            compose.onNodeWithText(tab).performClick()
            Thread.sleep(800); compose.waitForIdle()
            shot("11-$n-d$i-models-$tab-top")
            repeat(3) { scrollDown() }
            shot("11-$n-d$i-models-$tab-bottom")
        }
        // Storage and BOYA Notra: its one way in is the Settings tab, which is open now.
        runCatching {
            compose.onNodeWithText("Storage folder and BOYA Notra").performScrollTo().performClick()
            Thread.sleep(1_000); compose.waitForIdle()
            shot("11-$n-g-storage")
            scrollDown(); shot("11-$n-g-storage-bottom")
            E2e.device.pressBack()
            waitText("Speech")
        }
        // Transcript runs: its one way in is the Speech tab.
        runCatching {
            compose.onNodeWithText("Speech").performClick()
            Thread.sleep(800); compose.waitForIdle()
            compose.onNodeWithText("Compare models: transcript runs").performScrollTo().performClick()
            Thread.sleep(1_000); compose.waitForIdle()
            shot("11-$n-e-runs")
            E2e.device.pressBack()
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

        // Home: one + at the bottom, and its menu opens with all four choices on screen.
        val rootH = compose.onRoot().fetchSemanticsNode().size.height
        val homeW = compose.onRoot().fetchSemanticsNode().size.width
        val adds = compose.onAllNodesWithContentDescription("Add").fetchSemanticsNodes()
        if (adds.size != 1) problems += "${v.name}: ${adds.size} + buttons on home"
        adds.firstOrNull()?.let { plus ->
            val b = plus.boundsInRoot
            if (b.top < rootH / 2f) problems += "${v.name}: + is not at the bottom (top ${b.top} of $rootH)"
        }
        shot("10-${v.name}-a-home")
        compose.onNodeWithContentDescription("Add").performClick()
        Thread.sleep(800); compose.waitForIdle()
        for (tag in listOf("add-text", "add-link", "add-file", "add-record")) {
            val b = runCatching { compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot }.getOrNull()
            if (b == null) problems += "${v.name}: $tag missing from the + menu"
            else if (b.top < 0f || b.bottom > rootH || b.right > homeW || b.height < 40f) problems += "${v.name}: $tag cut off at $b"
        }
        shot("10-${v.name}-a2-add-menu")
        compose.onNodeWithContentDescription("Close").performClick()
        Thread.sleep(600); compose.waitForIdle()

        // Home: Models and settings moved from the top bar into the menu, and Storage left the menu.
        if (compose.onAllNodesWithContentDescription("Models and settings").fetchSemanticsNodes().isNotEmpty())
            problems += "${v.name}: Models and settings icon still in the top bar"
        compose.onNodeWithContentDescription("More options").performClick()
        waitText("Models and settings")
        if (seen("Storage and BOYA Notra")) problems += "${v.name}: Storage still in the home menu"
        compose.onNodeWithText("Models and settings").performClick()
        waitText("Speech")
        if (seen("Make notes automatically") || seen("Who said what")) problems += "${v.name}: settings still on the Speech tab"
        if (seen("Transcript runs")) problems += "${v.name}: a second Transcript runs button"
        compose.onNodeWithText("Settings").performClick()
        runCatching { waitText("Make notes automatically", 5_000) }
            .onFailure { problems += "${v.name}: Make notes automatically isn't under Settings" }
        if (seen("Transcript runs")) problems += "${v.name}: Transcript runs is still under Settings"
        E2e.device.pressBack()
        waitText("Voice Notes")

        // Note: Advanced lives in the three-dot menu, not on the page.
        openMeeting()
        waitText("Summary")
        if (seen("Advanced")) problems += "${v.name}: Advanced still shows on the note page"
        val icons = compose.onAllNodesWithContentDescription("Copy").fetchSemanticsNodes().size +
            compose.onAllNodesWithContentDescription("Share").fetchSemanticsNodes().size
        if (icons > 0) problems += "${v.name}: $icons copy or share icons on the note page"
        // Unfolded: the note keeps to a readable width, centered, instead of the full screen.
        val rootW = compose.onRoot().fetchSemanticsNode().size.width
        val dp = app.resources.displayMetrics.density
        val summary = bounds("Summary")
        val wantLeft = ((rootW - 640f * dp) / 2f).coerceAtLeast(0f) + 16f * dp
        log("${v.name}: width=$rootW summary=$summary want left about $wantLeft")
        if (kotlin.math.abs(summary.left - wantLeft) > 4f * dp)
            problems += "${v.name}: note text starts at ${summary.left}px, expected about $wantLeft"
        compose.onNodeWithContentDescription("More options").performClick()
        waitText("Copy or share text")
        compose.onNodeWithText("Copy or share text").performClick()
        Thread.sleep(1_000); compose.waitForIdle()
        if (compose.onAllNodesWithText("Copy").fetchSemanticsNodes().size < 3)
            problems += "${v.name}: Copy or share sheet is missing parts"
        shot("10-${v.name}-b0-copy-share")
        E2e.device.pressBack()
        Thread.sleep(1_000)
        compose.waitForIdle()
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
        backToHome()

        // Recorder: every control whole, tappable, above the gesture bar and not overlapping.
        log("step: tap + then Record")
        compose.onNodeWithContentDescription("Add").performClick()
        Thread.sleep(600); compose.waitForIdle()
        compose.onNodeWithTag("add-record").performClick()
        runCatching { waitText("Stop and save", 15_000) }.onFailure {
            shot("zz-${v.name}-recorder-didnt-open")
            throw it
        }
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
