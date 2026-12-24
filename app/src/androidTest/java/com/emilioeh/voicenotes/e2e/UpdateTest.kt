package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Updating the app over the one on the phone keeps everything. [t01_fill] runs in the old app and
 * notes down what's in it; the new app is then installed over it and [t02_kept] compares. The
 * workflow update-check.yml builds this file into both. Made-up content only.
 */
@RunWith(AndroidJUnit4::class)
class UpdateTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val notes get() = File(app.filesDir, "update-check.txt")

    /** Everything that has to be the same after the update, as text. */
    private fun everything(): String = buildString {
        app.store.recordings.value.sortedBy { it.id }.forEach { r ->
            appendLine(r)
            appendLine("  audio ${app.store.audioFile(r).length()} transcript ${app.store.transcript(r.id)}")
            appendLine("  names ${app.store.speakerNames(r.id)} ticks ${app.store.ticks(r.id).toSortedMap()} days ${app.store.schedules(r.id).toSortedMap()}")
            com.emilioeh.voicenotes.data.OutputType.entries.forEach { t -> appendLine("  $t ${app.store.output(r.id, t)}") }
        }
        app.folders.folders.value.sortedBy { it.id }.forEach { appendLine(it) }
        app.reads.reads.value.sortedBy { it.id }.forEach { appendLine(it) }
        app.connections.ensureLoaded()
        app.connections.shown().forEach { appendLine(it) }
        appendLine(app.settings.current)
        appendLine(app.recaps.get(java.time.LocalDate.of(2026, 1, 5)))
    }

    @Test fun t01_fill() {
        E2e.clearAll()
        val work = app.folders.create("Work")
        val clients = app.folders.create("Clients", work.id)
        val a = E2e.seedMeeting()
        val b = E2e.seedMeeting(title = "Budget call", ageMs = 24 * 3_600_000L)
        app.store.setFolder(listOf(b.id), clients.id)
        val todo = com.emilioeh.voicenotes.data.NoteItems.loops(app.store).first { it.recording.id == a.id }.item.key
        app.store.setTick(a.id, todo, true)
        app.store.setSchedule(b.id, todo, 20_500)
        app.reads.save(
            Read(
                "rupdate", "https://example.com/compost", "A short history of compost", "example.com", 1_760_000_000_000,
                List(12) { Block("Layer $it of the pile was thin, and the pile was not.") }, position = 4, sentences = 12,
                moments = listOf(Moment("m1", 2, "Layer 2 of the pile was thin.", 1_760_000_100_000)), folderId = work.id, heardDays = listOf(20_400),
            ),
        )
        fun point(src: String, t: String) = JSONObject().put("s", src).put("t", t).put("q", t).put("at", -1).put("b", 0)
        File(app.filesDir, "connections/links.json").apply { parentFile?.mkdirs() }.writeText(
            JSONObject().put("v", com.emilioeh.voicenotes.data.Connections.VERSION).put("madeAt", 1_760_000_000_000)
                .put("links", JSONArray().put(JSONObject().put("a", point("rec:${a.id}", "Ship a small beta first.")).put("b", point("read:rupdate", "Thin layers add up."))
                    .put("tag", "small steps add up").put("tagB", "a little at a time").put("score", 0.7).put("why", "Both grow a little at a time.")))
                .put("maybe", JSONArray()).toString(),
        )
        app.connections.reload()
        app.settings.update { copy(threads = 3, liveText = false, speakerCount = 2) }
        app.recaps.save(java.time.LocalDate.of(2026, 1, 5), com.emilioeh.voicenotes.data.WrittenRecap("A day about the launch.", 7, 1_760_000_000_000, "seeded"))
        val all = everything()
        assertTrue("the link is there: $all", "small steps add up" in all)
        notes.writeText(all)
        // Settings are written a moment later, and the app is stopped as soon as this test ends.
        Thread.sleep(3_000)
        E2e.log("filled the old app: ${all.length} characters")
    }

    @Test fun t02_kept() {
        assertTrue("the old app's notes are there", notes.exists())
        assertEquals(notes.readText(), everything())
        E2e.log("same after the update: ${notes.length()} characters")

        // And the new pages show it.
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch<MainActivity>(E2e.openIntent(null)).use {
            compose.waitUntil(40_000) { tagged("hero-link") && tagged("todo-tick") && tagged("listen") }
            E2e.shot("update-a-today")
            assertTrue("3 of 4 to-dos open", text("3 open"))
            compose.onNodeWithTag("tab-library").performClick()
            compose.waitUntil(20_000) { tagged("folder-Work") && text(E2e.MEETING_TITLE) }
            E2e.shot("update-b-library")
        }
    }

    private fun tagged(t: String) = runCatching { compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        .also { if (!it) E2e.dismissSystemNotResponding() }
    private fun text(t: String) = runCatching { compose.onAllNodesWithText(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
}
