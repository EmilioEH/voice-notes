package com.emilioeh.voicenotes

import android.Manifest
import android.content.Intent
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.data.Connections
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.WrittenRecap
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.ui.AppViewModel
import com.emilioeh.voicenotes.ui.Screen
import com.emilioeh.voicenotes.ui.Tab
import com.emilioeh.voicenotes.ui.phoneDay
import com.emilioeh.voicenotes.work.RecorderUiState
import com.emilioeh.voicenotes.work.RecordingService
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

internal const val PICTURES = "build/outputs/roborazzi"
internal const val FOLDED = "w480dp-h758dp"
internal const val OPEN = "w942dp-h711dp"

/** The app with made-up content in it, on a clock the checks move by hand. */
@OptIn(ExperimentalRoborazziApi::class)
abstract class HomeStage {
    @get:Rule val compose = createEmptyComposeRule()

    protected val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()
    protected lateinit var vm: AppViewModel

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
        compose.mainClock.autoAdvance = false
        forgetOldApp()
    }

    // ---- made-up content

    protected fun at(daysAgo: Long, hour: Int, minute: Int): Long =
        LocalDate.now().minusDays(daysAgo).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    protected fun note(c: VoiceNotesApp, title: String, whenMs: Long, minutes: Int, folder: String?, people: List<String>, overview: String, todos: String = ""): Recording {
        val rec = c.store.create(title, "recorded", "wav", createdAt = whenMs, titleBy = Recording.TITLE_AI)
        c.store.save(rec.copy(durationMs = minutes * 60_000L, folderId = folder))
        c.store.saveTranscript(rec.id, List(maxOf(1, people.size)) { Segment(it * 4_000L, it * 4_000L + 4_000, "Made-up words.", it) }, model = "seeded", language = "en")
        c.store.saveSpeakerNames(rec.id, people.withIndex().associate { (i, n) -> i to n })
        c.store.saveOutput(rec.id, OutputType.SUMMARY, "## Overview\n$overview\n\n## Key points\n- ${overview.substringBefore('.')}")
        if (todos.isNotEmpty()) c.store.saveOutput(rec.id, OutputType.TODOS, todos)
        return c.store.get(rec.id)!!
    }

    protected fun clear(c: VoiceNotesApp) {
        savesToATestFolder(c)
        c.store.recordings.value.forEach { c.store.delete(it.id) }
        c.folders.folders.value.forEach { c.folders.delete(it.id) }
        c.reads.reads.value.forEach { c.reads.delete(it.id) }
        File(c.filesDir, "recaps").listFiles()?.forEach { it.delete() }
        File(c.filesDir, "connections/links.json").delete()
        c.connections.reload()
        c.getSharedPreferences("links_seen", 0).edit().clear().commit()
    }

    /** The speech and summary models count as downloaded, or not. */
    protected fun models(c: VoiceNotesApp, there: Boolean) {
        val all = c.models.models.value
        listOf(com.emilioeh.voicenotes.models.ModelKind.WHISPER, com.emilioeh.voicenotes.models.ModelKind.LLM).forEach { kind ->
            val m = all.first { it.kind == kind }
            if (there) m.allFiles.forEach { File(c.models.dir(m), it).apply { parentFile?.mkdirs(); if (!exists()) writeText("test") } }
            else all.filter { it.kind == kind }.forEach { c.models.dir(it).deleteRecursively() }
        }
        c.models.rescan()
    }

    protected fun seed(c: VoiceNotesApp, link: Boolean = true, quiet: Boolean = false, longNames: Boolean = false) {
        clear(c)
        models(c, true)
        val garden = c.folders.create(if (longNames) "Everything about the vegetable garden and the compost" else "Garden")
        Thread.sleep(3); val street = c.folders.create(if (longNames) "Neighborhoodassociationmeetings" else "Street projects")
        Thread.sleep(3); c.folders.create("Swimming")
        Thread.sleep(3); c.folders.create("Books")
        Thread.sleep(3); c.folders.create(if (longNames) "Work, clients and planning" else "Work")
        Thread.sleep(3); c.folders.create("Seeds", garden.id)
        Thread.sleep(3); c.folders.create("Permits", street.id)
        val tag = if (longNames) " and everything we said about it afterwards on the way home" else ""
        val shed = note(c, "Shed ideas$tag", at(1, 8, 40), 6, garden.id, listOf("Sam"), "Turning the shed into a workshop, starting with shelves on the long wall.")
        note(c, "What the swim coach said", at(1, 7, 15), 3, null, listOf("Sam"), "Breathe out under water and slow the kick down.")
        note(
            c, "Call with the hardware store", at(1, 16, 10), 12, street.id, listOf("Sam", "Theo"),
            "Sam and Theo agreed the street should share one set of tools.",
            if (quiet) "" else "- [ ] Send Theo the drill sizes (who: Sam; by: tomorrow)\n- [ ] Ask Priya about the bench price (who: Sam)\n- [ ] Measure the corner spot (who: Theo)\n- [ ] Look for a ladder (who: Sam)",
        )
        note(c, "Block meeting about the bench", at(2, 18, 30), 48, street.id, listOf("Sam", "Priya", "Theo"), "The block meeting picked the corner spot for the bench.")
        note(c, "Measuring the raised beds", at(4, 10, 5), 4, garden.id, listOf("Sam"), "Two beds are 4 by 8 feet and one is shorter.")
        val words = List(150) { "layer" }.joinToString(" ")
        val compost = Read("compost", "", if (longNames) "A short history of compost, soil and the people who turned it by hand" else "A short history of compost", "", at(1, 9, 0), List(15) { Block(words) }, position = if (quiet) 0 else 57, sentences = if (quiet) 0 else 101, folderId = garden.id, heardDays = if (quiet) emptyList() else listOf(LocalDate.now().minusDays(1).toEpochDay()))
        c.reads.save(compost)
        c.reads.save(Read("float", "", "Learning to float", "", at(2, 9, 0), List(200) { Block(words) }))
        c.recaps.save(
            LocalDate.now().minusDays(1),
            WrittenRecap("You and Theo agreed the street should share one set of tools, starting with a ladder. The bench is waiting on a price.", 1, System.currentTimeMillis(), "seeded"),
        )
        if (link) {
            fun point(src: String, t: String, q: String, ms: Long, b: Int) = JSONObject().put("s", src).put("t", t).put("q", q).put("at", ms).put("b", b)
            val l = JSONObject().put("a", point("rec:${shed.id}", "One shelf this month, one next month.", "One shelf at a time.", 1_000, -1))
                .put("b", point("read:compost", "Each layer was thin. The pile was not.", "Each layer was thin.", -1, 0))
                .put("tag", if (longNames) "small and steady additions over a long time end up doing nearly all of the heavy lifting" else "small additions do the heavy lifting")
                .put("tagB", "adding a little at a time").put("score", 0.7).put("why", "Both grow a little at a time.")
            File(c.filesDir, "connections/links.json").apply { parentFile?.mkdirs() }.writeText(
                JSONObject().put("v", Connections.VERSION).put("madeAt", System.currentTimeMillis()).put("links", JSONArray().put(l)).put("maybe", JSONArray()).toString(),
            )
            c.connections.reload()
        }
    }

    // ---- steps

    /** The pages are worked out off the main thread, so step the paused clock until [there]. */
    protected fun until(what: String, there: () -> Boolean) {
        for (i in 0 until 160) {
            if (there()) { compose.mainClock.advanceTimeBy(1_000); return }
            Thread.sleep(40)
            compose.mainClock.advanceTimeBy(100)
        }
        // Everything that tells a slow page from a stuck one.
        val l = runCatching { vm.core.listener.state.value }.getOrNull()
        val tags = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("tagged") { androidx.compose.ui.semantics.SemanticsProperties.TestTag in it.config }, useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] }
        val snap = androidx.compose.runtime.snapshots.Snapshot.current.hasPendingChanges()
        val before = com.emilioeh.voicenotes.ui.Trail.log.toList()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(500)
        val after = there()
        throw AssertionError("Never showed: $what. State ${screen.state}, after a nudge $after, clock ${compose.mainClock.currentTime}, trail $before. Pages ${runCatching { vm.stack.value }.getOrNull()}, listener ${l?.readId} ${l?.title} preparing ${l?.preparing} loading ${l?.loadingVoice} needs ${l?.needsVoice} error ${l?.error} sentences ${l?.sentences?.size}, pending $snap, on screen $tags")
    }

    protected fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    protected fun waitTag(tag: String) = until(tag) { has(tag) }
    protected fun tag(t: String): SemanticsNodeInteraction = compose.onNodeWithTag(t)

    protected fun run(content: (VoiceNotesApp) -> Unit, steps: () -> Unit) {
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { s ->
            compose.mainClock.advanceTimeBy(500)
            s.onActivity { a -> vm = ViewModelProvider(a)[AppViewModel::class.java]; content(vm.core) }
            compose.mainClock.advanceTimeBy(500)
            screen = s
            try { steps() } finally { phoneDay = { LocalDate.now() } }
        }
    }

    protected lateinit var screen: ActivityScenario<MainActivity>

    /** A swipe, stepped with the paused clock (scrolling to an item waits for a clock that never moves). */
    protected fun scrollUp(list: String) {
        tag(list).performTouchInput { swipeUp(startY = height * 0.75f, endY = height * 0.15f) }
        compose.mainClock.advanceTimeBy(2_000)
    }

    protected fun shot(name: String) = compose.onRoot().captureRoboImage("$PICTURES/$name.png")

    /** Every button on the bar or rail, whole and inside the window. */
    protected fun barIsWhole(rail: Boolean) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        (listOf("tab-today", "tab-library", "tab-links", "record") + if (rail) listOf("search") else emptyList()).forEach { t ->
            val b = tag(t).fetchSemanticsNode()
            assertTrue("$t is cut off: ${b.boundsInRoot} in $root", b.boundsInRoot.height >= b.size.height - 1 && b.boundsInRoot.width >= b.size.width - 1 && b.size.height > 0)
        }
    }
}

/** As if a folder was picked, so the pages show what they show on a phone that's set up. */
internal fun savesToATestFolder(c: VoiceNotesApp) {
    c.mirror.testRoot = com.emilioeh.voicenotes.storage.Place.Plain(File(c.cacheDir, "picked").apply { mkdirs() })
    c.settings.update { copy(folderAsked = true, storageUri = "content://test/folder") }
}
