package com.emilioeh.voicenotes

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.models.DownloadProgress
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.ui.Screen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A new phone without the reading voice (Dec 26: on the folded Fold the download was squeezed out of
 * the player, so nothing could be played). Whatever the screen and text size, the button to get it has
 * to be there whole, and settings has to offer it too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NoVoiceTest : HomeStage() {
    private fun voiceFiles(c: VoiceNotesApp) = c.models.byId("kokoro-82m")!!.let { m -> m.allFiles.map { File(c.models.dir(m), it) } }

    private fun book(c: VoiceNotesApp) {
        seed(c, link = false)
        voiceFiles(c).forEach { it.delete() }
        c.models.rescan()
        val words = "The tide came in twice that day, and nobody on the pier looked at the clock. "
        c.reads.save(Read("tide", "", "The tide table and other quiet books", "", at(0, 9, 0), listOf(Block("Morning", heading = true)) + List(12) { Block(words.repeat(3)) }, position = 5))
    }

    @Suppress("UNCHECKED_CAST")
    private fun download(c: VoiceNotesApp, p: DownloadProgress?) {
        val f = c.models.javaClass.getDeclaredField("_downloads").apply { isAccessible = true }.get(c.models) as MutableStateFlow<Map<String, DownloadProgress>>
        f.value = if (p == null) emptyMap() else mapOf("kokoro-82m" to p)
    }

    /** [t] is on screen, all of it. */
    private fun whole(t: String) {
        val n = tag(t).fetchSemanticsNode()
        val b = n.boundsInRoot
        assertTrue("$t is cut off: $b of ${n.size}", n.size.height > 0 && b.height >= n.size.height - 1 && b.width >= n.size.width - 1)
    }

    private fun player(name: String, focus: Boolean = false, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        app.getSharedPreferences("listen", Context.MODE_PRIVATE).edit().putBoolean("focus_mode", focus).commit()
        run({ book(it) }) {
            vm.navigate(Screen.Focus("tide"))
            until("the voice card") { has("get-voice") }
            shot(name)
            listOf("voice-card", "get-voice", "play", "progress", "focus-toggle").forEach(::whole)
            tag("play").assertIsEnabled()
            // On its way: how far it is, whole too.
            download(vm.core, DownloadProgress(97_000_000, 270_230_752))
            until("the progress") { has("voice-progress") }
            whole("voice-progress")
            shot("$name-loading")
            download(vm.core, DownloadProgress(0, 0, failed = "No internet connection. Check Wi-Fi or mobile data, then try again."))
            until("the button again") { has("get-voice") }
            whole("get-voice")
            download(vm.core, null)
            // It's there, however it came: the open piece goes on without being opened again.
            voiceFiles(vm.core).forEach { it.parentFile?.mkdirs(); it.writeText("test") }
            vm.core.models.rescan()
            until("the card gone") { !has("voice-card") }
            assertEquals("tide", vm.core.listener.state.value.readId)
            voiceFiles(vm.core).forEach { it.delete() }
            vm.core.models.rescan()
            until("the card back") { has("get-voice") }
        }
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = player("novoice-folded-dark")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = player("novoice-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedFocus() = player("novoice-folded-focus", focus = true)
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedBigText() = player("novoice-folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedFocusBigText() = player("novoice-folded-focus-bigtext", focus = true, text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-night") fun openDark() = player("novoice-open-dark")
    @Test @Config(qualifiers = "$OPEN-night") fun openFocusBigText() = player("novoice-open-focus-bigtext", focus = true, text = 1.5f)
    @Test @Config(qualifiers = "w360dp-h640dp-night") fun smallPhone() = player("novoice-small")

    private fun settings(name: String, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ book(it) }) {
            vm.navigate(Screen.Models(2))
            until("the reading voice") { runCatching { compose.onNodeWithText("Reading voice").fetchSemanticsNode() }.isSuccess }
            compose.onNodeWithText("Download").fetchSemanticsNode()
            shot(name)
        }
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun settingsFolded() = settings("novoice-settings-folded")
    @Test @Config(qualifiers = "$FOLDED-night") fun settingsBigText() = settings("novoice-settings-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-notnight") fun settingsOpen() = settings("novoice-settings-open")

    /** Every model the app can use has somewhere it can be downloaded. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun noModelIsOutOfReach() {
        val shown = setOf(ModelKind.WHISPER, ModelKind.LLM, ModelKind.VOICE, ModelKind.LIVE, ModelKind.SPEAKER, ModelKind.SEARCH)
        assertEquals(ModelKind.entries.toSet(), shown)
        run({ book(it) }) {
            vm.navigate(Screen.Models(3))
            app.models.models.value.filter { it.kind == ModelKind.SEARCH || it.kind == ModelKind.LIVE || it.kind == ModelKind.SPEAKER }.forEach { m ->
                until(m.name) { runCatching { compose.onNodeWithText(m.name).fetchSemanticsNode() }.isSuccess }
            }
        }
    }
}
