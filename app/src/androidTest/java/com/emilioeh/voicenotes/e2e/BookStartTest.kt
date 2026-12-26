package com.emilioeh.voicenotes.e2e

import android.Manifest
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * How long a book takes to be heard: from opening it, and from a skip. The book is a made-up EPUB of
 * about 80,000 words with long sentences. Uses only what the player shows the screen, so the same test
 * runs on older versions too. The times are the emulator's, for comparing versions with each other.
 */
@RunWith(AndroidJUnit4::class)
class BookStartTest {
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() = E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)

    @After fun tearDown() {
        runCatching { com.emilioeh.voicenotes.diag.CrashReporter.diagnostics(app).lines().filter { "listen:" in it }.forEach { log("report: $it") } }
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
    }

    private val who = listOf("the ferryman", "a tired gardener", "the youngest of the cousins", "a man in a yellow hat", "the baker's sister", "an old piano teacher")
    private val did = listOf("carried a basket of wet laundry up the hill", "counted the boats in the harbor", "left the kitchen window open all night", "drew a map on the back of a receipt", "waited by the gate until the rain gave up")
    private val then = listOf("the lights of the town came on one after another", "nobody could agree on what the letter had meant", "the dog refused to walk past the empty house", "the river had already reached the second step", "someone upstairs began to practice the same four notes")
    private val end = listOf("and that was the end of the matter", "though it took most of the winter to admit it", "which surprised everyone except the cat", "as if nothing had ever been lost at all")

    private fun long(k: Int) = "By the time ${who[k % 6]} ${did[k % 5]}, ${then[(k / 2) % 5]}, and because ${who[(k + 2) % 6]} ${did[(k + 3) % 5]} as well, ${then[(k + 1) % 5]}, ${end[k % 4]}."

    private fun book(f: File) {
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="c.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            val chapters = 1..40
            put("c.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Long Ferry</dc:title></metadata><manifest>${chapters.joinToString("") { """<item id="c$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>""" }}</manifest><spine>${chapters.joinToString("") { """<itemref idref="c$it"/>""" }}</spine></package>""")
            for (c in chapters) put("c$c.xhtml", "<html><body><h2>Chapter $c</h2>" +
                (0 until 20).joinToString("") { p -> val k = c * 20 + p; "<p>${long(k)} It was a quiet day. ${long(k + 1)}</p>" } + "</body></html>")
        }
    }

    private val state get() = app.listener.state.value

    /** Milliseconds from [t0] until sentence [i] is really heard (not only the quiet before it). */
    private fun heard(i: Int, t0: Long, what: String): Long {
        val until = t0 + 420_000
        while (System.currentTimeMillis() < until) {
            val s = state
            s.error?.let { throw AssertionError("Listener error: $it") }
            if (s.sentence == i && s.playing && !s.waiting && s.level > 0.05f) {
                val ms = System.currentTimeMillis() - t0
                log("BOOKSTART $what: $ms ms to the first word of sentence $i (${ListenState.splitWords(s.sentences[i]).size} words)")
                return ms
            }
            Thread.sleep(5)
        }
        throw AssertionError("Not heard in 7 minutes: $what; ${state.copy(sentences = emptyList(), paragraphs = emptyList(), headings = emptyList())}")
    }

    private fun run(label: String) {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "kokoro-82m" })
        app.models.rescan()
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
        val f = File(app.cacheDir, "long-ferry.epub").also { book(it) }
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        val read = runBlocking { app.reads.addDocument(Uri.fromFile(f)) }
        log("book: ${read.blocks.size} blocks, ${read.words} words")
        // Pick it up in the middle, at a long sentence.
        val sentence = 601
        app.reads.setPosition(read.id, sentence, read.sentences, heard = false)
        Thread.sleep(3_000)

        var t0 = System.currentTimeMillis()
        runBlocking { app.listener.open(read.id) }
        log("BOOKSTART $label: text ready after ${System.currentTimeMillis() - t0} ms, ${state.sentences.size} sentences")
        app.listener.play()
        heard(sentence, t0, "$label open")
        Thread.sleep(2_000)
        for ((n, to) in listOf(903, 1204).withIndex()) {
            t0 = System.currentTimeMillis()
            app.listener.seek(to)
            Thread.sleep(150) // the level shown is the old sentence's until the player has moved
            heard(to, t0, "$label skip ${n + 1}")
            Thread.sleep(1_000)
        }
        // How much of the next minute and a half is silence while it catches up.
        val from = System.currentTimeMillis()
        var quiet = 0L; var stops = 0; var was = false; var last = from
        while (last - from < 90_000) {
            Thread.sleep(20)
            val now = System.currentTimeMillis()
            val w = state.waiting
            if (w) quiet += now - last
            if (w && !was) stops++
            was = w; last = now
        }
        val s = state
        log("BOOKSTART $label: then of 90 s, ${quiet / 1000} s waiting in $stops stops; reached sentence ${s.sentence}, ${s.ahead} ahead, ${s.marked} marked, script ${s.scriptOn} ${s.scriptNote ?: ""}")
        assertTrue("The reading didn't move on", s.sentence > 1204 || s.word > 0)
        // The place in the book is kept.
        app.listener.pause()
        Thread.sleep(1_500)
        val at = state.sentence
        app.reads.reload()
        assertTrue("Place not kept: ${app.reads.get(read.id)?.position}, was at $at", app.reads.get(read.id)?.position == at)
    }

    @Test fun t01_bookStart_voiceOnly() = run("voice only")

    /** The real case: the summary model is on the phone, so the script step runs too. */
    @Test fun t02_bookStart_withScript() {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "qwen35-2b" })
        run("with script")
    }
}
