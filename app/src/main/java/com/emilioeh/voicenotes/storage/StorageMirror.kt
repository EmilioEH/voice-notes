package com.emilioeh.voicenotes.storage

import android.content.Context
import android.net.Uri
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.audio.Importer
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.Speakers
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Saves everything to a folder the user picked, by itself, as it changes. Picking the same folder
 * again after a fresh install brings it all back. It also brings in what the older Vox Motif
 * saved to that folder (see [OldCopies]), and never writes outside its own folder there.
 *
 * Layout:  <picked folder>/[HOME]/[<app folder name>/]<date time title>/Audio.wav, Transcript.txt,
 *          Summary.md, To-dos.md, Decisions.md …   to open, share or play anywhere
 *          <picked folder>/[HOME]/[DATA]/…          what the app needs to come back (see [AppData])
 */
class StorageMirror(private val app: VoiceNotesApp) {

    data class State(
        val active: Boolean = false,
        val working: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val lastSyncAt: Long = 0,
        val error: String? = null,
        /** What a just-picked folder is giving the app; null when nothing is coming in. */
        val arriving: Arriving? = null,
        /** What came in from the folder the last time it was looked at, until it's been read. */
        val arrived: Arrived? = null,
    )

    data class Arriving(val done: Int, val total: Int)

