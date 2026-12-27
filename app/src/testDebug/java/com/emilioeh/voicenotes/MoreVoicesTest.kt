package com.emilioeh.voicenotes

import android.net.Uri
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.VoiceShelf
import com.emilioeh.voicenotes.listen.Voices
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

/** Browsing, adding, naming and removing voices, with a made-up list in place of the maker's. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MoreVoicesTest : HomeStage() {
    private fun line(id: String, name: String, language: String, gender: String, age: String) =
        """{"filename":"voices/$id.safetensors","name":"$name","voice_id":"$id","language":"$language","locale":"$language-xx","gender":"$gender","age":"$age","description":"Made up."}"""

    private val list = listOf(
        line(Voices.DEFAULT, "Maeve", "en", "feminine", "Adult"), line("ja0000001", "Haruka", "ja", "feminine", "Young Adult"), line("ja0000002", "Kenji", "ja", "masculine", "Middle-aged"),
        line("fi0000001", "Aino", "fi", "feminine", "Young Adult"), line("fi0000002", "Juha", "fi", "masculine", "Middle-aged"), line("pl0000001", "Łukasz", "pl", "masculine", "Adult"),
        line("fr0000001", "Élise", "fr", "feminine", "Adult"), "not a voice at all", """{"voice_id":"../../oops","name":"Bad","language":"fr"}""",
    ).joinToString("\n")

    /** The smallest file that starts the way a voice does. */
    private val voiceFile = """{"speaker_wavs":{"dtype":"F32","shape":[1,1,1],"data_offsets":[0,4]}}""".toByteArray().let { h -> byteArrayOf(h.size.toByte(), 0, 0, 0, 0, 0, 0, 0) + h + ByteArray(4) }

    private var online = true

    private fun ready(c: VoiceNotesApp) {
        seed(c, link = false)
        c.shelf.added.value.forEach { c.listener.removeVoice(it.id) }
        c.listener.favorites.value.forEach { c.listener.setFavorite(it, false) }
        c.listener.setVoice(Voices.DEFAULT)
        val m = c.models.byId("phonon-31m")!!
        m.allFiles.map { File(c.models.dir(m), it) }.forEach { it.parentFile?.mkdirs(); it.writeText("test") }
        c.models.rescan()
        c.listener.measureWith = { if (it.name == "Broken") throw IllegalStateException("no") else 1.2f }
        c.shelf.web = { url, _ -> if (!online) throw IOException("offline") else if (url.endsWith("voices.jsonl")) list.toByteArray() else voiceFile }
        c.reads.save(Read("tide", "", "The tide table and other quiet books", "", at(0, 9, 0), listOf(Block("Morning", heading = true), Block("The tide came in twice that day."))))
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")

    private fun openList() {
        vm.navigate(Screen.Models(2))
        until("who reads") { has("pick-voice") }
        tag("pick-voice").performClick()
        until("the list") { has("voices-add") }
    }

    private fun browse(name: String, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run(::ready) {
            openList()
            tag("voices-add").performClick()
            until("the maker's list") { has("shop-Aino") }
            // The ones that come with the app aren't offered, nor lines that make no sense.
            assertEquals(listOf("Finnish", "French", "Japanese", "Polish"), vm.core.shelf.shop.value.languages.map { it.first })
            assertEquals(6, vm.core.shelf.shop.value.languages.sumOf { it.second.size })
            tag("add-Aino").performClick()
            until("Aino") { has("remove-Aino") }
            whole("morevoices-$name-browse")
            compose.mainClock.advanceTimeBy(500)
            compose.onAllNodesWithContentDescription("Back").onLast().performClick()
            until("the added voice") { has("voice-Aino") }
            tag("voice-Aino").performClick()
            until("Aino reads") { vm.core.listener.state.value.voice == "fi0000001" }
            whole("morevoices-$name-list")
            // A name of his own.
            tag("more-Aino").performClick()
            until("the menu") { has("menu-rename") }
            tag("menu-rename").performClick()
            until("the name") { has("voice-name") }
            tag("voice-name").performTextReplacement("Evening voice")
            compose.mainClock.advanceTimeBy(500)
            whole("morevoices-$name-rename")
            tag("voice-name-ok").performClick()
            until("the new name") { has("voice-Evening voice") }
            assertTrue(File(app.filesDir, "voices/fi0000001.safetensors").exists())
            // Gone again, and Maeve reads.
            tag("more-Evening voice").performClick()
            until("the menu") { has("menu-remove") }
            tag("menu-remove").performClick()
            until("the question") { has("remove-yes") }
            tag("remove-yes").performClick()
            until("it to be gone") { vm.core.shelf.added.value.isEmpty() }
            assertEquals(Voices.DEFAULT, vm.core.listener.state.value.voice)
            assertFalse(File(app.filesDir, "voices/fi0000001.safetensors").exists())
        }
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = browse("folded-dark")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = browse("folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedBigText() = browse("folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-night") fun openDark() = browse("open-dark")
    @Test @Config(qualifiers = "$OPEN-notnight") fun openLight() = browse("open-light")

    @Test @Config(qualifiers = "$FOLDED-night") fun offline_saysSo_andKeepsWhatsAdded() {
        online = true
        run(::ready) {
            assertNull(runBlocking { vm.core.shelf.browse(); vm.core.listener.addVoice(vm.core.shelf.shop.value.languages.first().second.first()) })
            online = false
            openList()
            tag("voices-add").performClick()
            until("the list from last time") { has("shop-Juha") && has("remove-Aino") }
            tag("add-Juha").performClick()
            until("what went wrong") { has("voice-trouble") }
            whole("morevoices-offline")
            assertEquals(1, vm.core.shelf.added.value.size)
        }
    }

    @Test fun files_onlyRealVoicesComeIn() {
        run(::ready) {
            val c = vm.core
            fun file(name: String, bytes: ByteArray) = Uri.fromFile(File(app.cacheDir, name).apply { writeBytes(bytes) })
            val (good, fine) = runBlocking { c.listener.voiceFrom(file("warm_narrator (2).safetensors", voiceFile)) }
            assertNull(fine)
            assertEquals("Warm narrator", good!!.name)
            c.listener.keepVoice(good, "Grandpa")
            assertEquals("Grandpa", c.shelf.added.value.single().name)
            c.shelf.reload()
            assertEquals("Grandpa", Voices.byId(good.id)!!.name)
            // A picture, an empty file, a huge file, and one that looks right but can't speak.
            for ((n, b) in listOf("photo.jpg" to ByteArray(5000) { 77 }, "empty.safetensors" to ByteArray(0), "huge.safetensors" to ByteArray(9 * 1024 * 1024), "broken.safetensors" to voiceFile + 1)) {
                val (none, why) = runBlocking { c.listener.voiceFrom(file(n, b)) }
                assertNull(n, none)
                assertEquals(n, VoiceShelf.NOT_A_VOICE, why)
            }
            assertEquals(1, c.shelf.added.value.size)
        }
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun naming() {
        run(::ready) {
            openList()
            tag("voices-add").performClick()
            until("the maker's list") { has("shop-Aino") }
            com.emilioeh.voicenotes.ui.pickedForTest.value = Uri.fromFile(File(app.cacheDir, "warm_narrator.safetensors").apply { writeBytes(voiceFile) })
            until("a name for it") { has("voice-name") }
            whole("morevoices-name")
            tag("voice-name-ok").performClick()
            until("it in the list") { has("voice-Warm narrator") }
            whole("morevoices-named")
        }
    }
}
