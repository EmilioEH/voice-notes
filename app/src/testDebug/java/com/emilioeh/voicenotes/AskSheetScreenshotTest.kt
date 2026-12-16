package com.emilioeh.voicenotes

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.emilioeh.voicenotes.listen.AnswerLine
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

    private val sources = listOf(
        AskPassage(
            "", "Why we sleep, chapter 3", AskPrompt.JUST_HEARD, sentence = 41,
            snippet = "Those who slept a full eight hours recalled about 40 percent more of the word pairs.",
        ),
        AskPassage(
            "", "Why we sleep, chapter 3", AskPrompt.THIS_PIECE, 0.8f, block = 4, readId = "r1", section = "3", page = 41,
            snippet = "The group kept awake all night scored lowest when tested again two days later.",
        ),
        AskPassage(
            "", "Why we sleep, chapter 3", AskPrompt.THIS_PIECE, 0.6f, block = 9, readId = "r1",
            snippet = "Sleep after learning mattered more than sleep before it.",
        ),
        AskPassage("", "Nap study notes", "Sleep research", 0.5f, readId = "r2", snippet = "A 20 minute nap helped, but not as much as a full night."),
    )

    private val answered = base.copy(
        phase = Phase.DONE,
        question = "What did the study find about memory?",
        lines = listOf(
            AnswerLine("People who slept eight hours remembered about 40 percent more the next day.", listOf(1)),
            AnswerLine("The ones kept awake did worst on the second test, and a nap only helped a little.", listOf(2, 3)),
        ),
        sources = sources,
    )

    @Test @Config(qualifiers = "+notnight") fun askListeningLight() =
        draw("ask-listening-light", base.copy(phase = Phase.LISTENING, spoken = true, level = 0.5f, mic = "Galaxy Buds3 Pro"))

    @Test @Config(qualifiers = "+notnight") fun askSpokenAnswerLight() =
        draw("ask-answer-spoken-light", answered.copy(spoken = true, wasPlaying = true, resumeAt = System.currentTimeMillis() + 3_000))

    @Test @Config(qualifiers = "+night") fun askWrittenAnswerDark() = draw("ask-answer-written-dark", answered)

    @Test @Config(qualifiers = "+night") fun askThinkingDark() =
        draw("ask-thinking-dark", base.copy(phase = Phase.ANSWERING, question = "Who funded this?"))

    @Test @Config(qualifiers = "+notnight") fun askTypingLight() = draw("ask-typing-light", base.copy(phase = Phase.IDLE))

    @Test @Config(qualifiers = "+notnight") fun askTypingNoMicLight() =
        draw("ask-typing-nomic-light", base.copy(phase = Phase.IDLE, canHear = false))
}
