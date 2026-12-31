package com.emilioeh.voicenotes

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.WrittenRecap
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.storage.Place
import com.emilioeh.voicenotes.storage.StorageMirror
import org.json.JSONArray
import org.json.JSONObject
import com.emilioeh.voicenotes.listen.Voices
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

/**
 * Saving everything to a folder and bringing it back, with an ordinary folder in place of a picked
 * one. Made-up content only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderRoundTripTest {

    private val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()
    private lateinit var folder: File
    private val home get() = File(folder, StorageMirror.HOME)
    private val data get() = File(home, StorageMirror.DATA)

    @Before fun setUp() {
        folder = Files.createTempDirectory("picked").toFile()
        wipe()
    }

    @After fun tearDown() {
        wipe()
        folder.deleteRecursively()
    }

    /** The app as new: nothing in it and no folder picked. */
    private fun wipe() {
        app.settings.update { copy(storageUri = null) }
        app.mirror.setFolder(null)
        Thread.sleep(300)
        app.filesDir.listFiles().orEmpty().filter { it.name != "diag" }.forEach { it.deleteRecursively() }
        listOf("recordings", "reads", "recaps", "connections/items", "connections/facts", "runs", "knowledge").forEach { File(app.filesDir, it).mkdirs() }
        listOf("settings", "listen", "links_seen", "folder_looks", "notra", "mirror", "old_copies").forEach { app.getSharedPreferences(it, 0).edit().clear().commit() }
        app.settings.reload(); app.folders.reload(); app.voiceprints.reload(); app.recaps.reload(); app.runs.reload()
        app.reads.reload(); app.folderIdeas.reload(); app.connections.reloadAll(); app.store.refresh()
        app.shelf.reload(); app.listener.reload()
        app.mirror.testRoot = null
    }

    private fun pick(where: File = folder) {
        app.mirror.testRoot = Place.Plain(where)
        app.settings.update { copy(storageUri = "content://test/folder") }
        app.mirror.setFolder(Uri.parse("content://test/folder"))
        until("the folder to be read and saved to") { app.mirror.state.value.let { it.lastSyncAt > 0 && !it.working && it.arriving == null } }
        assertEquals(null, app.mirror.state.value.error)
    }

    private fun save() {
        val before = app.mirror.state.value.lastSyncAt
        Thread.sleep(5)
        app.mirror.flush()
        until("everything to be saved") { app.mirror.state.value.let { it.lastSyncAt > before && !it.working } }
        assertEquals(null, app.mirror.state.value.error)
    }

    private fun until(what: String, there: () -> Boolean) {
        for (i in 0 until 400) { if (there()) return; Thread.sleep(25) }
        throw AssertionError("waited too long for $what: ${app.mirror.state.value}")
    }

    private fun note(title: String, at: Long, folderId: String?, sound: Int = 5_000): Recording {
        val r = app.store.create(title, "recorded", "wav", folderId, createdAt = at, titleBy = Recording.TITLE_AI)
        app.store.audioFile(r).writeBytes(ByteArray(sound) { (it * 7 + title.length).toByte() })
        app.store.save(r.copy(durationMs = 60_000, bookmarks = listOf(5_000)))
        app.store.saveTranscript(r.id, listOf(Segment(0, 4_000, "Shelves on the long wall.", 0), Segment(4_000, 60_000, "I'll bring the drill.", 1)), "seeded", "en")
        app.store.saveSpeakerNames(r.id, mapOf(0 to "Sam"))
        app.store.saveOutput(r.id, OutputType.SUMMARY, "## Overview\nShelves go on the long wall.\n\n## Key points\n- Shelves on the long wall")
        app.store.saveOutput(r.id, OutputType.TODOS, "- [ ] Sam: Bring the drill (by: Friday)\n- [ ] Buy brackets")
        return r
    }

    private fun fill() {
        val garden = app.folders.create("Garden")
        val seeds = app.folders.create("Seeds", garden.id)
        val a = note("Shed ideas", 1_765_000_000_000, null)
        val b = note("Seed swap", 1_765_100_000_000, seeds.id)
        val c = note("Beds: north / south", 1_765_200_000_000, garden.id)
        app.store.setTick(a.id, NoteItems.key("Buy brackets"), true)
        app.store.setSchedule(b.id, NoteItems.key("Bring the drill"), 20_500)
        app.store.editTranscript(c.id, listOf(Segment(0, 4_000, "Shelves on the short wall.", 0)))
        app.store.saveVoices(a.id, mapOf(0 to floatArrayOf(0.1f, 0.2f)))
        app.reads.save(Read("rpiece", "https://example.com/compost", "A short history of compost", "example.com", 1_760_000_000_000, List(9) { Block("Layer $it.") }, 4, 9, listOf(
            Moment("m1", 2, "Layer 2.", 1_760_000_100_000),
            Moment("m2", 5, "Layer 5.\nLayer 6.", 1_760_000_200_000, a.id, com.emilioeh.voicenotes.listen.Span(5, 0, 6, 8), "A thought, “typed”\non two lines", listOf(b.id)),
        ), garden.id, listOf(20_400)))
        app.voiceprints.learn("Sam", floatArrayOf(0.6f, 0.8f))
        app.recaps.save(LocalDate.of(2026, 1, 5), WrittenRecap("A day about shelves.", 7, 1_760_000_000_000, "seeded"))
        fun point(src: String, t: String) = JSONObject().put("s", src).put("t", t).put("q", t).put("at", -1).put("b", 0)
        fun link(t: String, src: String) = JSONObject().put("a", point("rec:$src", t)).put("b", point("read:rpiece", "Thin layers add up.")).put("tag", t).put("tagB", "a little at a time").put("score", 0.7).put("why", "Both grow.")
        File(app.filesDir, "connections/links.json").writeText(
            JSONObject().put("v", com.emilioeh.voicenotes.data.Connections.VERSION).put("madeAt", 1_760_000_000_000)
                .put("links", JSONArray().put(link("small steps", a.id)).put(link("one wall", b.id)).put(link("two beds", c.id).put("b", point("read:rpiece", "Layers add up.").put("q", "Layer 5. Layer 6.").put("b", 5).put("m", true)))).put("maybe", JSONArray()).toString(),
        )
        app.connections.reload()
        assertTrue("a highlight's side", app.connections.shown()[2].let { it.link.b.mine && it.markedB })
        app.connections.shown().let { s -> app.connections.keep(s[0].link); app.connections.dismiss(s[1].link); app.connections.markSeen(listOf(s[2].link)) }
        app.settings.update { copy(threads = 3, liveText = false, speakerCount = 2) }
        app.getSharedPreferences("listen", 0).edit().putFloat("listen_speed", 1.5f).commit()
    }

    private fun everything() = buildString {
        app.store.recordings.value.sortedBy { it.id }.forEach { r ->
            appendLine(r)
            appendLine(app.store.audioFile(r).readBytes().contentHashCode())
            app.store.dir(r.id).walkTopDown().filter { it.isFile && it.extension != "wav" }.sortedBy { it.path }.forEach { appendLine("  ${it.name} ${it.lastModified() / 1000} ${it.readText()}") }
        }
        app.folders.folders.value.sortedBy { it.id }.forEach { appendLine(it) }
        app.reads.reads.value.forEach { appendLine(it) }
        app.voiceprints.all().forEach { appendLine("${it.name} ${it.voice.toList()} ${it.recordings}") }
        appendLine(app.recaps.get(LocalDate.of(2026, 1, 5)))
        app.connections.shown().forEach { appendLine(it) }
        appendLine(app.connections.news())
        appendLine(app.settings.current.copy(storageUri = null, folderAsked = false))
        appendLine(app.getSharedPreferences("listen", 0).getFloat("listen_speed", 0f))
    }

    private fun files(f: File) = f.walkTopDown().filter { it.isFile }.associate { it.relativeTo(f).path to (it.readBytes().contentHashCode() to it.lastModified()) }

    @Test fun addedVoicesComeBack_withTheirNamesAndTheOneThatReads() {
        pick()
        val sound = File(app.cacheDir, "sky.safetensors").apply { writeText("a voice") }
        app.shelf.add(Voices.Voice("abcd1234", "Sky", Voices.Group.ADDED, 1.2f, "Japanese, woman", "Hello", file = sound), "Evening voice")
        app.listener.setVoice("abcd1234")
        app.listener.setFavorite("abcd1234", true)
        save()
        wipe()
        assertEquals(emptyList<Voices.Voice>(), app.shelf.added.value)
        assertEquals(Voices.DEFAULT, app.listener.state.value.voice)
        pick()
        val back = app.shelf.added.value.single()
        assertEquals("Evening voice", back.name)
        assertEquals("Japanese, woman", back.line)
        assertEquals(1.2f, back.gain)
        assertEquals("a voice", back.file!!.readText())
        assertEquals("abcd1234", app.listener.state.value.voice)
        assertEquals(setOf("abcd1234"), app.listener.favorites.value)
        // Taken off again: the one that comes with the app reads.
        app.listener.removeVoice("abcd1234")
        assertEquals(Voices.DEFAULT, app.listener.state.value.voice)
        assertEquals(false, back.file!!.exists())
    }

    @Test fun everything_comesBack() {
        fill()
        val all = everything()
        assertTrue(all, "small steps" in all && "kept=true" in all && "one wall" !in all)
        pick()
        assertTrue("open to look at: ${home.walkTopDown().toList()}", File(home, "Seeds").list()!!.single().endsWith("Seed swap"))
        wipe()
        assertTrue(app.store.recordings.value.isEmpty() && app.connections.shown().isEmpty())
        pick()
        assertEquals(StorageMirror.Arrived(back = 3, pieces = 1), app.mirror.state.value.arrived)
        assertEquals(all, everything())
        // Picking it again, and saving again, changes nothing and copies no sound twice.
        val sounds = home.walkTopDown().filter { it.name.startsWith("Audio.") }.associateWith { it.lastModified() }
        assertEquals(3, sounds.size)
        pick()
        assertEquals(all, everything())
        assertEquals(sounds, home.walkTopDown().filter { it.name.startsWith("Audio.") }.associateWith { it.lastModified() })
        assertTrue(app.mirror.state.value.arrived!!.nothing)
    }

    @Test fun changes_areSavedByThemselves() {
        fill(); pick()
        val r = app.store.recordings.value.first { it.title == "Shed ideas" }
        val zip = File(data, "recordings/${r.id}.zip")
        val before = zip.readBytes().contentHashCode()
        val sound = home.walkTopDown().first { it.name.startsWith("Audio.") && "Shed" in it.path }.lastModified()
        app.store.setTick(r.id, NoteItems.key("Bring the drill"), true)
        until("the tick to be saved by itself") { zip.exists() && zip.readBytes().contentHashCode() != before }
        // A new title renames the folder, without copying the sound again.
        app.store.save(app.store.get(r.id)!!.copy(title = "Workshop"))
        save()
        val now = home.walkTopDown().single { it.name.startsWith("Audio.") && "Workshop" in it.path }
        assertEquals(sound, now.lastModified())
        assertTrue(home.list()!!.none { "Shed" in it })
        // Deleted here, gone there. Nothing else is touched.
        app.store.delete(r.id)
        save()
        assertFalse(zip.exists() || now.exists())
        assertEquals(2, home.walkTopDown().count { it.name.startsWith("Audio.") })
    }

    @Test fun twoAtTheSameMinute_keepTheirOwnSound() {
        val a = note("Same", 1_765_000_000_000, null)
        val b = note("Same", 1_765_000_001_000, null)
        app.store.audioFile(b).writeBytes(ByteArray(5_000) { 9 })
        pick()
        app.store.delete(a.id)
        save()
        val left = home.walkTopDown().single { it.name.startsWith("Audio.") }
        assertEquals(app.store.audioFile(b).readBytes().contentHashCode(), left.readBytes().contentHashCode())
    }

    @Test fun recordingTheAppCantRead_keepsItsCopy() {
        val a = note("Shed", 1_765_000_000_000, null)
        pick()
        File(app.store.dir(a.id), "meta.json").writeText("{")
        app.store.refresh()
        save()
        assertTrue(File(data, "recordings/${a.id}.zip").exists())
        assertEquals(1, home.walkTopDown().count { it.name.startsWith("Audio.") })
    }

    @Test fun aNotSoNewApp_keepsWhatItHas() {
        fill(); pick(); wipe()
        val mine = app.folders.create("New here")
        note("Made before picking", 1_766_000_000_000, mine.id)
        app.settings.update { copy(threads = 5) }
        pick()
        assertEquals(4, app.store.recordings.value.size)
        assertEquals(setOf("Garden", "Seeds", "New here"), app.folders.folders.value.map { it.name }.toSet())
        assertEquals(5, app.settings.current.threads)
        assertTrue(app.connections.shown().any { it.kept })
    }

    @Test fun halfWrittenOrMissingCopies_dontStopTheRest() {
        fill(); pick()
        val r = app.store.recordings.value.first { it.title == "Shed ideas" }
        wipe()
        home.walkTopDown().first { it.name.startsWith("Audio.") && "Shed" in it.path }.writeBytes(ByteArray(10))
        pick()
        assertEquals(StorageMirror.Arrived(back = 2, pieces = 1, failed = 1), app.mirror.state.value.arrived)
        assertTrue("its copy is left alone", File(data, "recordings/${r.id}.zip").exists())
    }

    @Test fun cutOffHalfway_goesOnWhenTheAppOpensAgain() {
        fill(); val all = everything(); pick()
        val some = app.store.recordings.value.first().id
        wipe()
        // As the app is when it was closed in the middle: the folder is picked, one recording is in, and it isn't done.
        val one = File(app.store.dir(some).path)
        app.settings.update { copy(storageUri = "content://test/folder") }
        app.getSharedPreferences("mirror", 0).edit().putBoolean("bring", true).putBoolean("fresh", true).commit()
        File(app.filesDir, "arriving/$some").mkdirs()
        val again = StorageMirror(app)
        again.testRoot = Place.Plain(folder)
        assertNotNull("it says so right away", again.state.value.arriving)
        again.flush()
        for (i in 0 until 400) { if (again.state.value.let { it.lastSyncAt > 0 && !it.working }) break; Thread.sleep(25) }
        assertEquals(null, again.state.value.error)
        assertTrue(one.exists())
        assertEquals(all, everything())
    }

    // ---- the older app's copies

    private fun old(dir: String, sound: Int, transcript: String?, vararg notes: Pair<String, String>) {
        val d = File(folder, dir).apply { mkdirs() }
        File(d, "Audio.wav").writeBytes(ByteArray(sound) { it.toByte() })
        if (transcript != null) File(d, "Transcript.txt").writeText(transcript)
        notes.forEach { (n, t) -> File(d, n).writeText(t) }
        d.listFiles()!!.forEach { it.setLastModified(1_765_000_000_000) }
    }

    @Test fun olderApp_comesInOnce_andStaysAsItIs() {
        old("Street/2026-11-30 16.10 Call with the shop", 900, "Call with the shop: drills\nMonday\n\n[0:00] Theo: Twelve drills.\n\n[1:05] Speaker 2: Deal.\n", "Summary.md" to "## Overview\nDrills.", "To-dos.md" to "- [ ] Theo: Order drills")
        old("2026-12-01 08.40 Shed ideas", 700, null)
        File(folder, "Transcript runs.csv").writeText("a,b")
        val before = files(folder)
        pick()
        assertEquals(StorageMirror.Arrived(old = 2), app.mirror.state.value.arrived)
        val call = app.store.recordings.value.first { it.title == "Call with the shop: drills" }
        assertEquals("Street", app.folders.get(call.folderId)?.name)
        assertEquals(mapOf(0 to "Theo"), app.store.speakerNames(call.id))
        assertEquals(listOf("Twelve drills.", "Deal."), app.store.transcript(call.id)!!.map { it.text })
        assertEquals("## Overview\nDrills.", app.store.output(call.id, OutputType.SUMMARY))
        assertEquals(1, NoteItems.loops(app.store).size)
        assertNotNull(app.store.recordings.value.first { it.title == "Shed ideas" })
        assertEquals("the older app's files are as they were", before, files(folder).filterKeys { !it.startsWith(StorageMirror.HOME) })

        // The same folder again: nothing twice, and one deleted here stays deleted.
        app.store.delete(call.id)
        pick()
        assertEquals(1, app.store.recordings.value.size)
        // The words it got later are added, and new ones come in when asked.
        old("2026-12-01 08.40 Shed ideas", 700, "Shed ideas\nTuesday\n\n[0:00] Shelves.\n[0:03] And hooks.\n")
        old("2026-12-05 09.00 Something new", 500, null)
        app.mirror.lookForOld()
        until("the new copies") { app.mirror.state.value.arrived == StorageMirror.Arrived(old = 1, filled = 1) }
        assertEquals(2, app.store.recordings.value.size)
        assertEquals(2, app.store.transcript(app.store.recordings.value.first { it.title == "Shed ideas" }.id)!!.size)
        save()

        // After a fresh install both kinds are together and still nothing is there twice.
        wipe(); pick()
        assertEquals(StorageMirror.Arrived(back = 2), app.mirror.state.value.arrived)
        assertEquals(2, app.store.recordings.value.size)
        assertEquals(1, app.store.recordings.value.count { it.title == "Something new" })
    }
}
