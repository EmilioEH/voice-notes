package com.emilioeh.voicenotes.e2e

import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.models.ModelInfo
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.sin

/** Shared helpers for the end-to-end tests: seeding notes, downloads, screenshots, system dialogs. */
object E2e {
    const val TAG = "VoiceNotesE2E"
    val PKG: String get() = instr.targetContext.packageName

    val instr get() = InstrumentationRegistry.getInstrumentation()
    val app: VoiceNotesApp get() = instr.targetContext.applicationContext as VoiceNotesApp
    val device: UiDevice get() = UiDevice.getInstance(instr)

    fun log(msg: String) = Log.i(TAG, msg)

    fun shell(cmd: String): String = device.executeShellCommand(cmd).also { log("$ $cmd -> ${it.trim().take(200)}") }

    fun grant(vararg perms: String) = perms.forEach { runCatching { instr.uiAutomation.grantRuntimePermission(PKG, it) } }

    /** Screenshots go to the app's external files, and the workflow pulls them. */
    val shotsDir: File get() = File(app.getExternalFilesDir(null), "e2e-shots").apply { mkdirs() }

    fun shot(name: String): File {
        instr.waitForIdleSync()
        Thread.sleep(400)
        val f = File(shotsDir, "$name.png")
        device.takeScreenshot(f)
        log("screenshot $f")
        return f
    }

    /** Average brightness (0..1) of a strip of the screen below the status bar, from a screenshot. */
    fun brightnessOf(shot: File, yFraction: Float = 0.5f): Float {
        val bmp = BitmapFactory.decodeFile(shot.absolutePath) ?: return -1f
        val y = (bmp.height * yFraction).toInt().coerceIn(0, bmp.height - 1)
        var sum = 0.0
        var n = 0
        for (x in 0 until bmp.width step 8) {
            val c = bmp.getPixel(x, y)
            val r = (c shr 16) and 0xff
            val g = (c shr 8) and 0xff
            val b = c and 0xff
            sum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            n++
        }
        return (sum / n).toFloat()
    }

    fun openIntent(recordingId: String? = null): Intent =
        Intent(instr.targetContext, MainActivity::class.java).apply {
            if (recordingId != null) {
                action = MainActivity.ACTION_OPEN_RECORDING
                putExtra(MainActivity.EXTRA_RECORDING_ID, recordingId)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    // ---------------------------------------------------------------- data

    fun clearAll() {
        val store = app.store
        store.recordings.value.forEach { store.delete(it.id) }
        app.folders.folders.value.forEach { app.folders.delete(it.id) }
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
        java.io.File(app.filesDir, "recaps").listFiles()?.forEach { it.delete() } // a day recap an earlier test made
        app.settings.update { copy(autoProcess = true, folderAsked = true) }
    }

    /** A plain 16 kHz mono 16-bit WAV with a soft tone, so the player has something real to play. */
    fun writeWav(file: File, seconds: Int, hz: Double = 440.0) {
        val rate = 16_000
        val n = rate * seconds
        val data = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (sin(2 * PI * hz * i / rate) * 3000).toInt()
            data[2 * i] = (v and 0xff).toByte()
            data[2 * i + 1] = ((v shr 8) and 0xff).toByte()
        }
        RandomAccessFile(file, "rw").use { f ->
            f.setLength(0)
            fun i32(v: Int) = f.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
            fun i16(v: Int) = f.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
            f.write("RIFF".toByteArray()); i32(36 + data.size); f.write("WAVE".toByteArray())
            f.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(rate); i32(rate * 2); i16(2); i16(16)
            f.write("data".toByteArray()); i32(data.size); f.write(data)
        }
    }

    const val MEETING_TITLE = "Launch sync with Ana"
    const val TODO_1 = "Send the beta build to the testers"
    const val TODO_2 = "Book the room for the launch party"
    const val AGREEMENT_1 = "Ship the beta on Friday"
    const val AGREEMENT_2 = "Keep the launch notes in one shared doc"
    const val KEY_POINT_1 = "The beta ships on Friday"

    /** A finished note as the app makes it: audio, transcript with two speakers, overview, key points, decisions, to-dos. */
    fun seedMeeting(title: String = MEETING_TITLE, seconds: Int = 30, ageMs: Long = 0): Recording {
        val store = app.store
        val rec = store.create(title, "recorded", "wav", createdAt = System.currentTimeMillis() - ageMs, titleBy = Recording.TITLE_AI)
        writeWav(store.audioFile(rec), seconds)
        store.save(rec.copy(durationMs = seconds * 1000L, bookmarks = listOf(5_000L, 12_000L)))
        store.saveTranscript(
            rec.id,
            listOf(
                Segment(0, 4_000, "Okay, let's talk about the launch.", 0),
                Segment(4_000, 9_000, "I think we can ship the beta on Friday.", 1),
                Segment(9_000, 15_000, "Great. I'll send the beta build to the testers tomorrow.", 0),
                Segment(15_000, 22_000, "And I'll book the room for the launch party.", 1),
                Segment(22_000, 30_000, "Let's keep all the launch notes in one shared doc.", 0),
            ),
            model = "seeded",
            language = "en",
        )
        store.saveSpeakerNames(rec.id, mapOf(0 to "Ana"))
        store.saveOutput(
            rec.id, OutputType.SUMMARY,
            "## Overview\nAna and the team planned the launch. The beta ships on Friday, and the launch notes live in one shared doc.\n\n" +
                "## Key points\n- $KEY_POINT_1\n  > 0:00 Ana: Okay, let's talk about the launch.\n" +
                "  > 0:04 Speaker 2: I think we can ship the beta on Friday.\n- Launch notes go in one shared doc",
        )
        store.saveOutput(
            rec.id, OutputType.DECISIONS,
            "- Speaker 2: $AGREEMENT_1\n- Everyone: $AGREEMENT_2\n  > 0:22 Ana: Let's keep all the launch notes in one shared doc.",
        )
        store.saveOutput(
            rec.id, OutputType.TODOS,
            "- [ ] $TODO_1 (who: Ana; by: tomorrow)\n  > 0:09 Ana: Great. I'll send the beta build to the testers tomorrow.\n" +
                "- [ ] $TODO_2 (who: Speaker 2)\n  > 0:15 Speaker 2: And I'll book the room for the launch party.",
        )
        return store.get(rec.id)!!
    }

    // ---------------------------------------------------------------- downloads

    /** Downloads a file (following redirects) unless it's already there with the expected size. */
    fun download(url: String, dest: File, expected: Long = -1) {
        if (dest.exists() && (expected < 0 || dest.length() == expected)) return
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".e2e")
        repeat(3) { attempt ->
            try {
                val conn = openFollowing(URL(url))
                conn.inputStream.use { input -> part.outputStream().use { input.copyTo(it, 1 shl 20) } }
                check(expected < 0 || part.length() == expected) { "Got ${part.length()} bytes for $url, expected $expected" }
                check(part.renameTo(dest)) { "Couldn't move $part" }
                log("downloaded $url -> $dest (${dest.length()} bytes)")
                return
            } catch (t: Throwable) {
                log("download attempt ${attempt + 1} failed: $t")
                if (attempt == 2) throw t
                Thread.sleep(3_000)
            }
        }
    }

