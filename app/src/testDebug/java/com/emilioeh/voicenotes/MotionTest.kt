package com.emilioeh.voicenotes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.emilioeh.voicenotes.ui.Screen
import com.emilioeh.voicenotes.ui.Tab
import com.emilioeh.voicenotes.work.RecorderUiState
import com.emilioeh.voicenotes.work.RecordingService
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

private const val FRAMES = "build/frames"

/** Eight frames side by side with their times, to be looked at as a move. */
internal fun strip(name: String, frames: List<Pair<Int, File>>, wide: Int = 300) {
    val shots = frames.map { (t, f) -> t to BitmapFactory.decodeFile(f.path) }
    val high = shots.maxOf { it.second.height * wide / it.second.width }
    val out = Bitmap.createBitmap(shots.size * (wide + 8) + 8, high + 34, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawColor(0xFFFFFFFF.toInt())
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1B1530.toInt(); textSize = 16f }
    val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    shots.forEachIndexed { i, (t, b) ->
        val x = 8 + i * (wide + 8)
        c.drawText("$t ms", x.toFloat(), 20f, ink)
        c.drawBitmap(b, null, Rect(x, 28, x + wide, 28 + b.height * wide / b.width), smooth)
    }
    File(PICTURES).mkdirs()
    File(PICTURES, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** How many of a picture's pixels differ by more than a hair. */
internal fun differ(a: Bitmap, b: Bitmap, by: Int = 6): Int {
    assertEquals(a.width, b.width); assertEquals(a.height, b.height)
    val p = IntArray(a.width * a.height); val q = IntArray(p.size)
    a.getPixels(p, 0, a.width, 0, 0, a.width, a.height)
    b.getPixels(q, 0, a.width, 0, 0, a.width, a.height)
    return p.indices.count { i -> listOf(0, 8, 16, 24).any { s -> kotlin.math.abs((p[i] shr s and 255) - (q[i] shr s and 255)) > by } }
}

/**
 * The moves in the real app: pictures of each one mid-way, and that however they're cut short they
 * end where they should and then nothing keeps drawing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class MotionTest : HomeStage() {
    private fun frame(name: String, t: Int, whole: Boolean): File {
        val f = File("$FRAMES/$name-$t.png").apply { parentFile?.mkdirs() }
        if (whole) captureScreenRoboImage(f.path) else compose.onRoot().captureRoboImage(f.path)
        return f
    }

    /** Runs [go], then takes the frames at [times] after it. */
    private fun film(name: String, times: List<Int>, whole: Boolean = false, go: () -> Unit) {
        go()
        var now = 0
        strip(name, times.map { t ->
            while (now < t) { compose.mainClock.advanceTimeBy(10, ignoreFrameDuration = true); now += 10 }
            t to frame(name, t, whole)
        })
        compose.mainClock.advanceTimeBy(1_500)
    }

    private val panel = listOf(0, 50, 100, 150, 200, 260, 350, 600)
    private fun tap(t: String) { compose.onAllNodesWithTag(t, useUnmergedTree = true).onFirst().performClick() }
    /** A tap on a card's heading: its middle may hold a button or a box to tick. */
    private fun tapTop(t: String) { compose.onAllNodesWithTag(t, useUnmergedTree = true).onFirst().performTouchInput { click(Offset(24f, 24f)) } }

    // ---- pictures

    private fun card(name: String, card: String, page: String, tab: Tab = Tab.TODAY) = run({ seed(it); vm.showTab(tab) }) {
        waitTag(card)
        // Once through, so the page has what it shows and the film is of the move alone.
        val under = vm.stack.value
        fun open() { tapTop(card); until(page) { vm.stack.value.size > under.size && has(page) } }
        open(); vm.back(); compose.mainClock.advanceTimeBy(1_000); waitTag(card)
        film("$name-open", panel) { tapTop(card) }
        assertEquals("the card opened nothing", under.size + 1, vm.stack.value.size)
        film("$name-back", listOf(0, 30, 60, 100, 140, 180, 220, 300)) { vm.back() }
        assertEquals(under, vm.stack.value)
        assertEquals("a page was left behind", 1, compose.onAllNodesWithTag("page-title").fetchSemanticsNodes().size)
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun todosCard() = card("motion-todos-folded-light", "todos", "page-title")
    @Test @Config(qualifiers = "$FOLDED-night") fun recapCard() = card("motion-recap-folded-dark", "recap-card", "recap-short-text")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun recordingCard() = card("motion-recording-folded-light", "rec-row", "shape", Tab.LIBRARY)
    @Test @Config(qualifiers = "$OPEN-notnight") fun todosCardOpen() = card("motion-todos-open-light", "todos", "page-title")
    @Test @Config(qualifiers = "$OPEN-night") fun recordingCardOpen() = card("motion-recording-open-dark", "rec-row", "shape")

    private fun tabs(name: String) = run({ seed(it) }) {
        waitTag("hero-link")
        tap("tab-library"); waitTag("folder-Garden"); tap("tab-today"); waitTag("hero-link")
        film(name, listOf(0, 50, 100, 150, 200, 260, 350, 500)) { tap("tab-library") }
        assertEquals("the old page is still there", 1, compose.onAllNodesWithTag("page-title").fetchSemanticsNodes().size)
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun tabsFolded() = tabs("motion-tabs-folded-light")
    @Test @Config(qualifiers = "$OPEN-night") fun tabsOpen() = tabs("motion-tabs-open-dark")

    private fun plus(name: String) = run({ seed(it) }) {
        waitTag("hero-link")
        film("$name-open", listOf(0, 40, 80, 120, 160, 220, 300, 500), whole = true) { tap("add") }
        film("$name-close", listOf(0, 30, 60, 90, 130, 170, 220, 280), whole = true) {
            tap("add")
        }
        assertTrue("the menu is still there", !has("add-link"))
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun plusFolded() = plus("motion-plus-folded-light")
    @Test @Config(qualifiers = "$OPEN-night") fun plusOpen() = plus("motion-plus-open-dark")

    private fun flight(name: String) = run({ seed(it) }) {
        waitTag("hero-link")
        val id = vm.core.store.recordings.value.first { it.title == "Shed ideas" }.id
        RecordingService.show(RecorderUiState(recordingId = id, elapsedMs = 754_000))
        vm.navigate(Screen.Recorder)
        waitTag("record-stop")
        film(name, listOf(0, 60, 120, 180, 260, 340, 420, 480, 540, 700)) { RecordingService.show(RecorderUiState(lastFinishedId = id)) }
        assertTrue("the page of ${vm.stack.value.last()}", vm.stack.value.last().let { it is Screen.Detail && it.id == id })
        RecordingService.show(RecorderUiState())
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun flightFolded() = flight("motion-stop-folded-light")
    @Test @Config(qualifiers = "$OPEN-night") fun flightOpen() = flight("motion-stop-open-dark")

    // ---- cut short

    /** Something still asks for frames, so the screen never rests. */
    private fun busy() = androidx.compose.runtime.Recomposer.runningRecomposers.value.any { it.hasPendingWork }

    private fun rests(where: String) {
        for (i in 0 until 20) { if (!busy()) return; Thread.sleep(20); compose.mainClock.advanceTimeBy(500) }
        val tags = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.TestTag), useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] }.distinct()
        throw AssertionError("$where never rests. On screen: $tags")
    }

    /** Each page by itself, at rest in the light look, asks for no frames. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun pagesRest() = run({ seed(it) }) {
        waitTag("hero-link"); rests("Today")
        val bad = ArrayList<String>()
        fun page(name: String, go: () -> Unit) {
            go(); compose.mainClock.advanceTimeBy(1_500); Thread.sleep(100); compose.mainClock.advanceTimeBy(500)
            try { rests(name) } catch (e: AssertionError) { bad += e.message!! }
            while (vm.stack.value.size > 1) vm.back()
            compose.mainClock.advanceTimeBy(1_500)
            try { rests("Today after $name") } catch (e: AssertionError) { bad += e.message!! }
        }
        page("the + menu") { tap("add"); compose.mainClock.advanceTimeBy(600); tap("add") }
        page("To-dos") { tapTop("todos") }
        page("the recap") { tap("recap-card") }
        page("the Library") { tap("tab-library") }
        page("a recording") { vm.navigate(Screen.Detail(vm.core.store.recordings.value.first().id)) }
        page("a folder") { vm.openFolder(vm.core.folders.folders.value.first { it.name == "Garden" }.id) }
        page("search") { tap("search"); compose.mainClock.advanceTimeBy(300); vm.back() }
        page("Insights") { tap("tab-links") }
        assertEquals("", bad.joinToString("\n"))
    }

    private fun taps(seed: Int, tries: Int) = run({ seed(it) }) {
        waitTag("hero-link"); waitTag("todos")
        val r = Random(seed)
        val safe = listOf("tab-today", "tab-library", "tab-links", "tab-today", "todos", "recap-card", "hero-link", "rec-row", "folder-Garden", "folder-Seeds", "search", "work")
        var moved = 0
        val did = ArrayList<String>()
        fun stuck(n: Int, t: Throwable): Nothing {
            val windows = android.view.inspector.WindowInspector.getGlobalWindowViews().map { v ->
                fun find(x: android.view.View): List<String> = (if (x is androidx.compose.ui.platform.ViewRootForTest) listOf("${x.javaClass.simpleName} waits=${x.hasPendingMeasureOrLayout} asked=${x.isLayoutRequested} ${x.width}x${x.height}") else emptyList()) +
                    ((x as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } } ?: emptyList())
                "${v.javaClass.simpleName} ${find(v)}"
            }
            throw AssertionError("tap $n, after ${did.takeLast(16)}, windows $windows", t)
        }
        repeat(tries) { n ->
            val before = vm.stack.value
            var tapped = ""
            val what = r.nextInt(12)
            if (what < 3) vm.back()
            else if (what == 3 && has("add")) { tap("add"); compose.mainClock.advanceTimeBy(r.nextLong(1, 300)); if (has("add")) tap("add") }
            else {
                val there = try { safe.flatMap { t -> compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().map { t to it.boundsInRoot.center } } } catch (t: Throwable) { stuck(n, t) }
                if (there.isEmpty()) { vm.back(); compose.mainClock.advanceTimeBy(r.nextLong(1, 220), ignoreFrameDuration = true); return@repeat }
                val (name, at) = there[r.nextInt(there.size)]
                tapped = name
                did += "tap $name"
                try { compose.onAllNodes(isRoot()).onFirst().performTouchInput { click(Offset(at.x.coerceIn(1f, width - 2f), at.y.coerceIn(1f, height - 2f))) } } catch (t: Throwable) { stuck(n, t) }
            }
            // A tap that got through to a page may have opened a box over it: someone would close that first.
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.let { did += "closed a box"; it.onBackPressed(); compose.mainClock.advanceTimeBy(100) }
            compose.mainClock.advanceTimeBy(r.nextLong(1, if (n % 10 == 9) 900 else 220), ignoreFrameDuration = true)
            if (n % 7 == 0) Thread.sleep(5)
            if (vm.stack.value != before) moved++
            did += (if (what < 3) "back" else if (tapped.isEmpty()) "+" else "") + " at " + vm.stack.value.last().toString().take(24)
            assertTrue("tap $n left nothing open", vm.stack.value.isNotEmpty())
        }
        assertTrue("only $moved of $tries taps did anything", moved > tries / 5)
        // Whatever it was in the middle of, back out of everything and it's Today, whole, once.
        repeat(12) { vm.back(); compose.mainClock.advanceTimeBy(20) }
        // Not with a tap: the button's own ripple runs on Android's clock, which stands still here.
        vm.showTab(Tab.TODAY)
        until("Today") { has("todos") && !has("library-list") }
        compose.mainClock.advanceTimeBy(2_000); Thread.sleep(300); compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf<Screen>(Screen.Home), vm.stack.value)
        assertEquals(1, compose.onAllNodesWithTag("today-list").fetchSemanticsNodes().size)
        val a = BitmapFactory.decodeFile(frame("taps$seed", 0, false).path)
        compose.mainClock.advanceTimeBy(700)
        val b = BitmapFactory.decodeFile(frame("taps$seed", 1, false).path)
        if (differ(a, b) > 0) strip("motion-taps$seed-moving", listOf(0 to File("$FRAMES/taps$seed-0.png"), 700 to File("$FRAMES/taps$seed-1.png")), a.width)
        assertEquals("something is still moving", 0, differ(a, b))
        rests("Today after ${did.takeLast(25)}")
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun tapsFolded() = taps(1, 300)
    @Test @Config(qualifiers = "$OPEN-notnight") fun tapsOpen() = taps(2, 300)

    /** With the phone's "Remove animations" on, everything is at its end at once. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun animationsOff() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        run({ seed(it) }) {
            waitTag("todos")
            tapTop("todos"); compose.mainClock.advanceTimeBy(48)
            assertTrue("Today is still under the page", !has("today-list"))
            assertTrue(has("page-title"))
            screen.onActivity { vm.back() }; compose.mainClock.advanceTimeBy(48)
            assertTrue(has("today-list"))
            tap("tab-library"); compose.mainClock.advanceTimeBy(48)
            assertTrue("Today is still there", !has("today-list"))
            tap("add"); compose.mainClock.advanceTimeBy(48)
            assertTrue(has("add-link"))
        }
    }
}
