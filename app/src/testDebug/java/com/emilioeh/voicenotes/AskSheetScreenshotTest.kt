package com.emilioeh.voicenotes

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.emilioeh.voicenotes.listen.AskPassage
import com.emilioeh.voicenotes.listen.AskPrompt
import com.emilioeh.voicenotes.listen.Asker
import com.emilioeh.voicenotes.listen.Asker.Phase
import com.emilioeh.voicenotes.ui.AskActions
import com.emilioeh.voicenotes.ui.AskContent
import com.emilioeh.voicenotes.ui.VoiceNotesTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Ask panel in each of its moments, light and dark, drawn without the models. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h860dp")
@OptIn(ExperimentalRoborazziApi::class)
class AskSheetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val base = Asker.State(open = true, readId = "r1", title = "Why we sleep, chapter 3")

    private fun draw(name: String, s: Asker.State) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            VoiceNotesTheme {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    AskContent(s, AskActions(), Modifier.fillMaxWidth())
                }
            }
        }
        compose.mainClock.advanceTimeBy(900)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    private val answered = base.copy(
        phase = Phase.DONE,
        question = "What did the study find about memory?",
        sentences = listOf(
            "People who slept eight hours remembered about 40 percent more the next day.",
            "The ones kept awake did worst on the second test.",
        ),
        speaking = 1,
        sources = listOf(
            AskPassage("Participants who slept...", "Why we sleep, chapter 3", AskPrompt.THIS_PIECE, 0.8f, block = 4, readId = "r1"),
            AskPassage("Memory and naps.", "Nap study notes", "Sleep research", 0.5f, readId = "r2"),
        ),
        resumeAt = System.currentTimeMillis() + 3_000,
        wasPlaying = true,
    )

    @Test @Config(qualifiers = "+notnight") fun askListeningLight() =
        draw("ask-listening-light", base.copy(phase = Phase.LISTENING, level = 0.5f, mic = "Galaxy Buds3 Pro"))

    @Test @Config(qualifiers = "+notnight") fun askAnswerLight() = draw("ask-answer-light", answered)

    @Test @Config(qualifiers = "+night") fun askAnswerDark() = draw("ask-answer-dark", answered)

    @Test @Config(qualifiers = "+night") fun askLookingDark() =
        draw("ask-looking-dark", base.copy(phase = Phase.LOOKING, question = "Who funded this?"))

    @Test @Config(qualifiers = "+notnight") fun askTypingLight() =
        draw("ask-typing-light", base.copy(phase = Phase.IDLE, canHear = false, note = "Speaking a question needs the microphone, which is turned off for this app. You can type it for now."))
}
