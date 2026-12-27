package com.emilioeh.voicenotes.e2e

import android.Manifest
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.listen.VoiceShelf
import com.emilioeh.voicenotes.listen.Voices
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The maker's real list and the real engine: hear a voice, add it, have it read, and bring one in from a file. */
@RunWith(AndroidJUnit4::class)
class MoreVoicesTest {
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() = E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)

    @After fun tearDown() {
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
    }

    private fun until(what: String, seconds: Int = 120, there: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) { if (there()) return; Thread.sleep(30) }
        throw AssertionError("Never happened: $what; ${app.listener.state.value.error}")
    }

    @Test fun t01_browseHearAddAndRead_thenOneFromAFile() {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "phonon-31m" })
        app.models.rescan()
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        val shelf = app.shelf
        val listener = app.listener
        shelf.added.value.forEach { listener.removeVoice(it.id) }
        runBlocking { shelf.browse() }
        val shop = shelf.shop.value
        assertNull(shop.note)
        log("VOICES on offer: " + shop.languages.joinToString { "${it.first} ${it.second.size}" })
        assertTrue("languages: ${shop.languages.size}", shop.languages.size >= 10)
        // Heard before it's added.
        val v = shop.languages.first { it.first == "Japanese" }.second.first()
        var t0 = System.currentTimeMillis()
        listener.tryVoice(v)
        until("${v.name} to be done talking") { listener.state.value.trying == null }
        assertNull(listener.state.value.error)
        log("VOICES ${v.name}, ${v.line}: fetched, measured and heard in ${System.currentTimeMillis() - t0} ms")
        assertTrue("nothing is added by listening", shelf.added.value.isEmpty())
        t0 = System.currentTimeMillis()
        assertNull(runBlocking { listener.addVoice(v) })
        val mine = shelf.added.value.single()
        log("VOICES ${mine.name} added in ${System.currentTimeMillis() - t0} ms, gain ${mine.gain}, ${mine.file!!.length()} bytes")
        // It reads.
        listener.setVoice(mine.id)
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
        val read = runBlocking { app.reads.addText("The tide came in twice that day. Nobody on the pier looked at the clock. The ferry was late again.", "The quiet pier") }
        runBlocking { listener.open(read.id) }
        listener.play()
        until("${mine.name} to be heard") { listener.state.value.let { it.playing && it.level > 0.05f } }
        until("the second sentence") { listener.state.value.sentence >= 1 }
        listener.pause()
        // The same file, as if saved from the maker's site; and one with the right start and nonsense in it.
        val f = File(app.cacheDir, "Night_reader.safetensors").apply { writeBytes(mine.file!!.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }) }
        val (own, why) = runBlocking { listener.voiceFrom(Uri.fromFile(f)) }
        assertNull(why)
        assertNotNull(own)
        assertEquals("Night reader", own!!.name)
        listener.keepVoice(own, "Night reader two")
        log("VOICES from a file: gain ${own.gain}")
        assertEquals(2, shelf.added.value.size)
        val header = """{"x":{"dtype":"F32","shape":[1,2],"data_offsets":[0,8]}}""".toByteArray()
        val odd = File(app.cacheDir, "odd.safetensors").apply { writeBytes(byteArrayOf(header.size.toByte(), 0, 0, 0, 0, 0, 0, 0) + header + ByteArray(8)) }
        val (none, no) = runBlocking { listener.voiceFrom(Uri.fromFile(odd)) }
        assertNull(none)
        assertEquals(VoiceShelf.NOT_A_VOICE, no)
        // The engine still works after a bad file.
        listener.tryVoice(Voices.all.first())
        until("Maeve to talk") { listener.state.value.level >= 0f && listener.state.value.trying == null }
        assertNull(listener.state.value.error)
        shelf.added.value.forEach { listener.removeVoice(it.id) }
        assertEquals(Voices.DEFAULT, listener.state.value.voice)
    }
}
