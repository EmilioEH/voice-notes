package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Sentences
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Reading with feeling: with marks made up here, and with the ones the real notes model makes. Made-up text only. */
@RunWith(AndroidJUnit4::class)
class AloudTest {
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() = E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)

    @After fun tearDown() {
        runCatching { com.emilioeh.voicenotes.diag.CrashReporter.diagnostics(app).lines().filter { "listen:" in it || "tones" in it }.takeLast(30).forEach { log("report: $it") } }
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
    }

    private val story = """
        The harbor has two entrances, and both are marked by lights. The old pipes were made of lead.
        For a while she only held him, and said nothing at all. "Get off the rocks!" someone shouted. "The tide is turning, run!"
        She will lead the way home. The wind dropped. Siobhan and the colonel waited on the quay.
        "You came back!" she cried. "After all this time, you actually came back!"
        In the morning the sun came out, and the whole town came down to see the dog who had come home.
    """.trimIndent().lines().joinToString("\n\n")

    private fun add(): Read {
        app.reads.reads.value.forEach { app.reads.delete(it.id) }
        return runBlocking { app.reads.addText(story, "The quiet pier") }
    }

    private fun listenThrough(read: Read, what: String): Long {
        val l = app.listener
        runBlocking { l.open(read.id) }
        val t0 = System.currentTimeMillis()
        l.play()
        val last = l.state.value.sentences.size - 1
        var waits = 0L; var at = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 240_000) {
            Thread.sleep(20)
            val s = l.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            val now = System.currentTimeMillis()
            if (s.waiting) waits += now - at
            at = now
            if (s.sentence == last && !s.playing) break
        }
        val s = l.state.value
        assertEquals("didn't reach the end: $s", last, s.sentence)
        val took = System.currentTimeMillis() - t0
        log("ALOUD $what: ${s.sentences.size} sentences in ${took / 1000} s, $waits ms of it waiting")
        l.close()
        return took - waits
    }

    @Test fun t01_readsWithFeeling_andWithoutIt() {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == "phonon-31m" })
        app.models.rescan()
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        val read = add()
        app.listener.setTones(true)
        val plain = listenThrough(read, "plain")
        com.emilioeh.voicenotes.listen.Said.load(app)
        app.reads.setPosition(read.id, 0, read.sentences)
        // Every tone in turn, all of them slow with long pauses, so the whole must take longer. (With fast ones
        // among them the sums can come out the same.)
        val how = listOf("soft | slow | long", "tense | slow | long", "bright | slow | long", "warm | slow | long", "serious | slow | long")
        runBlocking {
            app.aloud.work(Int.MAX_VALUE, { false }) { _, user, _ ->
                Regex("""(?m)^(\d+)\. """).findAll(user.substringAfter("Sentences:")).joinToString("\n") { "${it.groupValues[1]} | " + if ("two meanings" in user) "A" else how[it.groupValues[1].toInt() % how.size] }
            }
        }
        val feeling = listenThrough(read, "with feeling")
        assertTrue("no slower: $plain ms plain and $feeling ms with feeling", feeling - plain > 2_000)
        app.reads.setPosition(read.id, 0, read.sentences)
        // A word the person changed.
        app.reads.setSaid(read.id, "harbor", "har-boor")
        app.listener.setTones(false)
        listenThrough(read, "feeling off, one word changed")
        app.listener.setTones(true)
    }

    /** The charging work itself, with the model the phone uses (3 GB, in the emulator's 4 GB). */
    @Test fun t02_theRealModelMarksIt() {
        E2e.installModel(ModelCatalog.builtIn.first { it.id == ModelCatalog.LINKS_LLM_ID })
        app.models.rescan()
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        val read = add()
        assertTrue(app.aloud.waiting())
        val t0 = System.currentTimeMillis()
        runBlocking { app.jobs.prepareAloudNow(Int.MAX_VALUE) { false } }
        val ss = runBlocking { Sentences.of(app.reads.get(read.id)!!.blocks).first }
        val r = app.aloud.ready(read.id, ss) ?: throw AssertionError("nothing was worked out")
        log("ALOUD real model: ${ss.size} sentences in ${(System.currentTimeMillis() - t0) / 1000} s")
        ss.forEachIndexed { i, s -> log("ALOUD ${r.line(i)?.summary ?: "plain"} ${r.here[i].orEmpty()}: ${s.first}") }
        assertTrue("every sentence is plain", r.marks.isNotEmpty())
        assertTrue(!app.aloud.waiting())
    }
}
