package com.emilioeh.voicenotes

import android.content.Context
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Voices
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The list of voices, from the player and from settings. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class VoicePickerTest : HomeStage() {
    private fun ready(c: VoiceNotesApp, voice: Boolean) {
        seed(c, link = false)
        val m = c.models.byId("phonon-31m")!!
        m.allFiles.map { File(c.models.dir(m), it) }.forEach { if (voice) { it.parentFile?.mkdirs(); it.writeText("test") } else it.delete() }
        c.models.rescan()
        c.reads.save(Read("tide", "", "The tide table and other quiet books", "", at(0, 9, 0), listOf(Block("Morning", heading = true)) + List(12) { Block("The tide came in twice that day, and nobody on the pier looked at the clock. ".repeat(3)) }, position = 5))
    }

    /** The list is a sheet over the player, so the whole screen is pictured. */
    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")

    /** There's no engine for the voice on the computer that draws these, so it says it couldn't load. */
    private fun quiet() {
        if (vm.core.models.byId("phonon-31m")!!.id in vm.core.models.installed.value && vm.core.listener.state.value.readId != null)
            until("the voice to give up") { vm.core.listener.state.value.error != null }
        vm.core.listener.clearError()
        compose.waitForIdle()
    }

    private fun picker(name: String, voice: Boolean = true, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        val teddy = Voices.all.first { it.name == "Teddy" }
        app.getSharedPreferences("listen", Context.MODE_PRIVATE).edit().putStringSet("listen_favorites", setOf(teddy.id)).commit()
        run({ ready(it, voice) }) {
            vm.navigate(Screen.Focus("tide"))
            until("the piece") { has("voice-chip") && vm.core.listener.state.value.let { it.readId == "tide" && it.sentences.isNotEmpty() } }
            quiet()
            tag("voice-chip").performClick()
            try { until("the list") { has("voice-list") && has("voice-Teddy") } } catch (t: Throwable) {
                whole("$name-stuck")
                throw AssertionError("chip ${tag("voice-chip").fetchSemanticsNode().boundsInRoot}, sheet ${has("voice-sheet")}, list ${has("voice-list")}, state ${vm.core.listener.state.value.copy(sentences = emptyList(), paragraphs = emptyList(), headings = emptyList())}, screens ${vm.stack.value}", t)
            }
            if (!voice) tag("try-Teddy").assertIsNotEnabled()
            whole(name)
            // Straight to the men, then pick one.
            tag("voices-men").performClick()
            until("the men") { has("voice-Alfie") }
            tag("voice-Alfie").performClick()
            until("Alfie") { vm.core.listener.state.value.voice == Voices.all.first { it.name == "Alfie" }.id }
            whole("$name-men")
            tag("favorite-Alfie").performClick()
            until("a favorite") { vm.core.listener.favorites.value.size == 2 }
            // Kept with the rest of what's saved to his folder.
            val p = app.getSharedPreferences("listen", Context.MODE_PRIVATE)
            assertEquals(2, p.getStringSet("listen_favorites", null)?.size)
            assertTrue(p.all.containsValue(vm.core.listener.state.value.voice))
            tag("voices-characters").performClick()
            until("the characters") { has("voice-Azgorath") }
            whole("$name-characters")
        }
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = picker("voices-folded-dark")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = picker("voices-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedBigText() = picker("voices-folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-night") fun openDark() = picker("voices-open-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun noVoiceYet() = picker("voices-novoice", voice = false)

    @Test @Config(qualifiers = "$FOLDED-night") fun again1() = picker("voices-again1")
    @Test @Config(qualifiers = "$FOLDED-night") fun again2() = picker("voices-again2")
    @Test @Config(qualifiers = "$FOLDED-night") fun again3() = picker("voices-again3")
    @Test @Config(qualifiers = "$FOLDED-night") fun again4() = picker("voices-again4")
    @Test @Config(qualifiers = "$FOLDED-night") fun again5() = picker("voices-again5")
    @Test @Config(qualifiers = "$FOLDED-night") fun again6() = picker("voices-again6")
    @Test @Config(qualifiers = "$FOLDED-night") fun again7() = picker("voices-again7")
    @Test @Config(qualifiers = "$FOLDED-night") fun again8() = picker("voices-again8")

    @Test @Config(qualifiers = "$FOLDED-night") fun fromSettings() {
        run({ ready(it, true) }) {
            vm.navigate(Screen.Models(2))
            until("who reads") { has("pick-voice") }
            quiet()
            shot("voices-settings")
            tag("pick-voice").performClick()
            until("the list") { has("voice-list") }
        }
    }
}
