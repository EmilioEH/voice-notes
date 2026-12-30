package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Speakers
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.ui.AppViewModel
import com.emilioeh.voicenotes.ui.Screen
import com.emilioeh.voicenotes.ui.SettingsPart
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Moving from the older Vox Motif, with Android's real folder picker (see .github/e2e/beside.sh).
 * [t01_olderApp_savesToTheFolder] runs in the released older app, so its copies are the real thing. This file
 * is built into both apps, so it only uses what both have. Made-up content only.
 */
@RunWith(AndroidJUnit4::class)
class BesideTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun tagged(t: String) = runCatching { compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        .also { if (!it) E2e.dismissSystemNotResponding() }
    private fun text(t: String) = runCatching { compose.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun saved() {
        E2e.waitFor(90_000, "everything to be saved to the folder") { app.mirror.state.value.let { it.lastSyncAt > 0 && !it.working } }
        assertEquals(null, app.mirror.state.value.error)
    }

    @Test fun t01_olderApp_savesToTheFolder() {
        E2e.clearAll()
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val work = app.folders.create("Work")
        val clients = app.folders.create("Clients: north/south", work.id)
        E2e.seedMeeting(ageMs = 3 * 3_600_000L)
        val b = E2e.seedMeeting(title = "Budget call: what's left?", seconds = 20, ageMs = 26 * 3_600_000L)
        app.store.setFolder(listOf(b.id), clients.id)
        val bare = app.store.create("Bare", "recorded", "wav", work.id, createdAt = System.currentTimeMillis() - 50 * 3_600_000L)
        E2e.writeWav(app.store.audioFile(bare), 5)
        app.store.save(bare.copy(durationMs = 5_000))
        app.store.setTick(b.id, NoteItems.key(E2e.TODO_1), true)
        ActivityScenario.launch<MainActivity>(E2e.openIntent(null)).use { s ->
            s.onActivity { ViewModelProvider(it)[AppViewModel::class.java].navigate(Screen.SettingsPage(SettingsPart.FOLDER)) }
            compose.waitUntil(30_000) { text("Choose a folder") }
            compose.onNodeWithText("Choose a folder").performScrollTo().performClick()
            FolderPicker.pick(FOLDER)
            saved()
            Thread.sleep(2_000)
            E2e.shot("beside-1-older-app")
        }
    }

    /** Picks the folder on the page a new app opens with. */
    private fun pickAtFirst(shot: String) {
        compose.waitUntil(60_000) { tagged("pick-folder") }
        E2e.shot("$shot-asks")
        compose.onNodeWithTag("pick-folder").performScrollTo().performClick()
        FolderPicker.pick(FOLDER)
        compose.waitUntil(90_000) { tagged("arrived") }
        E2e.shot("$shot-came")
    }

    @Test fun t02_newApp_bringsItIn() {
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch<MainActivity>(E2e.openIntent(null)).use {
            pickAtFirst("beside-2")
            assertTrue("3 recordings came in", text("3 recordings from the older"))
            val all = app.store.recordings.value
            assertEquals(listOf(E2e.MEETING_TITLE, "Budget call: what's left?", "Bare"), all.map { it.title })
            val (a, b, bare) = all
            // Its folder's name was made fit for a file by the older app.
            assertEquals(setOf("Clients- north-south", "Work"), app.folders.folders.value.map { it.name }.toSet())
            assertEquals("Clients- north-south", app.folders.get(b.folderId)?.name)
            assertEquals(null, a.folderId)
            assertEquals(listOf(30_000L, 20_000L, 5_000L), all.map { it.durationMs / 100 * 100 })
            assertEquals(
                listOf(0L to "Ana", 4_000L to "Speaker 2", 9_000L to "Ana", 15_000L to "Speaker 2", 22_000L to "Ana"),
                app.store.transcript(a.id)!!.map { it.startMs to Speakers.name(it.speaker, app.store.speakerNames(a.id)) },
            )
            assertEquals("And I'll book the room for the launch party.", app.store.transcript(a.id)!![3].text)
            assertTrue(E2e.KEY_POINT_1 in app.store.output(a.id, OutputType.SUMMARY)!!)
            assertTrue(E2e.AGREEMENT_1 in app.store.output(a.id, OutputType.DECISIONS)!!)
            assertEquals(4, NoteItems.loops(app.store).count { it.doneAt == null })
            assertEquals(null, app.store.transcript(bare.id))

            compose.onNodeWithTag("folder-done").performScrollTo().performClick()
            compose.waitUntil(30_000) { tagged("today-list") }
            saved()
            E2e.shot("beside-3-today")

            // What only the new app saves: ticks, a day, a piece to listen to, a link that's kept, a nested folder.
            app.store.setTick(b.id, NoteItems.key(E2e.TODO_1), true)
            app.store.setSchedule(a.id, NoteItems.key(E2e.TODO_2), 20_500)
            app.folders.create("Inside", app.folders.get(b.folderId)!!.id)
            app.reads.save(Read("rbeside", "https://example.com/compost", "A short history of compost", "example.com", 1_760_000_000_000, List(12) { i -> Block("Layer $i of the pile was thin.") }, position = 4, sentences = 12, folderId = b.folderId, heardDays = listOf(20_400)))
            fun point(src: String, t: String) = JSONObject().put("s", src).put("t", t).put("q", t).put("at", -1).put("b", 0)
            File(app.filesDir, "connections/links.json").writeText(
                JSONObject().put("v", com.emilioeh.voicenotes.data.Connections.VERSION).put("madeAt", 1_760_000_000_000)
                    .put("links", JSONArray().put(JSONObject().put("a", point("rec:${a.id}", "Ship a small beta first.")).put("b", point("read:rbeside", "Thin layers add up."))
                        .put("tag", "small steps add up").put("tagB", "a little at a time").put("score", 0.7).put("why", "Both grow a little at a time.")))
                    .put("maybe", JSONArray()).toString(),
            )
            app.connections.reload()
            app.connections.keep(app.connections.shown().single().link)
            app.voiceprints.learn("Ana", floatArrayOf(0.6f, 0.8f))
            app.settings.update { copy(threads = 3, speakerCount = 2) }
            // Nobody presses anything: it's saved by itself within seconds, and again when the app goes to the back.
            Thread.sleep(12_000)
            saved()
            File(E2e.shotsDir, "everything.txt").writeText(everything())
        }
        Thread.sleep(6_000)
        saved()
    }

    @Test fun t03_freshInstall_bringsItAllBack() {
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        assertTrue("a new app is empty", app.store.recordings.value.isEmpty())
        ActivityScenario.launch<MainActivity>(E2e.openIntent(null)).use {
            pickAtFirst("beside-4")
            assertTrue("3 recordings came back", text("3 recordings brought back"))
            assertEquals(File("/data/local/tmp/everything.txt").readText(), everything())
            compose.onNodeWithTag("folder-done").performScrollTo().performClick()
            compose.waitUntil(30_000) { tagged("listen") && tagged("todo-tick") && text("3 open") }
            E2e.shot("beside-5-back")
        }
    }

    private fun everything() = buildString {
        app.store.recordings.value.sortedBy { it.id }.forEach { r ->
            appendLine(r)
            appendLine("  audio ${app.store.audioFile(r).readBytes().contentHashCode()} transcript ${app.store.transcript(r.id)}")
            appendLine("  names ${app.store.speakerNames(r.id)} ticks ${app.store.ticks(r.id).toSortedMap()} days ${app.store.schedules(r.id).toSortedMap()}")
            OutputType.entries.forEach { t -> appendLine("  $t ${app.store.output(r.id, t)}") }
        }
        app.folders.folders.value.sortedBy { it.id }.forEach { appendLine(it) }
        app.reads.reads.value.sortedBy { it.id }.forEach { appendLine(it) }
        app.connections.ensureLoaded()
        app.connections.shown().forEach { appendLine(it) }
        app.voiceprints.all().forEach { appendLine("${it.name} ${it.voice.toList()} ${it.recordings}") }
        appendLine("threads ${app.settings.current.threads} speakers ${app.settings.current.speakerCount}")
    }

    private companion object {
        const val FOLDER = "VoxFiles"
    }
}
