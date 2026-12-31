package com.emilioeh.voicenotes.e2e

import android.Manifest
import android.content.Intent
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shell
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Voices
import com.emilioeh.voicenotes.models.ModelCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Listening (Dec 13): share a link from a browser, get a clean reading page, and hear it read
 * aloud by Kokoro in focus mode. Then the focus mode and reading page in light, dark, folded,
 * unfolded and big text.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ListenTest {

    @get:Rule val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        reset()
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        // The question about a folder is checked elsewhere; run on their own, these tests would meet it first.
        app.settings.update { copy(folderAsked = true) }
    }

    @After fun tearDown() {
        runCatching { diagnose() }
        runCatching { app.listener.close() }
        runCatching { scenario?.close() }
        reset()
    }

    private fun reset() {
        shell("cmd uimode night no")
        shell("wm size reset")
        shell("wm density reset")
        shell("settings put system font_scale 1.0")
    }

    private fun seen(text: String) = runCatching {
        compose.onAllNodesWithText(text, useUnmergedTree = true, substring = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    /**
     * Waits on the app's own state. Uses the compose clock, so the screen keeps drawing and its
     * effects keep running while we wait (a plain sleep loop freezes the screen in a compose test).
     */
    private fun waitFor(timeoutMs: Long, what: String, cond: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMs) { cond() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Timed out after ${timeoutMs / 1000}s waiting for $what")
        }
    }

    /** Lets the screen catch up, then takes the picture. */
    private fun snap(name: String) {
        runCatching { compose.waitForIdle() }
        shot(name)
    }

    private fun waitTag(tag: String, timeoutMs: Long = 30_000) {
        log("step: wait for tag '$tag'")
        try {
            compose.waitUntil(timeoutMs) {
                runCatching { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
            }
        } catch (t: Throwable) { snap("zz-no-$tag"); throw t }
    }

    private fun waitText(text: String, timeoutMs: Long = 30_000) {
        log("step: wait for '$text'")
        try { compose.waitUntil(timeoutMs) { seen(text) } } catch (t: Throwable) { snap("zz-no-text"); throw t }
    }

    /** Opens a piece from the library and presses Listen: on Today a new one can sit under the bar, and the tap would land there. */
    private fun openFromLibrary(title: String, play: Boolean = true) {
        waitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        waitTag("new-folder")
        waitText(title)
        compose.waitForIdle()
        compose.onNodeWithText(title).performClick()
        if (play) startListening()
    }

    /** From wherever a piece opened, its text or the player, to the player reading aloud. */
    private fun startListening() {
        waitFor(60_000, "the text or the player") { tagged("listen") || tagged("play") }
        if (tagged("play")) { if (!app.listener.state.value.let { it.playing || it.needsVoice }) compose.onNodeWithTag("play").performClick(); return }
        waitFor(60_000, "the text to be ready") { tagged("outline") }
        compose.onNodeWithTag("listen").performClick()
        waitTag("play")
    }

    private fun tagged(t: String) = runCatching { compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    /** What the reading threads are doing, and the end of the engine log, for when something hangs. */
    private fun diagnose() {
        Thread.getAllStackTraces().filterKeys { it.name.startsWith("listen") || it.name == "main" }.forEach { (t, st) ->
            log("thread ${t.name} ${t.state}: " + st.take(12).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        }
        com.emilioeh.voicenotes.diag.CrashReporter.diagnostics(app).lines().forEach { log("report: $it") }
        log("state: " + app.listener.state.value.copy(sentences = emptyList()))
    }

    private fun phonon() = ModelCatalog.builtIn.first { it.id == "phonon-31m" }

    private fun share(text: String, subject: String? = null): Intent =
        Intent(E2e.instr.targetContext, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /** An empty app: with recordings from other tests on Today, a piece can sit below the screen or under the bar. */
    private fun clearReads() = E2e.clearAll()

    /** Waits until what's heard moves past [from] (a sentence and word), or fails. */
    private fun waitHeardPast(from: Pair<Int, Int>, timeoutMs: Long, what: String) {
        waitFor(timeoutMs, what) {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            (s.sentence to s.word).let { it.first > from.first || (it.first == from.first && it.second > from.second) }
        }
    }

    /** Share a real web page, read it aloud with Phonon, and use the buttons. */
    @Test fun t20_shareLink_listenInFocusMode() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()

        scenario = ActivityScenario.launch(share("Worth a listen https://en.wikipedia.org/wiki/Sleep", "Sleep - Wikipedia"))
        // A shared link opens to its text, quiet.
        try { waitTag("listen", 90_000); waitTag("outline", 60_000) } catch (t: Throwable) {
            snap("20-zz-not-opened")
            val c = java.net.URL("https://en.wikipedia.org/wiki/Sleep").openConnection() as java.net.HttpURLConnection
            throw AssertionError("The shared page didn't open. The site answers ${runCatching { c.responseCode }}, asked if ${app.settings.current.folderAsked}, saved ${app.reads.reads.value.size}", t)
        }
        val read = app.reads.reads.value.firstOrNull() ?: throw AssertionError("No page saved")
        log("page: '${read.title}' from ${read.site}, ${read.blocks.size} blocks, ${read.words} words")
        read.blocks.take(8).forEach { log("block${if (it.heading) " (heading)" else ""}: ${it.text.take(160)}") }
        val all = read.blocks.joinToString("\n") { it.text }
        assertTrue("Too little text: ${read.words} words", read.words > 300)
        assertTrue("Footnote marks left in: ${Regex("\\[\\d+]").find(all)?.value}", !Regex("\\[\\d+]").containsMatchIn(all))
        assertTrue("Wikipedia menu left in", !all.contains("Jump to content"))
        snap("20-a-text-opened")
        assertTrue("Playing before Listen", !app.listener.state.value.playing)
        startListening()
        compose.waitForIdle()
        // The 2-core emulator is slow: give it room.
        // The voice loads while the text is prepared, so either can be ready first.
        waitFor(180_000, "the voice to load") { app.listener.state.value.let { it.sentences.isNotEmpty() || it.error != null } }
        app.listener.state.value.error?.let { throw AssertionError("Listener error: $it") }
        val s0 = app.listener.state.value
        log("voice ${s0.voice}, ${s0.sentences.size} sentences; first: ${s0.sentences.take(3)}")
        assertTrue("Not playing after Listen", s0.playing)
        waitHeardPast(0 to 0, 240_000, "the first words to be heard")
        Thread.sleep(1_500)
        snap("20-b-focus-playing")
        val heard = app.listener.state.value
        log("heard: sentence ${heard.sentence} word ${heard.word} '${heard.words.getOrNull(heard.word)}', level ${heard.level}, ahead ${heard.ahead}")

        // Forward 30 seconds: on to a later sentence.
        val before = app.listener.state.value.sentence
        compose.onNodeWithTag("forward").performClick()
        waitFor(10_000, "forward 30 s to move on") { app.listener.state.value.sentence > before }
        val ahead = app.listener.state.value.sentence
        waitHeardPast(ahead to 0, 240_000, "a later sentence to be heard after forward")
        log("after forward 30 s: sentence $before -> $ahead")

        // Back 15 seconds: never later than where we were.
        compose.onNodeWithTag("back").performClick()
        Thread.sleep(800)
        log("after back 15 s: sentence ${app.listener.state.value.sentence} word ${app.listener.state.value.word}")
        assertTrue("Back 15 s moved forward", app.listener.state.value.sentence <= ahead)

        // Pause, and nothing moves.
        compose.onNodeWithTag("play").performClick()
        waitFor(5_000, "pause") { !app.listener.state.value.playing }
        Thread.sleep(1_000)
        val paused = app.listener.state.value.let { it.sentence to it.word }
        Thread.sleep(3_000)
        val still = app.listener.state.value.let { it.sentence to it.word }
        assertTrue("Kept moving while paused: $paused -> $still", paused == still)
        snap("20-c-focus-paused")

        // The page shows on home, mixed in with recordings.
        E2e.device.pressBack(); Thread.sleep(800)
        waitText(read.title.take(20))
        snap("20-d-home-mixed")
    }

    /**
     * The sleep timer: set in the player, it goes on with the screen off, fades, stops, and waits where the fade
     * began. "End of chapter" stops at the next one.
     */
    @Test fun t30_sleepTimer() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        val line = listOf(
            "The tide came in twice that day.", "Nobody on the pier looked at the clock.", "By evening the boats were level with the wall.",
            "A gull walked the length of the rail.", "The lamp by the steps came on early.",
        )
        val read = Read(
            id = "rsleep", url = "", title = "The tide table", site = "", createdAt = System.currentTimeMillis(),
            blocks = listOf(Block("Morning", heading = true)) + List(8) { Block(line.joinToString(" ")) } + Block("Evening", heading = true) + List(4) { Block(line.joinToString(" ")) },
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        openFromLibrary(read.title)
        waitTag("sleep")
        waitHeardPast(0 to 0, 240_000, "the first words")
        compose.onNodeWithTag("sleep").performClick()
        waitTag("sleep-15")
        snap("30-a-choices")
        compose.onNodeWithTag("sleep-15").performClick()
        waitFor(10_000, "the timer") { app.listener.sleep.value?.minutes == 15 }
        snap("30-b-running")
        compose.onNodeWithTag("sleep").performClick()
        waitTag("sleep-longer")
        compose.onNodeWithTag("sleep-longer").performClick()
        assertTrue("5 more minutes", app.listener.sleep.value!!.let { it.minutes == 20 && it.leftMs > 19 * 60_000L })
        snap("30-c-more")
        compose.onNodeWithTag("sleep-off").performClick()
        waitFor(5_000, "the timer off") { app.listener.sleep.value == null }

        // 40 seconds left, with the screen off.
        app.listener.startSleep(com.emilioeh.voicenotes.listen.Sleep(1, 40_000))
        E2e.device.sleep()
        var fadeAt = -1
        val until = System.currentTimeMillis() + 180_000
        while (app.listener.state.value.playing && System.currentTimeMillis() < until) {
            val left = app.listener.sleep.value?.leftMs ?: 0
            if (fadeAt < 0 && left in 1 until 30_000) fadeAt = app.listener.state.value.sentence
            Thread.sleep(50)
        }
        Thread.sleep(1_000)
        val s = app.listener.state.value
        log("fade began at sentence $fadeAt, stopped at ${s.sentence} word ${s.word}, screen on ${E2e.device.isScreenOn}")
        E2e.device.wakeUp()
        shell("wm dismiss-keyguard")
        assertTrue("Still playing after the timer", !s.playing && app.listener.sleep.value == null)
        assertTrue("The fade began at $fadeAt, it waits at ${s.sentence}", kotlin.math.abs(s.sentence - fadeAt) <= 1)
        assertTrue("Its place isn't kept", app.reads.get(read.id)!!.position == s.sentence)

        // The end of the chapter.
        val evening = s.headings.lastIndexOf(true)
        app.listener.seek(evening - 3)
        app.listener.play()
        app.listener.sleepAtChapterEnd()
        waitFor(180_000, "the chapter to end") { !app.listener.state.value.playing }
        Thread.sleep(500)
        assertTrue("Stopped at ${app.listener.state.value.sentence} instead of $evening", app.listener.state.value.sentence == evening)
        assertTrue("The timer is still on", app.listener.sleep.value == null)
        // And play reads the next one, as loud as ever.
        app.listener.play()
        waitHeardPast(evening to 0, 120_000, "the next chapter")
        snap("30-d-next-chapter")
    }

    /** While the voice reads: a jump along the bar leaves a way back, and listening on there lets it go. */
    @Test fun t33_wayBackWhileListening() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        val line = "The tide came in twice that day. Not today, said Miss Plum. By evening the boats were level with the wall. A gull walked the length of the rail."
        val read = Read(
            id = "rwayback", url = "", title = "The Two Clocks", site = "", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = listOf(Block("The harbor", heading = true)) + List(20) { Block(line) },
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        openFromLibrary(read.title)
        waitTag("read-text", 60_000)
        waitHeardPast(0 to 0, 240_000, "the first words")
        val far = com.emilioeh.voicenotes.ui.WAY_BACK_MS
        fun here() = app.listener.state.value.sentence
        fun offered() = compose.onAllNodesWithTag("came-from", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            val before = here()
            compose.onNodeWithTag("progress").performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.6f, height / 2f)); up() }
            waitFor(5_000, "the way back") { offered() }
            Thread.sleep(700)
            snap("33-a-jumped")
            compose.onNodeWithTag("came-from-back").performClick()
            waitFor(5_000, "going back") { here() in before..before + 1 && !offered() }
            assertTrue("it stopped playing", app.listener.state.value.playing)
            com.emilioeh.voicenotes.ui.WAY_BACK_MS = 6_000
            compose.onNodeWithTag("progress").performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.4f, height / 2f)); up() }
            waitFor(5_000, "the way back again") { offered() }
            waitFor(120_000, "listening on to let it go") { !offered() }
            snap("33-b-listened-on")
            assertTrue(app.listener.state.value.playing)
        } finally { com.emilioeh.voicenotes.ui.WAY_BACK_MS = far; app.listener.pause() }
    }

    /** On a real screen: size, fonts, time left and the way back, in the text and in the player. */
    @Test fun t32_readingComforts() {
        clearReads()
        app.settings.update { copy(readSize = com.emilioeh.voicenotes.data.Settings.READ_SIZE, readFont = com.emilioeh.voicenotes.data.ReadFont.USUAL, timeLeft = com.emilioeh.voicenotes.data.TimeLeft.CHAPTER) }
        val line = "The tide came in twice that day. Not today, said Miss Plum. By evening the boats were level with the wall. A gull walked the length of the rail."
        fun chapter(n: String) = listOf(Block(n, heading = true)) + List(14) { Block(line) }
        val read = Read(
            id = "rcomfort", url = "", title = "The Two Clocks", site = "", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = chapter("The harbor") + chapter("Slow time") + chapter("The lamps"),
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
        waitTag("reading-left")
        val d = E2e.device
        fun swipe() { d.swipe(d.displayWidth / 2, (d.displayHeight * 0.7).toInt(), d.displayWidth / 2, (d.displayHeight * 0.3).toInt(), 40); Thread.sleep(900); compose.waitForIdle() }
        fun place() = app.reads.get(read.id)!!.position
        swipe()
        waitFor(5_000, "the place to follow") { place() > 0 }
        val here = place()
        snap("32-a-text")
        compose.onNodeWithTag("type").performClick()
        waitTag("type-choices")
        for (t in listOf("type-size-29", "type-font-literata", "type-size-15", "type-font-easy", "type-size-22")) {
            compose.onNodeWithTag(t).performClick()
            Thread.sleep(500); compose.waitForIdle()
            snap("32-b-$t")
            assertTrue("The place moved after $t: ${place()}, it was $here", place() == here)
        }
        d.pressBack()
        waitFor(5_000, "the choices to close") { compose.onAllNodesWithTag("type-choices", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("outline").performClick()
        waitTag("contents-list")
        compose.onNode(hasText("The lamps") and hasAnyAncestor(hasTestTag("contents-list")), useUnmergedTree = true).performClick()
        waitTag("came-from")
        Thread.sleep(600)
        snap("32-c-jumped")
        assertTrue(place() > here)
        compose.onNodeWithTag("came-from-back").performClick()
        waitFor(5_000, "the way back") { place() == here }
        Thread.sleep(600)
        snap("32-d-back")
        compose.onNodeWithTag("listen").performClick()
        waitTag("read-text", 60_000)
        Thread.sleep(1_500)
        snap("32-e-player")
        assertTrue("the player starts at ${app.listener.state.value.sentence}, not $here", app.listener.state.value.sentence in here..here + 1)
        app.listener.pause()
        app.settings.update { copy(readSize = com.emilioeh.voicenotes.data.Settings.READ_SIZE, readFont = com.emilioeh.voicenotes.data.ReadFont.USUAL) }
    }

    /**
     * A book comes in open at the first chapter of its own contents list, as text and without a sound. Listen
     * goes on from where it was read, Read comes back to where it was heard, and adding it again keeps all that.
     */
    @Test fun t31_readFirst_onePlace() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        val names = listOf("The Reader of Maps", "Miss Plum", "The Hat and the Glue")
        val line = "The tide came in twice that day. “Not today,” said Miss Plum. By evening the 3 boats were level with the wall. A gull walked the length of the rail."
        val f = java.io.File(app.cacheDir, "marigold.epub")
        java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
            fun put(n: String, t: String) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""")
            val ids = listOf("half", "c0", "c1", "c2")
            put("book.opf", """<package><metadata><dc:title>Marigold</dc:title><dc:creator>Ann Made-up</dc:creator></metadata><manifest><item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""" +
                ids.joinToString("") { """<item id="$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""" } + """</manifest><spine toc="toc">""" + ids.joinToString("") { """<itemref idref="$it"/>""" } + "</spine></package>")
            put("toc.ncx", "<ncx><navMap>" + (listOf("BOOKS FOR CHILDREN") + names.map { it.uppercase() }).mapIndexed { i, n -> """<navPoint><navLabel><text>$n</text></navLabel><content src="${ids[i]}.xhtml"/></navPoint>""" }.joinToString("") + "</navMap></ncx>")
            put("half.xhtml", "<html><body><p>BOOKS FOR CHILDREN</p><p>The Paper Boat</p></body></html>")
            names.forEachIndexed { i, n -> put("c$i.xhtml", "<html><body><p>$n</p>" + "<p>$line</p>".repeat(12) + "</body></html>") }
        }
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        val vm = { act: (com.emilioeh.voicenotes.ui.AppViewModel) -> Unit -> scenario!!.onActivity { act(androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java]) } }
        vm { it.importDocument(android.net.Uri.fromFile(f)) }
        waitTag("reading", 60_000)
        waitTag("outline")
        waitText(names[0])
        snap("31-a-opened")
        val book = app.reads.reads.value.first()
        assertTrue("Playing by itself", !app.listener.state.value.playing)
        assertTrue("It didn't open at the first chapter: ${book.position}", book.position > 0)

        // Read on by hand.
        val d = E2e.device
        repeat(2) { d.swipe(d.displayWidth / 2, (d.displayHeight * 0.7).toInt(), d.displayWidth / 2, (d.displayHeight * 0.3).toInt(), 40); Thread.sleep(700); compose.waitForIdle() }
        waitFor(5_000, "the place to follow the reading") { app.reads.get(book.id)!!.position > book.position }
        val read = app.reads.get(book.id)!!.position
        snap("31-b-read-on")
        compose.onNodeWithTag("listen").performClick()
        waitFor(60_000, "the player") { app.listener.state.value.let { it.readId == book.id && it.sentences.isNotEmpty() } }
        assertTrue("Listening starts at ${app.listener.state.value.sentence}, reading was at $read", app.listener.state.value.sentence in read..read + 1)
        waitHeardPast(read to 0, 240_000, "the voice to go on from there")
        waitFor(120_000, "a few sentences") { app.listener.state.value.sentence >= read + 3 }
        snap("31-c-player")
        compose.onNodeWithTag("read-text").performClick()
        waitTag("reading")
        val heard = app.listener.state.value.sentence
        assertTrue("Still playing", !app.listener.state.value.playing)
        Thread.sleep(500); compose.waitForIdle()
        snap("31-d-text-again")
        assertTrue("The text is at ${app.reads.get(book.id)!!.position}, listening was at $heard", app.reads.get(book.id)!!.position == heard)

        // The outline is the book's own list, and goes to a chapter.
        compose.onNodeWithTag("outline").performClick()
        waitTag("contents-front")
        snap("31-e-outline")
        compose.onNode(hasText(names[2]) and hasAnyAncestor(hasTestTag("contents-list")), useUnmergedTree = true).performClick()
        waitFor(10_000, "the last chapter") { app.reads.get(book.id)!!.position > heard + 5 }
        compose.waitForIdle()
        snap("31-f-chapter")
        val at = app.reads.get(book.id)!!.position

        // Left and opened again: the text, at that place.
        E2e.device.pressBack(); compose.waitForIdle()
        openFromLibrary("Marigold", play = false)
        waitTag("reading"); waitTag("outline")
        Thread.sleep(800); compose.waitForIdle()
        snap("31-g-opened-again")
        assertTrue("The place moved: ${app.reads.get(book.id)!!.position} instead of $at", app.reads.get(book.id)!!.position == at)

        // The same file again doesn't make a second book.
        vm { it.importDocument(android.net.Uri.fromFile(f)) }
        Thread.sleep(4_000); compose.waitForIdle()
        assertTrue("${app.reads.reads.value.size} books after adding it twice", app.reads.reads.value.size == 1)
        assertTrue("The place was lost", app.reads.get(book.id)!!.position == at)
    }

    /** The list of voices in the player: hear one, pick one, keep a favorite; the piece goes on in the new voice. */
    @Test fun t21_pickAVoice() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        app.listener.setVoice(Voices.DEFAULT)
        val text = "The results surprised everyone. Sales grew by forty percent, the best year so far! " +
            "But the team was worried. Costs rose too, and nobody knew why. " +
            "Then Maria found the answer. It was a billing mistake from March. ".repeat(12)
        scenario = ActivityScenario.launch(share(text, "Voice test"))
        startListening()
        waitHeardPast(0 to 0, 240_000, "the first words")
        val teddy = Voices.all.first { it.name == "Teddy" }
        compose.onNodeWithTag("voice-chip").performClick()
        waitTag("voice-list")
        snap("21-a-voices")
        compose.onNodeWithTag("voices-men").performClick()
        compose.waitForIdle()
        waitTag("voice-Teddy")
        compose.onNodeWithTag("try-Teddy").performClick()
        // The piece waits while Teddy says who he is, then goes on.
        E2e.waitFor(20_000, "Teddy to talk") { app.listener.state.value.let { it.trying == teddy.id && !it.playing } }
        E2e.waitFor(60_000, "the piece to go on") { app.listener.state.value.let { it.trying == null && it.playing } }
        assertEquals(Voices.DEFAULT, app.listener.state.value.voice)
        compose.onNodeWithTag("favorite-Teddy").performClick()
        compose.onNodeWithTag("voice-Teddy").performClick()
        compose.waitForIdle()
        snap("21-b-teddy")
        assertEquals(teddy.id, app.listener.state.value.voice)
        assertTrue("Not a favorite", teddy.id in app.listener.favorites.value)
        E2e.device.pressBack(); compose.waitForIdle()
        val at = app.listener.state.value.let { it.sentence to it.word }
        waitHeardPast(at, 120_000, "Teddy to read on")
        // Faster is heard at once: nothing is made again.
        app.listener.setSpeed(1.5f)
        val then = app.listener.state.value.let { it.sentence to it.word }
        waitHeardPast(then, 60_000, "reading faster")
        snap("21-c-reading")
        app.listener.setSpeed(1f)
        app.listener.setFavorite(teddy.id, false)
        app.listener.setVoice(Voices.DEFAULT)
        app.listener.pause()
    }

    /** The + menu: Paste text makes a reading page that plays. */
    @Test fun t25_pasteText() {
        clearReads()
        E2e.installModel(phonon())
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        compose.waitUntil(20_000) { runCatching { compose.onAllNodesWithTag("add").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
        compose.onNodeWithTag("add").performClick()
        compose.waitForIdle()
        snap("25-a-add-menu")
        compose.onNodeWithTag("add-text").performClick()
        waitTag("paste-text-field")
        compose.onNodeWithTag("paste-text-title").performTextInput("Pasted notes")
        compose.onNodeWithTag("paste-text-field").performTextInput(
            "Walk for ten minutes after lunch. It helps your blood sugar and your focus in the afternoon. Drink water first."
        )
        snap("25-b-paste-text")
        compose.onNodeWithTag("paste-text-add").performClick()
        waitText("Walk for ten minutes")
        startListening()
        waitTag("mark")
        snap("25-c-player")
        waitFor(240_000, "the pasted text to be read") {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            s.playing && !s.waiting && (s.word > 0 || s.sentence > 0)
        }
        snap("25-d-playing")
        app.listener.pause()
    }

    /** The outline: contents opened where you are, search that jumps, and the sentence kept in the middle. */
    @Test fun t26_outline() {
        clearReads()
        E2e.installModel(phonon())
        val body = (1..12).map { k -> "Paragraph $k talks about sleep and light at night. It has a second sentence for length, number $k." }
        val read = Read(
            id = "routline", url = "https://example.com/outline", title = "A long piece with chapters",
            site = "example.com", createdAt = System.currentTimeMillis(),
            blocks = listOf(Block("Morning", heading = true)) + body.take(6).map { Block(it) } +
                listOf(Block("Evening", heading = true)) + body.drop(6).map { Block(it) } +
                listOf(Block("The owl clock keeps the room dark and quiet.")),
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        openFromLibrary(read.title)
        waitTag("outline")
        waitFor(240_000, "the first words") {
            val s = app.listener.state.value
            s.error?.let { throw AssertionError("Listener error: $it") }
            s.playing && !s.waiting && (s.word > 0 || s.sentence > 0)
        }
        app.listener.pause()
        compose.waitForIdle()
        val problems = mutableListOf<String>()

        // Contents: the chapters, with the one you're in marked.
        compose.onNodeWithTag("outline").performClick()
        waitTag("contents-list")
        snap("26-a-contents")
        if (!seen("Evening")) problems += "contents: no Evening chapter"
        if (compose.onAllNodesWithTag("contents-here", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) problems += "contents: where you are isn't marked"
        compose.onNode(hasText("Evening") and hasAnyAncestor(hasTestTag("contents-list")), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        val evening = app.listener.state.value.sentences.indexOfFirst { it.startsWith("Evening") }
        waitFor(5_000, "the jump to Evening") { app.listener.state.value.sentence == evening }

        // Search: find the owl and go there.
        compose.onNodeWithTag("outline").performClick()
        waitTag("outline-search")
        compose.onNodeWithTag("outline-search").performClick()
        waitTag("outline-search-field")
        compose.onNodeWithTag("outline-search-field").performTextInput("owl clock")
        waitTag("search-result")
        snap("26-b-search")
        compose.onAllNodesWithTag("search-result").fetchSemanticsNodes().size.let { if (it != 1) problems += "search: $it results for 'owl clock'" }
        compose.onNodeWithTag("search-result").performClick()
        compose.waitForIdle()
        val owl = app.listener.state.value.sentences.indexOfFirst { it.contains("owl clock") }
        waitFor(5_000, "the jump to the owl") { app.listener.state.value.sentence == owl }

        // Marks: nothing yet.
        compose.onNodeWithTag("outline").performClick()
        waitTag("outline-marks")
        compose.onNodeWithTag("outline-marks").performClick()
        waitTag("marks-empty")
        snap("26-c-marks-empty")
        E2e.device.pressBack(); Thread.sleep(600); compose.waitForIdle()

        // Playing from the middle: the sentence being read sits near the middle of the text.
        app.listener.seek(app.listener.state.value.sentences.indexOfFirst { it.startsWith("Paragraph 8") })
        app.listener.play()
        waitFor(240_000, "playing again") { app.listener.state.value.let { it.playing && !it.waiting } }
        Thread.sleep(2_500); compose.waitForIdle()
        snap("26-d-centered")
        val pane = compose.onNodeWithTag("reading-text").fetchSemanticsNode().boundsInRoot
        val cur = compose.onAllNodesWithTag("para-current", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        log("pane $pane, current paragraph $cur")
        if (cur == null) problems += "centering: current paragraph not on screen"
        else if (cur.bottom < pane.top + pane.height * 0.2f || cur.top > pane.top + pane.height * 0.8f) problems += "centering: current paragraph at $cur in $pane"
        app.listener.pause()
        log("outline problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /** Folders: a folder and a subfolder, the way back up, and a piece moved into the subfolder. */
    @Test fun t27_folders() {
        clearReads()
        app.folders.folders.value.forEach { app.folders.delete(it.id) }
        val read = Read(
            id = "rfolder", url = "https://example.com/clients", title = "Notes on client meetings",
            site = "example.com", createdAt = System.currentTimeMillis(),
            blocks = listOf(Block("Write down what was agreed before the call ends.")),
        )
        app.reads.save(read)
        val problems = mutableListOf<String>()
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        waitText(read.title)
        snap("27-a-library")

        fun inFolder(name: String) = runCatching { compose.onNodeWithTag("page-title").assertTextEquals(name) }.isSuccess
        fun newFolder(name: String, inside: Boolean) {
            if (inside) {
                compose.onNodeWithTag("overflow").performClick()
                waitTag("menu-new-folder")
                compose.onNodeWithTag("menu-new-folder").performClick()
            } else compose.onNodeWithTag("new-folder").performClick()
            waitTag("folder-name")
            compose.onNodeWithTag("folder-name").performTextInput(name)
            compose.onNodeWithText("Create").performClick()
            compose.waitForIdle()
        }
        newFolder("Work", inside = false)
        waitTag("folder-Work")
        compose.onNodeWithTag("folder-Work").performClick()
        compose.waitUntil(10_000) { inFolder("Work") }
        if (seen(read.title)) problems += "the piece shows inside an empty folder"
        newFolder("Clients", inside = true)
        waitTag("folder-Clients")
        compose.onNodeWithTag("folder-Clients").performClick()
        compose.waitUntil(10_000) { inFolder("Clients") }
        snap("27-b-subfolder")
        val clients = app.folders.folders.value.firstOrNull { it.name == "Clients" }
        val work = app.folders.folders.value.firstOrNull { it.name == "Work" }
        if (clients?.parentId == null || clients.parentId != work?.id) problems += "Clients isn't inside Work: $clients"

        // Library on the bar goes back to the top in one tap.
        compose.onNodeWithTag("tab-library").performClick()
        waitText(read.title)

        // Move the piece into Clients with a long press.
        compose.onNodeWithTag("read-row").performTouchInput { longClick() }
        waitText("Move to folder")
        compose.onNodeWithText("Move to folder").performClick()
        waitText("Work › Clients")
        snap("27-c-move-dialog")
        compose.onNodeWithText("Work › Clients").performClick()
        compose.waitForIdle()
        waitFor(5_000, "the piece to move") { app.reads.get(read.id)?.folderId == clients?.id }
        Thread.sleep(800); compose.waitForIdle()
        if (!seen("in Clients")) problems += "the row doesn't say it's in Clients"
        compose.onNodeWithTag("chip-unfiled").performClick()
        compose.waitForIdle(); Thread.sleep(800)
        if (compose.onAllNodesWithTag("read-row").fetchSemanticsNodes().isNotEmpty()) problems += "the piece still counts as not in a folder after the move"
        compose.onNodeWithTag("chip-all").performClick()

        // Open Work, then Clients: the piece is there.
        compose.onNodeWithTag("folder-Work").performClick()
        compose.waitUntil(10_000) { inFolder("Work") }
        waitTag("folder-Clients")
        compose.onNodeWithTag("folder-Clients").performClick()
        compose.waitUntil(10_000) { inFolder("Clients") }
        runCatching { waitText(read.title, 5_000) }.onFailure { problems += "the piece isn't in Clients" }
        snap("27-d-in-clients")
        // Back goes up one level at a time.
        E2e.device.pressBack(); Thread.sleep(800); compose.waitForIdle()
        if (!inFolder("Work")) problems += "back from Clients didn't go to Work"
        log("folder problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /** Reading page and focus mode in each look and size. */
    @Test fun t22_layouts() {
        clearReads()
        E2e.installModel(phonon())
        val read = Read(
            id = "rlayout", url = "https://example.com/sleep", title = "Why we sleep less in cities, and what helps",
            site = "example.com", createdAt = System.currentTimeMillis(),
            blocks = listOf(
                Block("City nights are brighter and louder than they used to be, and both cut into sleep."),
                Block("Light and noise", heading = true),
                Block("Streetlights and screens push the body clock later by about 30 minutes, a 2024 study found."),
                Block("Keep the room below 19°C, dark, and quiet, and most people fall asleep about 12 minutes sooner."),
            ),
        )
        app.reads.save(read)
        data class V(val name: String, val dark: Boolean, val size: String?, val font: Float)
        val variants = listOf(
            V("light-folded", false, null, 1f),
            V("dark-folded", true, null, 1f),
            V("dark-folded-bigtext", true, "1080x1900", 1.3f),
            V("light-unfolded", false, "2176x1812", 1f),
            V("dark-unfolded", true, "1812x2176", 1f),
        )
        val problems = mutableListOf<String>()
        for (v in variants) {
            runCatching {
                app.listener.close()
                app.reads.save(read) // new again, so it opens to its text
                if (v.dark) shell("cmd uimode night yes")
                v.size?.let { shell("wm size $it") }
                if (v.font != 1f) shell("settings put system font_scale ${v.font}")
                Thread.sleep(2_000)
                scenario = ActivityScenario.launch(E2e.openIntent(null))
                E2e.dismissSystemNotResponding()
                compose.waitUntil(20_000) { runCatching { compose.onAllNodesWithTag("tab-today").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
                // With big text the To listen section can start below the screen: scroll to it.
                repeat(5) {
                    if (seen(read.title)) return@repeat
                    val d0 = E2e.device
                    d0.swipe(d0.displayWidth / 2, (d0.displayHeight * 0.7).toInt(), d0.displayWidth / 2, (d0.displayHeight * 0.3).toInt(), 20)
                    Thread.sleep(800); compose.waitForIdle()
                }
                waitText(read.title)
                snap("22-${v.name}-a-home")
                // Opened from the library: a new piece can be far down Today when the text is big.
                openFromLibrary(read.title, play = false)
                // A new piece opens to its text.
                waitTag("reading")
                waitTag("outline")
                snap("22-${v.name}-a1-text")
                startListening()
                waitTag("mark")
                snap("22-${v.name}-b-player")
                waitFor(240_000, "words in focus mode") {
                    val s = app.listener.state.value
                    s.error?.let { throw AssertionError("Listener error: $it") }
                    s.playing && !s.waiting && (s.word > 0 || s.sentence > 0)
                }
                Thread.sleep(1_200)
                snap("22-${v.name}-c-focus")
                app.listener.pause()
                // Every big button on screen.
                for (tag in listOf("back", "play", "forward")) {
                    val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                    val root = compose.onNodeWithTag("voice").fetchSemanticsNode().layoutInfo.coordinates.size
                    log("${v.name}: $tag at $b")
                    if (b.width < 40f || b.height < 40f) problems += "${v.name}: $tag is ${b.width}x${b.height}"
                    if (root.width > 0 && b.right > E2e.device.displayWidth + 1) problems += "${v.name}: $tag off screen"
                }
                // Paused: the outline button is there to move through the piece.
                Thread.sleep(800); compose.waitForIdle()
                snap("22-${v.name}-d-paused")
                if (compose.onAllNodesWithTag("outline").fetchSemanticsNodes().isEmpty()) problems += "${v.name}: no outline button"
                if (compose.onAllNodesWithTag("word-focus", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) problems += "${v.name}: no colored focus letter"
                if (compose.onAllNodesWithTag("reading-text").fetchSemanticsNodes().isEmpty()) problems += "${v.name}: no text in the player"
                // Focus mode: no text, no voice chip, bigger buttons, all on screen.
                val playBefore = compose.onNodeWithTag("play").fetchSemanticsNode().boundsInRoot.width
                compose.onNodeWithTag("focus-toggle").performClick()
                Thread.sleep(1_800); compose.waitForIdle()
                snap("22-${v.name}-e-focus-mode")
                if (compose.onAllNodesWithTag("reading-text").fetchSemanticsNodes().isNotEmpty()) problems += "${v.name}: text still shows in focus mode"
                if (compose.onAllNodesWithTag("voice-chip").fetchSemanticsNodes().isNotEmpty()) problems += "${v.name}: voice chip still shows in focus mode"
                val playAfter = compose.onNodeWithTag("play").fetchSemanticsNode().boundsInRoot.width
                if (playAfter <= playBefore) problems += "${v.name}: play didn't grow in focus mode ($playBefore -> $playAfter)"
                if (compose.onAllNodesWithTag("outline").fetchSemanticsNodes().isEmpty()) problems += "${v.name}: no outline button in focus mode"
                for (tag in listOf("focus-toggle", "back", "play", "forward", "speed", "record-note", "mark", "outline")) {
                    val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                    if (b.right > E2e.device.displayWidth + 1 || b.bottom > E2e.device.displayHeight + 1 || b.left < -1 || b.top < -1)
                        problems += "${v.name}: $tag off screen in focus mode ($b)"
                }
                compose.onNodeWithTag("focus-toggle").performClick()
                Thread.sleep(1_200); compose.waitForIdle()
                if (compose.onAllNodesWithTag("reading-text").fetchSemanticsNodes().isEmpty()) problems += "${v.name}: text didn't come back after focus mode"
            }.onFailure {
                problems += "${v.name}: ${it.javaClass.simpleName}: ${it.message?.take(200)}"
                runCatching { snap("zz-failed-t22-${v.name}") }
            }
            runCatching { app.listener.close() }
            runCatching { scenario?.close() }
            reset()
            Thread.sleep(1_500)
        }
        log("listen layout problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    // ------------------------------------------------------------ round 2: files, moments, notes

    /** A 4-page paper drawn into a real PDF, with a running header, page numbers, footnotes and references. */
    private fun makePdf(f: java.io.File) {
        val pages = listOf(
            listOf("THE JOURNAL OF SLEEP RESEARCH", "Effects of naps on alertness", "Ana Ruiz and Ben Lee", "Abstract",
                "Short naps improve alertness in adults. We studied 120 people over 3 weeks and found that a 20-",
                "minute nap restored performance for up to 4 hours. Longer naps caused grogginess.",
                "1 Introduction",
                "Sleep loss is common in modern life (Smith et al., 2019; Lee and Kim, 2020). Many workers sleep less",
                "than 7 hours a night [1], [2-4]. This paper looks at how naps help.", "1"),
            listOf("THE JOURNAL OF SLEEP RESEARCH",
                "Naps were taken in a quiet room at 2 PM. Each person rested for 10, 20 or 40 minutes and then took a",
                "reaction time test. The results were clear and consistent across all groups in the",
                "study.", "2 Results",
                "The 20-minute group did best overall. Reaction times improved by 15% compared with no nap.",
                "1 Participants were paid for their time.", "2 The room was kept at 20 degrees.", "Page 2 of 4"),
            listOf("THE JOURNAL OF SLEEP RESEARCH", "3 Discussion",
                "These findings suggest a short nap is a simple tool for workers who feel tired in the afternoon. It is",
                "cheap and easy to fit into a work day.", "3"),
            listOf("THE JOURNAL OF SLEEP RESEARCH", "References",
                "Smith, J. (2019). Sleep and work. Sleep Journal, 12, 1-10.",
                "Lee, A., and Kim, B. (2020). Naps. Rest, 4, 5-9.", "4"),
        )
        val doc = android.graphics.pdf.PdfDocument()
        val paint = android.graphics.Paint().apply { textSize = 11f; isAntiAlias = true }
        pages.forEachIndexed { i, lines ->
            val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(612, 792, i + 1).create())
            var y = 60f
            lines.forEachIndexed { k, line ->
                if (k == lines.lastIndex) y = 760f // the page number or note at the foot
                if (line.matches(Regex("^\\d .*")) && line.length < 60 && k >= lines.size - 3) y = maxOf(y, 700f + 14f * (k - (lines.size - 3)))
                page.canvas.drawText(line, 50f, y, paint)
                y += 16f
            }
            doc.finishPage(page)
        }
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
    }

    /** A small EPUB book: a cover left out of reading order, two chapters with a footnote, and notes at the end. */
    private fun makeEpub(f: java.io.File) {
        java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Sleep Book</dc:title><dc:creator>Ana Ruiz</dc:creator></metadata><manifest><item id="c0" href="text/cover.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/><item id="n" href="text/notes.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c0" linear="no"/><itemref idref="c1"/><itemref idref="c2"/><itemref idref="n"/></spine></package>""")
            put("OEBPS/text/cover.xhtml", "<html><body><p>Cover page text that should be skipped.</p></body></html>")
            put("OEBPS/text/ch1.xhtml", """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><h1>The Sleep Book</h1><h2>Chapter 1: Why we sleep</h2><p>Adults need about 7 to 9 hours of sleep each night.<a epub:type="noteref" href="notes.xhtml#n1"><sup>1</sup></a> Most get less (Smith et al., 2019).</p><span epub:type="pagebreak" id="p2">2</span><p>Sleep helps the brain clear waste [3]. It also stores memories from the day.</p></body></html>""")
            put("OEBPS/text/ch2.xhtml", """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><h2>Chapter 2: Naps</h2><p>A short nap of 20 minutes can restore alertness for a few hours.</p><aside epub:type="footnote"><p>1. This is a footnote and should vanish.</p></aside></body></html>""")
            put("OEBPS/text/notes.xhtml", "<html><body><h2>Notes</h2><p>1. Smith, J. Sleep. Journal of things, 2019.</p></body></html>")
        }
    }

    /** PDF and EPUB files come in clean, ready to read aloud. */
    @Test fun t23_pdfAndEpub() {
        clearReads()
        val dir = java.io.File(app.cacheDir, "e2e-docs").apply { deleteRecursively(); mkdirs() }
        val pdf = java.io.File(dir, "naps.pdf").also { makePdf(it) }
        val epub = java.io.File(dir, "sleep-book.epub").also { makeEpub(it) }
        log("pdf ${pdf.length()} bytes, epub ${epub.length()} bytes")

        val p = kotlinx.coroutines.runBlocking { app.reads.addDocument(android.net.Uri.fromFile(pdf)) }
        log("pdf: '${p.title}' / ${p.site}, ${p.blocks.size} blocks")
        p.blocks.forEach { log("pdf block${if (it.heading) " (heading)" else ""}: ${it.text}") }
        val pt = p.blocks.joinToString("\n") { it.text }
        val problems = mutableListOf<String>()
        if (!pt.contains("20-minute nap restored")) problems += "PDF: split word not joined"
        if (!pt.contains("This paper looks at how naps help")) problems += "PDF: introduction missing"
        if (!pt.contains("cheap and easy")) problems += "PDF: discussion missing"
        for (bad in listOf("JOURNAL OF SLEEP", "Participants were paid", "Page 2", "Smith, J. (2019)", "et al", "[1]")) {
            if (pt.contains(bad)) problems += "PDF: '$bad' left in"
        }
        if (p.site != "PDF") problems += "PDF: site '${p.site}'"

        val e = kotlinx.coroutines.runBlocking { app.reads.addDocument(android.net.Uri.fromFile(epub)) }
        log("epub: '${e.title}' / ${e.site}, ${e.blocks.size} blocks")
        e.blocks.forEach { log("epub block${if (it.heading) " (heading)" else ""}: ${it.text}") }
        val et = e.blocks.joinToString("\n") { it.text }
        if (e.title != "The Sleep Book") problems += "EPUB: title '${e.title}'"
        if (e.blocks.count { it.heading } != 2) problems += "EPUB: ${e.blocks.count { it.heading }} headings"
        for (bad in listOf("Cover page", "footnote", "Journal of things", "et al", "[3]")) {
            if (et.contains(bad)) problems += "EPUB: '$bad' left in"
        }

        val pages = p.blocks.map { it.page }.distinct()
        log("pdf pages on blocks: $pages")
        if (pages.none { it > 1 }) problems += "PDF: no page numbers kept"

        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        snap("23-a-home-files")
        openFromLibrary(p.title)
        waitTag("outline")
        app.listener.pause()
        snap("23-b-pdf-player")
        compose.onNodeWithTag("outline").performClick()
        waitTag("contents-list")
        if (compose.onAllNodesWithTag("contents-pages").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("contents-pages").performClick()
            compose.waitForIdle()
        }
        snap("23-c-pdf-outline")
        log("document problems: $problems")
        assertTrue("Problems: $problems", problems.isEmpty())
    }

    /** A phone without the voice: the piece says so, settings gets it, and the open piece can play right after. */
    @Test fun t28_noVoice_getItInSettings_thenPlay() {
        clearReads()
        app.models.delete(phonon())
        val read = Read(
            id = "rvoice", url = "", title = "The tide table", site = "", createdAt = System.currentTimeMillis(),
            blocks = listOf(Block("The tide came in twice that day. Nobody on the pier looked at the clock."), Block("By evening the boats were level with the wall.")),
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        openFromLibrary(read.title)
        waitTag("get-voice")
        snap("28-a-no-voice")
        // Deleted while the piece was open, and offered again, is the same state; now the way he'd look for it.
        E2e.device.pressBack(); compose.waitForIdle()
        waitTag("tab-library")
        compose.onNodeWithTag("overflow").performClick()
        waitTag("menu-settings")
        compose.onNodeWithTag("menu-settings").performClick()
        waitTag("settings-listening")
        compose.onNodeWithTag("settings-listening").performClick()
        waitTag("pick-voice")
        snap("28-b-settings")
        compose.onNodeWithText("Download").performClick()
        Thread.sleep(1_500)
        snap("28-c-downloading")
        waitFor(300_000, "the voice to download") {
            app.models.downloads.value[phonon().id]?.failed?.let { throw AssertionError("Download failed: $it") }
            phonon().id in app.models.installed.value
        }
        snap("28-d-downloaded")
        // The same piece, still the one that's open in the player.
        assertTrue("The open piece didn't notice the voice", app.listener.state.value.let { it.readId == read.id && !it.needsVoice })
        repeat(2) { E2e.device.pressBack(); compose.waitForIdle() }
        openFromLibrary(read.title)
        waitTag("play")
        if (!app.listener.state.value.playing) compose.onNodeWithTag("play").performClick()
        waitHeardPast(0 to 0, 240_000, "the first words after the download")
        snap("28-e-playing")

        // Deleted while it plays: it stops and offers the voice again, from the big button too.
        app.models.delete(phonon())
        waitTag("get-voice")
        assertTrue("Still playing without the voice", !app.listener.state.value.playing)
        compose.onNodeWithTag("play").performClick()
        waitFor(300_000, "the voice to come back") { !app.listener.state.value.needsVoice }
        snap("28-f-back")
    }

    /** On a real screen: a line is highlighted and noted in the text, and the player keeps one and records a note about it. */
    /** Taps on headphones, sent the way the phone passes them on, with the app away from the screen. */
    @Test fun t34_headphoneTaps() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        val read = Read(
            id = "rtaps", url = "", title = "The harbor log", site = "Ann Made-up", createdAt = System.currentTimeMillis(), view = Read.PLAYER,
            blocks = List(12) { Block("Part ${it + 1} of the log is about ropes and knots. It says how each one was tied that winter, and by whom. Most of them held until the spring.") },
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
        startListening()
        waitHeardPast(1 to 4, 240_000, "the second sentence")
        val l = app.listener
        fun moments() = app.reads.get(read.id)!!.moments
        E2e.shell("cmd media_session dispatch next")
        waitFor(10_000, "the line to be highlighted") { moments().size == 1 }
        log("two taps: kept '${moments().single().text}' at sentence ${l.state.value.sentence}, word ${l.state.value.word}")
        assertTrue("It stopped reading", l.state.value.playing)
        Thread.sleep(500)
        snap("34-a-two-taps")

        E2e.device.pressHome()
        Thread.sleep(1_500)
        E2e.shell("cmd media_session dispatch play-pause")
        E2e.waitFor(10_000, "one tap to pause") { !l.state.value.playing }
        E2e.shell("cmd media_session dispatch play-pause")
        E2e.waitFor(20_000, "one tap to go on") { l.state.value.playing }
        E2e.waitFor(240_000, "a few sentences") { l.state.value.sentence >= 7 }
        val from = l.state.value.sentence
        E2e.shell("cmd media_session dispatch previous")
        E2e.waitFor(10_000, "three taps to go back") { l.state.value.sentence < from }
        log("three taps: from sentence $from to ${l.state.value.sentence}")
        assertTrue(l.state.value.playing)
        // The headphones come off: it goes quiet.
        E2e.shell("cmd media_session dispatch pause")
        E2e.waitFor(10_000, "a pause") { !l.state.value.playing }
        l.close()
    }

    /** A line highlighted with a tap shows as the person's own on Insights and Today, and leads back to its place. */
    @Test fun t36_insightFromAHighlight() {
        clearReads()
        val stone = "He laid one stone a day and never two."
        val read = Read(
            id = "rwall", url = "", title = "The slow village", site = "Ann Made-up", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = List(30) { if (it == 1) Block(stone) else Block("Part ${it + 1} of the story is about rain and roofs. Nobody was in a hurry that year.") },
        )
        val other = read.copy(id = "rinvest", title = "Why small deposits win", blocks = listOf(Block("A modest amount added every month ends up larger than a big deposit made ten years later.")))
        app.reads.save(read); app.reads.save(other)
        fun point(src: String, t: String, q: String, b: Int, mine: Boolean) = org.json.JSONObject().put("s", src).put("t", t).put("q", q).put("at", -1).put("b", b).apply { if (mine) put("m", true) }
        val link = org.json.JSONObject()
            .put("a", point("read:rwall", "A little work every day holds better than a lot at once.", stone, 1, true))
            .put("b", point("read:rinvest", "Small monthly amounts beat one big deposit made later.", "A modest amount added every month", 0, false))
            .put("tag", "steady small steps outlast one big push").put("tagB", "").put("score", 4.7).put("why", "One wall and one account, each built a little at a time.")
        val file = java.io.File(app.filesDir, "connections/links.json").apply { parentFile?.mkdirs() }
        file.writeText(
            org.json.JSONObject().put("v", com.emilioeh.voicenotes.data.Connections.VERSION).put("madeAt", System.currentTimeMillis())
                .put("links", org.json.JSONArray().put(link)).put("maybe", org.json.JSONArray()).toString(),
        )
        app.connections.reload()
        fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            assertTrue("nothing is highlighted yet", app.connections.shown().isEmpty())
            scenario = ActivityScenario.launch(E2e.openIntent(null))
            waitTag("tab-library")
            scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
            waitTag("reading-left")
            compose.onNodeWithText(stone).performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.3f, 20f)); up() }
            waitTag("pick-highlight")
            compose.onNodeWithTag("pick-highlight").performClick()
            waitFor(5_000, "the highlight") { app.reads.get(read.id)!!.moments.size == 1 }
            scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].showTab(com.emilioeh.voicenotes.ui.Tab.TODAY) }
            waitTag("hero-link")
            Thread.sleep(800)
            snap("36-a-today")
            compose.onNodeWithTag("hero-link").performClick()
            waitTag("link-card")
            waitFor(10_000, "their own line") { has("link-marked") }
            Thread.sleep(800)
            snap("36-b-insight")
            compose.onAllNodesWithTag("link-marked", useUnmergedTree = true)[0].performTouchInput { down(center); up() }
            waitTag("reading-left")
            Thread.sleep(1_200)
            snap("36-c-the-line")
        } finally { file.delete(); app.connections.reload() }
    }

    /** Two pages on an open phone, in a long book: how fast it opens and turns, and folding and unfolding halfway through. */
    @Test fun t37_twoPages() {
        clearReads()
        app.settings.update { copy(readSize = com.emilioeh.voicenotes.data.Settings.READ_SIZE, readFont = com.emilioeh.voicenotes.data.ReadFont.USUAL, twoPages = true) }
        val said = "The tide came in twice that day. Not today, said Miss Plum, and she wound the second clock. By evening the boats were level with the wall, and a gull walked the length of the rail."
        fun chapter(n: Int) = listOf(Block("Chapter $n", heading = true)) + List(150) { Block("$said It was the ${it + 1}th line of the log for chapter $n. $said") }
        val read = Read(
            id = "rpages", url = "", title = "The Two Clocks", site = "Ann Made-up", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = (1..8).flatMap { chapter(it) }, contents = (0 until 8).map { com.emilioeh.voicenotes.listen.Chapter("Chapter ${it + 1}", it * 151) }, position = 3 * 151 * 6,
        )
        app.reads.save(read)
        fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun place() = app.reads.get(read.id)!!.position
        // Under a test the screen only moves on while something waits for it.
        fun live(ms: Long) { val until = System.currentTimeMillis() + ms; compose.waitUntil(ms + 5_000) { System.currentTimeMillis() >= until } }
        fun until(what: String, ok: () -> Boolean) = try { compose.waitUntil(15_000) { ok() } } catch (e: Throwable) { throw AssertionError("Never: $what, at ${place()}", e) }
        try {
            shell("wm size 2176x1812"); Thread.sleep(1_500)
            scenario = ActivityScenario.launch(E2e.openIntent(null))
            waitTag("tab-library")
            var t = System.currentTimeMillis()
            scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
            waitTag("page-left")
            log("two pages: open after ${System.currentTimeMillis() - t} ms, in a book of ${read.blocks.sumOf { b -> b.text.split(' ').size }} words")
            live(3_500)
            snap("37-a-open")
            val from = place()
            compose.onNodeWithTag("page-next").performClick()
            until("the next page") { place() > from }
            live(1_500)
            // A real finger, slowly: the picture is taken while the page is in the air.
            val w = E2e.device.displayWidth
            val h = E2e.device.displayHeight
            shell("dumpsys gfxinfo ${app.packageName} reset")
            val here = place()
            val drag = Thread { shell("input swipe ${w * 8 / 10} ${h / 2} ${w / 4} ${h / 2} 2500") }.also { it.start() }
            live(1_700)
            shot("37-b-turning")
            drag.join()
            until("the page after") { place() > here }
            repeat(6) { shell("input swipe ${w * 7 / 10} ${h / 2} ${w * 4 / 10} ${h / 2} 120"); live(900) }
            val moved = place()
            assertTrue("six swipes turned it: $here to $moved", moved > here)
            shell("dumpsys gfxinfo ${app.packageName}").lines().filter { "Janky" in it || "percentile" in it || "Total frames" in it }.take(8).forEach { log("turning: ${it.trim()}") }

            // A line highlighted, then folded, and opened again.
            val left = compose.onNodeWithTag("page-left").fetchSemanticsNode()
            shell("input tap ${(left.positionInRoot.x + left.size.width / 2).toInt()} ${h / 2}")
            waitTag("pick-highlight")
            snap("37-c-picked")
            compose.onNodeWithTag("pick-highlight").performClick()
            until("the highlight") { app.reads.get(read.id)!!.moments.size == 1 }
            live(500)
            val at = place()
            shell("wm size reset")
            until("one page when it's folded") { has("reading") && !has("page-left") }
            live(1_500)
            snap("37-d-folded")
            assertEquals("the place, folded", at, place())
            shell("wm size 2176x1812")
            waitTag("page-left")
            live(1_500)
            assertEquals("the place, open again", at, place())
            snap("37-e-open-again")
            t = System.currentTimeMillis()
            compose.onNodeWithTag("type").performClick(); waitTag("type-two")
            snap("37-f-choices")
        } finally { shell("wm size reset"); app.settings.update { copy(twoPages = true) } }
    }

    /** A phone call (made by .github/e2e/run.sh when it reads the line logged here) pauses reading, and it goes on after. */
    @Test fun t35_phoneCallAndWordMeaning() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        val read = Read(
            id = "rcall", url = "", title = "The harbor log", site = "Ann Made-up", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = List(20) { Block("Part ${it + 1} of the log is about ropes and knots. It says how each one was tied that winter, and by whom. Most of them held until the spring.") },
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
        waitTag("reading-left")
        // Hold a word in the text.
        compose.onNodeWithText(read.blocks[1].text).performTouchInput { longClick(androidx.compose.ui.geometry.Offset(width * 0.75f, 20f)) }
        waitTag("word-card")
        Thread.sleep(600)
        snap("35-a-meaning")
        assertTrue("No meaning", compose.onAllNodesWithTag("word-meaning", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("word-said").performClick()
        waitTag("word-sheet")
        Thread.sleep(800)
        snap("35-b-said")
        E2e.device.pressBack()
        waitFor(10_000, "the sheet to close") { !tagged("word-sheet") }

        startListening()
        waitHeardPast(1 to 2, 240_000, "the second sentence")
        val l = app.listener
        log("PLEASE CALL")
        E2e.waitFor(60_000, "the call to pause it") { !l.state.value.playing }
        val at = l.state.value.sentence
        log("paused by the call at sentence $at, the phone's audio is in mode ${app.getSystemService(android.media.AudioManager::class.java).mode}")
        snap("35-c-ringing")
        Thread.sleep(3_000)
        assertTrue("It went on during the call", !l.state.value.playing && l.state.value.sentence == at)
        E2e.waitFor(60_000, "it to go on after the call") { l.state.value.playing }
        E2e.waitFor(60_000, "the next sentence") { l.state.value.sentence > at }
        l.close()
    }

    @Test fun t24_highlightAndNote() {
        clearReads()
        E2e.installModel(phonon())
        app.models.rescan()
        val read = Read(
            id = "rmoment", url = "https://example.com/naps", title = "A short nap helps more than coffee",
            site = "example.com", createdAt = System.currentTimeMillis(), view = Read.TEXT,
            blocks = listOf(
                Block("A short nap of about 20 minutes lifts alertness for hours. Longer naps leave people groggy."),
                Block("How to nap", heading = true),
                Block("Lie down after lunch, set a timer, and keep the room dark. Even resting with closed eyes helps."),
            ),
        )
        app.reads.save(read)
        scenario = ActivityScenario.launch(E2e.openIntent(null))
        waitTag("tab-library")
        scenario!!.onActivity { androidx.lifecycle.ViewModelProvider(it)[com.emilioeh.voicenotes.ui.AppViewModel::class.java].openRead(read.id) }
        waitTag("reading-left")
        fun moments() = app.reads.get(read.id)!!.moments

        // In the text: tap a line, highlight it, then write a note about it.
        compose.onNodeWithText(read.blocks[2].text).performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.3f, 20f)); up() }
        waitTag("pick-bar")
        Thread.sleep(500)
        snap("24-a-picked")
        compose.onNodeWithTag("pick-highlight").performClick()
        waitFor(5_000, "the highlight") { moments().size == 1 }
        assertEquals("Lie down after lunch, set a timer, and keep the room dark.", moments().single().text)
        compose.onNodeWithText(read.blocks[2].text).performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.3f, 20f)); up() }
        waitTag("pick-remove")
        compose.onNodeWithTag("pick-note").performClick()
        waitTag("note-text")
        compose.onNodeWithTag("note-text").performTextInput("Try this on Sunday.")
        Thread.sleep(700)
        snap("24-b-note-typed")
        compose.onNodeWithTag("note-save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor(5_000, "the note") { moments().single().note == "Try this on Sunday." }
        Thread.sleep(1_200)
        snap("24-c-highlighted")

        // In the player: keep the line being read, which isn't that one.
        compose.onNodeWithText(read.blocks[0].text).performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.3f, 20f)); up() }
        waitTag("pick-highlight")
        Thread.sleep(500)
        compose.onNodeWithTag("pick-listen").performClick()
        waitTag("mark")
        waitHeardPast(0 to 3, 240_000, "the first words")
        compose.onNodeWithTag("mark").performClick()
        waitFor(10_000, "the line to be highlighted") { moments().size == 2 }
        val m = moments().last()
        log("highlight: sentence ${m.sentence}, '${m.text}'")
        assertTrue("Not a line of the page: ${m.text}", read.blocks.any { it.text.contains(m.text) } && m.text.length < 80)
        Thread.sleep(700)
        snap("24-d-player")

        // A note said out loud, about the line it's on.
        compose.onNodeWithTag("record-note").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitTag("note-say")
        assertTrue("Still playing while noting", !app.listener.state.value.playing)
        compose.onNodeWithTag("note-say").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        E2e.waitFor(20_000, "the note recording to start") { com.emilioeh.voicenotes.work.RecordingService.state.value.active }
        Thread.sleep(4_000)
        compose.waitForIdle()
        assertTrue("Playing while recording", !app.listener.state.value.playing)
        snap("24-e-recording-note")
        compose.onNodeWithTag("record-stop").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        E2e.waitFor(30_000, "the note to be linked") {
            moments().any { it.noteId != null } && !com.emilioeh.voicenotes.work.RecordingService.state.value.active
        }
        val noted = moments().first { it.noteId != null }
        log("note: ${noted.noteId} on '${noted.text.take(60)}'; recording: ${app.store.get(noted.noteId!!)?.title}")
        assertTrue("The note's recording wasn't saved", app.store.get(noted.noteId!!) != null)
        waitTag("mark", 20_000) // back in the player

        // The outline lists them, with their notes. The recording opens from there.
        app.listener.pause()
        compose.waitForIdle()
        compose.onNodeWithTag("outline").performClick()
        waitTag("outline-marks")
        compose.onNodeWithTag("outline-marks").performClick()
        waitTag("marks-list")
        Thread.sleep(700)
        snap("24-f-highlights")
        compose.onNodeWithTag("moment-note", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        Thread.sleep(1_500)
        snap("24-g-note-opened")
    }
}
