package com.emilioeh.voicenotes

import android.Manifest
import android.content.Intent
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.data.Connections
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.WrittenRecap
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.ui.AppViewModel
import com.emilioeh.voicenotes.ui.Screen
import com.emilioeh.voicenotes.ui.Tab
import com.emilioeh.voicenotes.ui.phoneDay
import com.emilioeh.voicenotes.work.RecorderUiState
import com.emilioeh.voicenotes.work.RecordingService
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pictures of Today, the Library, a folder and the bar, at the sizes of a folded and an unfolded
 * phone, in both looks, with made-up content. Also the hard cases: long names, very large text, the
 * folded phone held sideways and the unfolded one turned upright.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class HomeScreenshotTest : HomeStage() {

    // ---- Today

    private fun today(name: String, rail: Boolean, scroll: Boolean = false, low: Boolean = false) = run({ seed(it) }) {
        waitTag("hero-link"); waitTag("listen"); waitTag("todo-tick")
        if (!low) waitTag("recap-card")
        if (rail && !low) waitTag("rec-row")
        compose.onNodeWithText("Small additions do the heavy lifting").assertExists()
        compose.onNodeWithText("4 open", useUnmergedTree = true).assertExists()
        if (!low) compose.onNodeWithText("Yesterday").assertExists()
        tag("tab-today").assertIsSelected()
        barIsWhole(rail)
        shot(name)
        if (scroll) {
            scrollUp("today-list")
            shot("$name-scrolled")
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun todayFoldedLight() = today("new-today-folded-light", rail = false, scroll = true)
    @Test @Config(qualifiers = "$FOLDED-night") fun todayFoldedDark() = today("new-today-folded-dark", rail = false, scroll = true)
    @Test @Config(qualifiers = "$OPEN-notnight") fun todayOpenLight() = today("new-today-open-light", rail = true)
    @Test @Config(qualifiers = "$OPEN-night") fun todayOpenDark() = today("new-today-open-dark", rail = true)
    @Test @Config(qualifiers = "w758dp-h480dp-notnight") fun todaySideways() = today("new-today-sideways-light", rail = true, low = true)
    @Test @Config(qualifiers = "w711dp-h942dp-night") fun todayOpenUpright() = today("new-today-open-upright-dark", rail = true)

    /** Left open overnight, the page says the new day when the phone is picked up in the morning. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun nextMorning() = run({ seed(it) }) {
        waitTag("recap-card")
        fun weekday(d: LocalDate) = d.format(java.time.format.DateTimeFormatter.ofPattern("EEEE", java.util.Locale.getDefault()))
        val now = LocalDate.now()
        compose.onNodeWithText(weekday(now)).assertExists()
        phoneDay = { now.plusDays(1) }
        screen.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        until("the new day") { compose.onAllNodesWithText(weekday(now.plusDays(1))).fetchSemanticsNodes().isNotEmpty() }
    }

    /** What a new app asks first, and what it says after a folder was picked. */
    private fun welcome(name: String, state: com.emilioeh.voicenotes.storage.StorageMirror.State? = null, tagged: String) =
        run({ clear(it); it.settings.update { copy(folderAsked = false, storageUri = null) }; state?.let { s -> it.mirror.show(s) } }) {
            waitTag(tagged)
            shot(name)
            vm.core.mirror.show(com.emilioeh.voicenotes.storage.StorageMirror.State())
        }

    private fun came(a: com.emilioeh.voicenotes.storage.StorageMirror.Arrived) = com.emilioeh.voicenotes.storage.StorageMirror.State(active = true, arrived = a)

    @Test @Config(qualifiers = "$FOLDED-notnight") fun welcomeLight() = welcome("welcome-ask-folded-light", tagged = "pick-folder")
    @Test @Config(qualifiers = "$FOLDED-night") fun welcomeDark() = welcome("welcome-ask-folded-dark", tagged = "pick-folder")
    @Test @Config(qualifiers = "$OPEN-notnight") fun welcomeOpen() = welcome("welcome-ask-open-light", tagged = "pick-folder")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun welcomeComing() =
        welcome("welcome-coming-light", com.emilioeh.voicenotes.storage.StorageMirror.State(active = true, arriving = com.emilioeh.voicenotes.storage.StorageMirror.Arriving(11, 84)), "arriving")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun welcomeCame() =
        welcome("welcome-came-light", came(com.emilioeh.voicenotes.storage.StorageMirror.Arrived(old = 84, waiting = 1)), "arrived")
    @Test @Config(qualifiers = "$FOLDED-night") fun welcomeBack() =
        welcome("welcome-back-dark", came(com.emilioeh.voicenotes.storage.StorageMirror.Arrived(back = 86, pieces = 5)), "arrived")

    private fun quiet(name: String) = run({ seed(it, link = false, quiet = true) }) {
        waitTag("hero-recap"); waitTag("listen-none"); waitTag("todos")
        until("All done") { compose.onAllNodesWithTag("todos").fetchSemanticsNodes().isNotEmpty() && runCatching { compose.onNodeWithText("All done. Nothing is waiting on you.", useUnmergedTree = true).assertExists() }.isSuccess }
        shot(name)
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun quietFoldedLight() = quiet("new-quiet-folded-light")
    @Test @Config(qualifiers = "$OPEN-night") fun quietOpenDark() = quiet("new-quiet-open-dark")

    /** The recap tile with a day before and a day after, on a narrow phone. */
    @Test @Config(qualifiers = "w411dp-h891dp-notnight") fun quietNarrow() = run({ seed(it, link = false); note(it, "This morning", System.currentTimeMillis(), 2, null, listOf("Sam"), "A quick one.") }) {
        waitTag("hero-recap"); waitTag("recap-older"); waitTag("recap-newer")
        listOf("recap-older", "recap-newer").forEach { t ->
            val b = tag(t).fetchSemanticsNode().size
            assertTrue("$t is squeezed: $b", b.width >= b.height - 1 && b.width > 0)
        }
        shot("new-quiet-narrow-light")
    }

    /** Results that land while Today is being drawn must not change the list under it. */
    @Test @Config(qualifiers = "w411dp-h891dp-notnight") fun openingManyTimes() {
        repeat(60) { n -> run({ if (n == 0) seed(it, link = false) }) { repeat(6) { compose.mainClock.advanceTimeBy(16) } } }
    }

    private fun first(name: String) = run({ clear(it); models(it, false) }) {
        waitTag("setup"); waitTag("first-note")
        shot(name)
        models(vm.core, true)
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun firstFoldedLight() = first("new-first-folded-light")
    @Test @Config(qualifiers = "$OPEN-night") fun firstOpenDark() = first("new-first-open-dark")

    // ---- Library, a folder, search

    private fun library(name: String, scrollTo: String? = null) = run({ seed(it); vm.showTab(Tab.LIBRARY) }) {
        waitTag("folder-Garden"); waitTag("rec-row")
        tag("tab-library").assertIsSelected()
        shot(name)
        if (scrollTo != null) {
            scrollUp("library-list")
            compose.onAllNodes(hasText(scrollTo)).onFirst().assertExists()
            shot("$name-scrolled")
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun libraryFoldedLight() = library("new-library-folded-light", "A short history of compost")
    @Test @Config(qualifiers = "$FOLDED-night") fun libraryFoldedDark() = library("new-library-folded-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun libraryOpenLight() = library("new-library-open-light")
    @Test @Config(qualifiers = "$OPEN-night") fun libraryOpenDark() = library("new-library-open-dark")

    private fun folder(name: String) = run({ c -> seed(c); vm.openFolder(c.folders.folders.value.first { it.name == "Garden" }.id) }) {
        waitTag("folder-Seeds"); waitTag("rec-row")
        shot(name)
        // Back goes to the Library, then to Today.
        vm.back(); compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf(Screen.Home, Screen.Library), vm.stack.value)
        vm.back()
        assertEquals(listOf<Screen>(Screen.Home), vm.stack.value)
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun folderFoldedDark() = folder("new-folder-folded-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun folderOpenLight() = folder("new-folder-open-light")

    @Test @Config(qualifiers = "$FOLDED-notnight") fun searchFoldedLight() = run({ seed(it) }) {
        waitTag("hero-link")
        tag("search").performClick()
        waitTag("search-field")
        vm.setQuery(vm.searchKey(null), com.emilioeh.voicenotes.data.ListQuery(text = "bench"))
        until("1 item") { runCatching { compose.onNodeWithText("Block meeting about the bench").assertExists(); compose.onNodeWithText("Learning to float").assertDoesNotExist() }.isSuccess }
        shot("new-search-folded-light")
        vm.back()
        assertEquals(listOf<Screen>(Screen.Home), vm.stack.value)
    }

    // ---- recap and links beside each other, unfolded

    @Test @Config(qualifiers = "$OPEN-notnight") fun recapOpenLight() = run({ seed(it) }) {
        waitTag("recap-card")
        compose.onAllNodesWithTag("recap-open").onFirst().performClick()
        waitTag("recap-short-text"); waitTag("recap-todos")
        compose.onNodeWithTag("page-title").assertExists()
        shot("new-recap-open-light")
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun linkOnTodayOpensLinks() = run({ seed(it) }) {
        waitTag("hero-link")
        tag("hero-link").performClick()
        waitTag("links-list")
        tag("tab-links").assertIsSelected()
        until("the link counts as seen") { vm.core.connections.news() == null }
        vm.back(); waitTag("hero-recap")
        assertTrue("a link already looked at isn't news", !has("hero-link"))
    }

    // ---- while recording

    private fun recording(name: String) = run({ seed(it) }) {
        waitTag("hero-link")
        RecordingService.show(RecorderUiState(recordingId = "live", elapsedMs = 754_000))
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("12:34", useUnmergedTree = true).assertExists()
        shot(name)
        RecordingService.show(RecorderUiState())
        compose.mainClock.advanceTimeBy(500)
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun recordingFoldedDark() = recording("new-recording-folded-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun recordingOpenLight() = recording("new-recording-open-light")

    // ---- hard cases

    private fun bigText(name: String, scale: Float, rail: Boolean, tab: Tab) {
        RuntimeEnvironment.setFontScale(scale)
        run({ seed(it, longNames = true); vm.showTab(tab) }) {
            if (tab == Tab.TODAY) { waitTag("hero-link"); waitTag("listen"); if (rail) waitTag("rec-row") } else { waitTag("new-folder") }
            barIsWhole(rail)
            shot(name)
            if (tab == Tab.TODAY && !rail) {
                scrollUp("today-list")
                shot("$name-scrolled")
            }
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun longNamesFolded() = bigText("new-long-today-folded-light", 1f, false, Tab.TODAY)
    @Test @Config(qualifiers = "$FOLDED-notnight") fun longNamesLibraryFolded() = bigText("new-long-library-folded-light", 1f, false, Tab.LIBRARY)
    @Test @Config(qualifiers = "$OPEN-notnight") fun longNamesLibraryOpen() = bigText("new-long-library-open-light", 1f, true, Tab.LIBRARY)
    @Test @Config(qualifiers = "$FOLDED-notnight") fun bigTextFolded() = bigText("new-big-today-folded-light", 1.8f, false, Tab.TODAY)
    @Test @Config(qualifiers = "$OPEN-night") fun bigTextOpen() = bigText("new-big-today-open-dark", 1.8f, true, Tab.TODAY)
    @Test @Config(qualifiers = "$FOLDED-night") fun bigTextLibrary() = bigText("new-big-library-folded-dark", 1.8f, false, Tab.LIBRARY)
}
