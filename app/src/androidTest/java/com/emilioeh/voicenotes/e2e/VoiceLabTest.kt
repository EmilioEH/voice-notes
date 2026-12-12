package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shot
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Voice lab with its smallest voice (Kokoro, about 270 MB): download, load, read aloud, play. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class VoiceLabTest {

    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    @After fun tearDown() { runCatching { scenario?.close() } }

    private fun seen(text: String, substring: Boolean = false) = runCatching {
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false)

    @Test fun t09_voiceLab_kokoro() {
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        E2e.clearAll()
        scenario = ActivityScenario.launch(E2e.openIntent())
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Models and settings").fetchSemanticsNodes().isNotEmpty() }

        // Home > Models and settings > Settings > Voice lab
        compose.onNodeWithContentDescription("Models and settings").performClick()
        compose.waitUntil(5_000) { seen("Settings") }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Voice lab: compare read-aloud voices").performScrollTo().performClick()
        compose.waitUntil(5_000) { seen("Voice lab") }
        compose.onAllNodesWithText("Kokoro").onFirst().performClick()
        shot("09a-voice-lab")

        // Download through the app's own downloader, as on the phone. While it downloads and loads,
        // the screen animates without pause, so wait on the app's own state, not on the screen.
        val mm = app.models
        val kokoro = mm.byId("kokoro-82m")!!
        compose.waitUntil(5_000) { seen("Download ", substring = true) || seen("Load voice") || kokoro.id in mm.installed.value }
        if (kokoro.id !in mm.installed.value) {
            compose.onNodeWithText("Download ", substring = true).performClick()
            E2e.waitFor(20 * 60_000L, "Kokoro to download") {
                kokoro.id in mm.installed.value || mm.downloads.value[kokoro.id]?.failed != null
            }
            val failed = mm.downloads.value[kokoro.id]?.failed
            assertNull("Kokoro download failed: $failed", failed)
        }
        log("Kokoro is on the phone; loading")
        // The lab loads a downloaded voice by itself; tap Load voice if it waits for it.
        Thread.sleep(2_000)
        if (app.voiceLab.state.value.loadedId == null && !app.voiceLab.state.value.loading && seen("Load voice")) {
            compose.onNodeWithText("Load voice").performClick()
        }
        E2e.waitFor(5 * 60_000L, "Kokoro to load") {
            val st = app.voiceLab.state.value
            st.loadedId == kokoro.id || st.error != null
        }
        assertNull("Loading Kokoro failed: ${app.voiceLab.state.value.error}", app.voiceLab.state.value.error)
        log("Kokoro loaded in ${app.voiceLab.state.value.loadSeconds} s")
        shot("09b-kokoro-ready")

        // A short passage of our own, so the test stays quick on an emulator.
        compose.onNodeWithText("Your text").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performScrollTo()
            .performTextReplacement("Hi Emilio. This is a quick test of the read aloud voice. Tuesday at three works.")
        val t0 = System.currentTimeMillis()
        compose.onNodeWithText("Read aloud").performScrollTo().performClick()
        E2e.waitFor(10 * 60_000L, "the reading") {
            val st = app.voiceLab.state.value
            (!st.reading && st.takes.isNotEmpty()) || st.error != null
        }
        val st = app.voiceLab.state.value
        log("Kokoro reading took ${(System.currentTimeMillis() - t0) / 1000}s; takes=${st.takes.map { "${it.audioSeconds}s audio in ${it.generateSeconds}s" }}")
        assertNull("Reading failed: ${st.error}", st.error)
        val take = st.takes.first()
        assertTrue("The reading should have some seconds of speech (${take.audioSeconds})", take.audioSeconds > 2.0)
        compose.waitUntil(5_000) { seen("Your readings") }
        shot("09c-reading-done")

        // Play the take back, which crashed in 0.1.13.
        compose.onAllNodesWithText("Play").onFirst().performScrollTo().performClick()
        E2e.waitFor(10_000, "the take to play") { app.voiceLab.state.value.playingTake != null }
        Thread.sleep(2_000)
        shot("09d-playing")
        assertNull("Playback error: ${app.voiceLab.state.value.error}", app.voiceLab.state.value.error)
        compose.onAllNodesWithText("Stop").onFirst().performClick()
        E2e.waitFor(5_000, "the take to stop") { app.voiceLab.state.value.playingTake == null }
    }
}