    private fun openFollowing(start: URL): HttpURLConnection {
        var u = start
        repeat(8) {
            val conn = u.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 30_000
            conn.readTimeout = 60_000
            val code = conn.responseCode
            if (code in 300..399) {
                u = URL(u, conn.getHeaderField("Location"))
                conn.disconnect()
            } else {
                check(code == 200) { "HTTP $code for $start" }
                return conn
            }
        }
        error("Too many redirects for $start")
    }

    /** Puts a catalog model on the phone the way the Models screen does, and selects it. */
    fun installModel(m: ModelInfo) {
        val mm = app.models
        m.allFiles.forEach { name -> download(m.urlOf(name), File(mm.dir(m), name)) }
        mm.rescan()
        mm.select(m)
    }

    fun waitFor(timeoutMs: Long, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(500)
        }
        throw AssertionError("Timed out after ${timeoutMs / 1000}s waiting for $what")
    }

    /** Taps a system permission dialog button if one shows up. Returns true if it tapped. */
    /**
     * The 2-core CI emulator is slow enough that Android sometimes shows "System UI isn't responding"
     * over everything. That is the emulator, not the app: tap Wait and carry on.
     */
    fun dismissSystemNotResponding(): Boolean {
        val title = device.findObject(By.textContains("isn't responding")) ?: return false
        val wait = device.findObject(By.res(java.util.regex.Pattern.compile(".*:id/aerr_wait")))
            ?: device.findObject(By.text("Wait"))
        log("dismissing: ${title.text}")
        wait?.click() ?: device.pressBack()
        device.wait(Until.gone(By.textContains("isn't responding")), 3_000)
        return true
    }

    fun answerPermission(allow: Boolean = true, timeoutMs: Long = 20_000): Boolean {
        // Any permission controller package (AOSP or Google), found by its button ids.
        val ids = if (allow) listOf("permission_allow_foreground_only_button", "permission_allow_button", "permission_allow_one_time_button")
        else listOf("permission_deny_button", "permission_deny_and_dont_ask_again_button")
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            for (id in ids) {
                val sel = By.res(java.util.regex.Pattern.compile(".*:id/$id"))
                val b = device.findObject(sel)
                if (b != null) {
                    log("permission dialog: tapping $id (${b.resourceName})")
                    b.click()
                    device.wait(Until.gone(sel), 5_000)
                    return true
                }
            }
            dismissSystemNotResponding()
            Thread.sleep(300)
        }
        return false
    }
}