    /** [back] came from this app's own saved copies, [old] from the older Vox Motif's. */
    data class Arrived(val back: Int = 0, val old: Int = 0, val pieces: Int = 0, val filled: Int = 0, val waiting: Int = 0, val failed: Int = 0) {
        val nothing: Boolean get() = back + old + pieces + filled + waiting + failed == 0
    }

    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "voice-notes-folder") }
    private val data = AppData(app)

    /** For each part saved: what it was like then. For each recording also where its files are ("at:<id>"). */
    private val saved = app.getSharedPreferences("mirror", Context.MODE_PRIVATE)
    /** Copies from the older app that were brought in, so one deleted here doesn't come back. */
    private val oldSeen = app.getSharedPreferences("old_copies", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        State(
            active = app.settings.current.storageUri != null,
            // The app was closed while a folder's things were still coming in: that goes on.
            arriving = if (app.settings.current.storageUri != null && saved.getBoolean(BRING, false)) Arriving(0, 0) else null,
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    /** Tests use an ordinary folder instead of a picked one. */
    @Volatile internal var testRoot: Place? = null

    /** For pictures of the pages that show it. */
    internal fun show(s: State) { _state.value = s }

    private val on: Boolean get() = app.settings.current.storageUri != null

    private fun root(): Place? {
        val uri = app.settings.current.storageUri ?: return null
        return testRoot ?: Place.Picked.root(app, Uri.parse(uri))
    }

    /** This app's own folder: made inside the picked one, or the picked one itself when that's what was picked. */
    private fun home(root: Place): Place = if (root.find(DATA)?.isDir == true) root else root.dir(HOME)

    /** Called when the user picks a folder (or stops saving with null). What's in it comes in before anything is saved. */
    fun setFolder(uri: Uri?) {
        saved.edit().remove(FRESH).putBoolean(BRING, uri != null).commit()
        _state.value = State(active = uri != null, working = uri != null, arriving = if (uri != null) Arriving(0, 0) else null)
        if (uri != null) exec.execute { pass() }
    }

    /** Something changed: it's saved in a moment, together with whatever else changes meanwhile. */
    fun touch() = soon(if (runCatching { app.listener.state.value.playing }.getOrDefault(false)) 30_000 else QUIET_MS)

    /** Saves what's left now, because the app is going to the back. */
    fun flush() {
        if (on) exec.execute { pass() }
    }

    /** Looks for new copies from the older app in the folder. */
    fun lookForOld() {
        if (!on) return
        _state.value = _state.value.copy(arriving = Arriving(0, 0), error = null)
        exec.execute {
            guarded {
                val root = reach() ?: return@guarded
                show(bringOld(root, Arrived()))
            }
            _state.value = _state.value.copy(arriving = null)
            pass()
        }
    }

    /** Saves every file again, for when something in the folder was changed or deleted by hand. */
    fun saveAgain() {
        if (!on) return
        exec.execute {
            forgetParts(places = false)
            pass()
        }
    }

    /** What came in was read. */
    fun seen() { _state.value = _state.value.copy(arrived = null) }

    @Volatile private var waiting = false

    private fun soon(ms: Long) {
        if (!on || waiting) return
        waiting = true
        exec.schedule({ waiting = false; pass() }, ms, TimeUnit.MILLISECONDS)
    }

    private fun reach(): Place? = root().also {
        if (it == null) _state.value = _state.value.copy(working = false, arriving = null, error = GONE)
    }

    private inline fun guarded(block: () -> Unit): Boolean = try {
        block(); true
    } catch (t: Throwable) {
        CrashReporter.crumb("saving to the folder failed: ${t.javaClass.simpleName} ${t.message}")
        val full = generateSequence(t) { it.cause }.any { it.message.orEmpty().contains("ENOSPC") }
        _state.value = _state.value.copy(error = if (full) "The phone is out of space." else t.message ?: t.javaClass.simpleName)
        false
    }

    // ------------------------------------------------------------------ saving

    /** Brings the folder up to date with the app. Only what changed is written. */
    private fun pass() {
        if (!on) return
        val root = reach() ?: return
        if (saved.getBoolean(BRING, false)) {
            val ok = guarded { bringIn(root) }
            _state.value = _state.value.copy(arriving = null)
            if (!ok) { _state.value = _state.value.copy(working = false); return soon(RETRY_MS) }
            saved.edit().remove(BRING).commit()
        }
        var ok = guarded {
            val home = home(root)
            val store = home.dir(DATA)
            mark(store)
            val live = RecordingService.state.value.takeIf { it.active }?.recordingId
            val recs = app.store.recordings.value.filter { it.id != live && app.store.audioFile(it).exists() }
            var fine = dropGone(home, store)
            val taken = HashSet<String>()
            val spots = recs.sortedBy { it.createdAt }.associate { it.id to spotFor(it, taken) }
            val due = recs.filter { sigOf(it, spots.getValue(it.id)) != saved.getString("sig:${partOf(it.id)}", null) }
            if (due.isNotEmpty()) _state.value = _state.value.copy(working = true, done = 0, total = due.size)
            due.forEachIndexed { i, r ->
                fine = guarded { save(home, store, r, spots.getValue(r.id)) } && fine
                _state.value = _state.value.copy(done = i + 1)
            }
            for (p in data.reads() + data.rest()) fine = guarded {
                if (savePart(store, p, p.sig) && p.name == AppData.RUNS) writeText(home, home.list(), RUNS_FILE, app.runs.csvText())
            } && fine
            if (!fine) throw IllegalStateException(_state.value.error)
        }
        _state.value = if (ok) _state.value.copy(working = false, lastSyncAt = System.currentTimeMillis(), error = null) else _state.value.copy(working = false)
        if (!ok) soon(RETRY_MS)
    }

    /**
     * What's gone from the app goes from the folder, before anything is saved, so its place is free. Only what
     * this install put or found there, and only when it's really gone: one the app can't read keeps its copy.
     */
    private fun dropGone(home: Place, store: Place): Boolean {
        var fine = true
        parts().filter { '/' in it && !stillHere(it) }.forEach { fine = guarded { drop(home, store, it) } && fine }
        return fine
    }

    /** The parts this install has saved. */
    private fun parts(): List<String> = saved.all.keys.filter { it.startsWith("sig:") }.map { it.removePrefix("sig:") }

    private fun forgetParts(places: Boolean) {
        val ks = saved.all.keys.filter { it.startsWith("sig:") || places && it.startsWith("at:") }
        saved.edit().apply { ks.forEach { remove(it) } }.commit()
    }

    private fun stillHere(part: String): Boolean {
        val id = part.substringAfter('/').removeSuffix(".zip")
        return if (part.startsWith(AppData.RECORDINGS)) app.store.dir(id).exists() else File(app.filesDir, "reads/$id.json").exists()
    }

    private fun partOf(id: String) = "${AppData.RECORDINGS}/$id.zip"

    /** Notes which install saves here. When the note is gone the folder was emptied by hand, so everything is saved again. */
    private fun mark(store: Place) {
        val me = saved.getString("me", null) ?: UUID.randomUUID().toString().also { saved.edit().putString("me", it).commit() }
        val there = savedBy(store)
        if (there == me) return
        if (there == null) forgetParts(places = true)
        store.replace(NOTE) { it.write(JSONObject().put("app", "Vox Motif").put("format", 1).put("by", me).toString().toByteArray()) }
        store.replace("Read me.txt") { it.write(README.toByteArray()) }
    }

    /** The install that saved to this folder last, or null when nothing was saved here. */
    private fun savedBy(store: Place): String? = store.find(NOTE)?.let { n ->
        runCatching { JSONObject(n.read().use { it.readBytes().toString(Charsets.UTF_8) }).optString("by") }.getOrNull()
    }

    /** Where a recording's files go: "<folder>/<date time title>", never the same place as another recording's. */
    private fun spotFor(r: Recording, taken: MutableSet<String>): String {
        val folder = app.folders.get(r.folderId)?.name?.let(::safeName)?.let { if (it == DATA) "$it folder" else it }.orEmpty()
        val base = folder + "/" + safeName(stamp(r.createdAt) + " " + r.title)
        val spot = if (taken.add(base.lowercase())) base else generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { taken.add(it.lowercase()) }
        return spot
    }

    private fun whereJson(r: Recording, spot: String) = JSONObject().put("at", spot).put("audio", audioName(r)).put("size", app.store.audioFile(r).length())

    private fun audioName(r: Recording) = "Audio." + r.audioFileName.substringAfterLast('.', "audio")

    private fun sigOf(r: Recording, spot: String): String = short(data.recording(r.id, r.audioFileName, whereJson(r, spot)).sig)

    private fun short(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    private fun save(home: Place, store: Place, r: Recording, spot: String) {
        val part = data.recording(r.id, r.audioFileName, whereJson(r, spot))
        val sig = short(part.sig)
        val was = saved.getString("at:${r.id}", null)
        val (folder, name) = spot.substringBefore('/') to spot.substringAfter('/')
        val parent = if (folder.isEmpty()) home else home.dir(folder)
        var dir = parent.find(name)
        if (dir == null && was != null && was != spot && was.substringBefore('/') == folder) {
            // Only the title changed: the folder gets the new name, and the sound isn't copied again.
            dir = parent.find(was.substringAfter('/'))?.takeIf { it.rename(name) }?.let { parent.find(name) }
        }
        // A folder that wasn't this recording's before may hold another one's sound, even of the same length.
        val mine = dir != null && was != null && (was == spot || was.substringBefore('/') == folder && parent.find(was.substringAfter('/')) == null)
        val at = dir ?: parent.makeDir(name)
        val here = at.list()

        val audio = app.store.audioFile(r)
        val an = audioName(r)
        if (!mine || here.firstOrNull { it.name == an }?.size != audio.length()) {
            at.replace(an) { out -> audio.inputStream().use { it.copyTo(out, 1 shl 16) } }
            val now = at.find(an)?.size ?: 0
            if (now != audio.length()) throw IllegalStateException("The sound of \"${r.title}\" didn't copy in full.")
        }
        app.store.transcript(r.id)?.let { writeText(at, here, "Transcript.txt", transcriptText(r, it, app.store.speakerNames(r.id))) }
        OutputType.entries.forEach { t ->
            val text = app.store.output(r.id, t)
            if (text != null) writeText(at, here, fileName(t), text)
            else if (t == OutputType.AGREEMENTS) here.firstOrNull { it.name == fileName(t) }?.delete() // replaced by Decisions
        }
        savePart(store, part, part.sig)
        saved.edit().putString("at:${r.id}", spot).putString("sig:${part.name}", sig).commit()
        if (was != null && was != spot) remove(home, was)
    }

    /** True when it had changed and was written. */
    private fun savePart(store: Place, p: AppData.Part, full: String): Boolean {
        val sig = short(full)
        if (saved.getString("sig:${p.name}", null) == sig) return false
        val dir = if ('/' in p.name) store.dir(p.name.substringBefore('/')) else store
        dir.replace(p.name.substringAfter('/')) { data.write(p, it) }
        saved.edit().putString("sig:${p.name}", sig).commit()
        return true
    }

    /** Takes away a recording or piece that was deleted in the app. */
    private fun drop(home: Place, store: Place, part: String) {
        val id = part.substringAfter('/').removeSuffix(".zip")
        store.find(part.substringBefore('/'))?.find(part.substringAfter('/'))?.delete()
        if (part.startsWith(AppData.RECORDINGS)) saved.getString("at:$id", null)?.let { remove(home, it) }
        saved.edit().remove("at:$id").remove("sig:$part").commit()
    }

    private fun remove(home: Place, spot: String) {
        // Another recording may have moved into this place meanwhile.
        if (saved.all.count { (k, v) -> k.startsWith("at:") && v == spot } > 1) return
        val folder = spot.substringBefore('/')
        val parent = if (folder.isEmpty()) home else home.find(folder) ?: return
        parent.find(spot.substringAfter('/'))?.delete()
        if (folder.isNotEmpty() && parent.list().isEmpty()) parent.delete()
    }

    private fun writeText(dir: Place, here: List<Place>, name: String, text: String) {
        val bytes = text.toByteArray()
        val there = here.firstOrNull { it.name == name }
        if (there != null && there.size == bytes.size.toLong() && runCatching { there.read().use { it.readBytes().contentEquals(bytes) } }.getOrDefault(false)) return
        dir.replace(name) { it.write(bytes) }
    }

    // ------------------------------------------------------------------ bringing in

    /** Everything a just-picked folder holds: this app's own saved copies first, then the older app's. */
    private fun bringIn(root: Place) {
        var got = Arrived()
        val home = if (root.find(DATA)?.isDir == true) root else root.find(HOME)
        val store = home?.find(DATA)
        if (home != null && store != null && savedBy(store)?.let { it == saved.getString("me", null) } == true) {
            // The folder this install already saves to: what was just deleted here doesn't come back, and
            // every file is looked at again.
            dropGone(home, store)
            forgetParts(places = false)
        } else forgetParts(places = true)
        if (home != null && store != null) got = bringBack(home, store)
        got = bringOld(root, got)
        show(got)
    }

    private fun show(got: Arrived) { _state.value = _state.value.copy(arrived = got) }

    private fun step(done: Int, total: Int) { _state.value = _state.value.copy(arriving = Arriving(done, total)) }

    /** Puts back what this app saved here before. Nothing already in the app is changed. */
    private fun bringBack(home: Place, store: Place): Arrived {
        // Told apart the first time, so a restore that was cut short goes on the same way.
        val fresh = if (saved.contains(FRESH)) saved.getBoolean(FRESH, false)
        else (app.store.recordings.value.isEmpty() && app.reads.reads.value.isEmpty() && app.folders.folders.value.isEmpty())
            .also { saved.edit().putBoolean(FRESH, it).commit() }

        val top = store.list()
        for (name in REST) {
            val p = top.firstOrNull { it.name == name } ?: top.firstOrNull { it.name == name + NEW } ?: continue
            val folders = app.folders.folders.value
            val (texts, all) = p.read().use { input -> data.read(input, app.filesDir) { f -> fresh || !f.exists() || f.name == "folders.json" } }
            if (!fresh) app.folders.keepAlso(folders)
            if (fresh) texts[AppData.PREFS]?.let { data.prefsIn(it) }
            // Something here was already in the app: the saved one is put aside instead of written over.
            else if (!all) p.rename("Earlier " + name)
        }
        reload()

        var back = 0
        var pieces = 0
        var failed = 0
        val recs = store.find(AppData.RECORDINGS)?.list().orEmpty().filter { it.name.endsWith(".zip") }
        val reads = store.find(AppData.READS)?.list().orEmpty().filter { it.name.endsWith(".zip") }
        val total = recs.size + reads.size
        reads.forEachIndexed { i, p ->
            step(i, total)
            val id = p.name.removeSuffix(".zip")
            if (app.reads.get(id) == null) {
                if (runCatching { p.read().use { data.read(it, File(app.filesDir, "reads")) } }.isSuccess) pieces++ else failed++
            }
        }
        app.reads.reload()
        val spots = Spots(home)
        recs.forEachIndexed { i, p ->
            step(reads.size + i, total)
            val id = p.name.removeSuffix(".zip")
            if (!app.store.dir(id).exists()) {
                val ok = runCatching { bringBackOne(p, id, spots) }.onFailure { CrashReporter.crumb("couldn't bring back a recording: $it") }.isSuccess
                if (ok) back++ else failed++
                if (i % 8 == 7) app.store.refresh()
            }
        }
        app.store.refresh()
        reload()
        return Arrived(back = back, pieces = pieces, failed = failed)
    }

    /** Finds a recording's folder without reading the same folder twice. */
    private class Spots(private val home: Place) {
        private val top by lazy { home.list() }
        private val inside = HashMap<String, List<Place>>()
        fun find(spot: String): Place? {
            val folder = spot.substringBefore('/')
            val among = if (folder.isEmpty()) top else inside.getOrPut(folder) { top.firstOrNull { it.name == folder }?.list().orEmpty() }
            return among.firstOrNull { it.name == spot.substringAfter('/') }
        }
    }

    private fun bringBackOne(p: Place, id: String, spots: Spots) {
        val tmp = File(app.filesDir, "arriving/$id").apply { deleteRecursively(); mkdirs() }
        try {
            val texts = p.read().use { data.read(it, tmp) }.first
            val where = JSONObject(texts.getValue(AppData.WHERE))
            val rec = Recording.fromJson(JSONObject(File(tmp, "meta.json").readText()))
            val sound = spots.find(where.getString("at"))?.find(where.getString("audio"))
                ?: throw IllegalStateException("its sound file isn't there")
            val to = File(tmp, rec.audioFileName)
            sound.read().use { input -> to.outputStream().use { input.copyTo(it, 1 shl 16) } }
            if (to.length() != where.getLong("size")) throw IllegalStateException("its sound file isn't whole")
            app.store.dir(id).parentFile?.mkdirs()
            if (!tmp.renameTo(app.store.dir(id))) throw IllegalStateException("couldn't put it in place")
            saved.edit().putString("at:$id", where.getString("at")).commit()
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun reload() {
        app.settings.reload()
        app.folders.reload()
        app.voiceprints.reload()
        app.recaps.reload()
        app.runs.reload()
        app.reads.reload()
        app.folderIdeas.reload()
        app.connections.reloadAll()
        app.shelf.reload()
        app.aloud.reload()
        app.listener.reload()
    }

    /** Brings in the older Vox Motif's copies that aren't here yet. Only reads them. */
    private fun bringOld(root: Place, so: Arrived): Arrived {
        if (root.find(DATA)?.isDir == true) return so // this app's own folder
        val copies = OldCopies.find(root)
        if (copies.isEmpty()) return so
        val known = OldCopies.namesIn(copies.mapNotNull { c -> runCatching { c.transcript() }.getOrNull() })
        val mine = app.store.recordings.value.associateBy { OldCopies.keyOf(it.createdAt, app.store.audioFile(it).length()) }
        val before = oldSeen.getStringSet("keys", emptySet()).orEmpty()
        var old = 0; var filled = 0; var waiting = 0; var failed = 0
        val now = HashSet(before)
        copies.forEachIndexed { i, c ->
            step(i, copies.size)
            val have = mine[c.key]
            runCatching {
                when {
                    have != null -> if (!app.store.status(have.id).hasTranscript && c.hasTranscript) { fill(have, c, known); filled++ }
                    c.key in now -> Unit
                    OldCopies.stillCopying(c) -> waiting++
                    else -> {
                        val t = c.transcript()
                        app.store.bringIn(
                            createdAt = c.createdAt,
                            extension = c.audio.name.substringAfterLast('.', "audio"),
                            folderId = c.folder?.let { app.folders.findOrCreate(it).id },
                            write = { out -> c.audio.read().use { it.copyTo(out, 1 shl 16) } },
                            size = c.audio.size,
                            duration = Importer::durationOf,
                            text = { ms -> t?.let { OldCopies.parse(it, ms, known) } },
                            titleElse = c.dirName.drop(17).ifBlank { "Recording" },
                            outputs = c.outputs(),
                        )
                        now += c.key
                        old++
                        if (old % 8 == 0) { app.store.refresh(); oldSeen.edit().putStringSet("keys", HashSet(now)).commit() }
                    }
                }
            }.onFailure {
                failed++
                CrashReporter.crumb("couldn't bring in a copy: ${it.javaClass.simpleName} ${it.message}")
            }
        }
        oldSeen.edit().putStringSet("keys", now).commit()
        app.store.refresh()
        return so.copy(old = old, filled = filled, waiting = waiting, failed = so.failed + failed)
    }

    /** The copy got its words after it was brought in: they're added to the recording here. */
    private fun fill(r: Recording, c: OldCopies.Copy, known: Set<String>) {
        val p = OldCopies.parse(c.transcript() ?: return, r.durationMs, known)
        app.store.saveTranscript(r.id, p.segments, model = "", language = null)
        app.store.get(r.id)?.let { app.store.save(it.copy(transcriptModel = null, title = p.title ?: it.title)) }
        if (p.names.isNotEmpty()) app.store.saveSpeakerNames(r.id, p.names)
        c.outputs().takeIf { it.isNotEmpty() }?.let { app.store.saveOutputs(r.id, it) }
    }

    companion object {
        /** This app's own folder inside the picked one. */
        const val HOME = "Vox Motif library"
        const val DATA = "App data (keep)"
        const val RUNS_FILE = "Transcript runs.csv"
        const val GONE = "The app can't reach your folder. Pick it again."

        private const val NOTE = "saved.json"
        private const val BRING = "bring"
        private const val FRESH = "fresh"
        private const val QUIET_MS = 3_000L
        private const val RETRY_MS = 60_000L
        private val REST = listOf(AppData.APP, AppData.LINKS, AppData.RUNS, AppData.VOICES)

        private const val README = "Vox Motif saves everything here by itself.\n\n" +
            "The folders with dates in their names are your recordings, with their transcripts and notes. Open, play or copy them as you like.\n\n" +
            "\"$DATA\" is what the app needs to bring everything back: ticked to-dos, insights, folders, voices, listening pieces and settings. Please leave it as it is.\n\n" +
            "On a new phone or after a fresh install, open Vox Motif and pick the same folder again.\n"

        fun fileName(t: OutputType) = when (t) {
            OutputType.SUMMARY -> "Summary.md"
            OutputType.TODOS -> "To-dos.md"
            OutputType.AGREEMENTS -> "Agreements.md"
            OutputType.DECISIONS -> "Decisions.md"
            OutputType.CLEAN -> "Clean transcript.md"
            OutputType.ASK -> "Ask.md"
        }

        fun safeName(s: String): String =
            s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "-").replace(Regex("\\s+"), " ").trim().trimEnd('.')
                .take(80).trim().ifBlank { "Recording" }

        private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date(ms))

        fun transcriptText(rec: Recording, segments: List<Segment>, names: Map<Int, String>): String = buildString {
            append(rec.title).append('\n')
            append(SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(rec.createdAt))).append("\n\n")
            append(Speakers.text(segments, names) { Speakers.stamp(it) }).append('\n')
        }
    }
}
