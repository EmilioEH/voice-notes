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

    private fun seen(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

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

        // Download through the app's own downloader, as on the phone.
        compose.waitUntil(5_000) { seen("Download ", substring = true) || seen("Load voice") }
        if (!seen("Load voice")) {
            compose.onNodeWithText("Download ", substring = true).performClick()
            compose.waitUntil(20 * 60_000L) { seen("Load voice") || seen("Try again") }
            assertTrue("Kokoro download failed", !seen("Try again"))
        }
        compose.onNodeWithText("Load voice").performClick()
        compose.waitUntil(5 * 60_000L) { seen("Ready", substring = true) || app.voiceLab.state.value.error != null }
        assertNull("Loading Kokoro failed: ${app.voiceLab.state.value.error}", app.voiceLab.state.value.error)
        shot("09b-kokoro-ready")

        // A short passage of our own, so the test stays quick on an emulator.
        compose.onNodeWithText("Your text").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performScrollTo()
            .performTextReplacement("Hi Emilio. This is a quick test of the read aloud voice. Tuesday at three works.")
        val t0 = System.currentTimeMillis()
        compose.onNodeWithText("Read aloud").performScrollTo().performClick()
        compose.waitUntil(10 * 60_000L) {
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
        compose.waitUntil(10_000) { app.voiceLab.state.value.playingTake != null }
        Thread.sleep(2_000)
        shot("09d-playing")
        assertNull("Playback error: ${app.voiceLab.state.value.error}", app.voiceLab.state.value.error)
        compose.onAllNodesWithText("Stop").onFirst().performClick()
        compose.waitUntil(5_000) { app.voiceLab.state.value.playingTake == null }
    }
}
