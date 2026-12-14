package com.emilioeh.voicenotes.storage

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.Speakers
import com.emilioeh.voicenotes.diag.CrashReporter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Keeps a copy of every recording in a folder the user picked, so the files are theirs to open,
 * move or back up. The app keeps working from its own copy, because the speech and summary
 * models need ordinary files.
 *
 * Layout:  <picked folder>/[<app folder name>/]<date time title>/Audio.wav, Transcript.txt,
 *          Summary.md, To-dos.md, Clean transcript.md, Ask.md   and   Transcript runs.csv
 */
class StorageMirror(private val app: VoiceNotesApp) {

    data class State(
        val active: Boolean = false,
        val working: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val lastSyncAt: Long = 0,
        val error: String? = null,
    )

    private val exec = Executors.newSingleThreadExecutor { Thread(it, "voice-notes-copy") }
    private val prefs = app.getSharedPreferences("mirror", Context.MODE_PRIVATE)
    private val pending = LinkedHashSet<String>()

    private val _state = MutableStateFlow(State(active = app.settings.current.storageUri != null))
    val state: StateFlow<State> = _state.asStateFlow()

    private fun root(): DocumentFile? {
        val uri = app.settings.current.storageUri ?: return null
        return runCatching { DocumentFile.fromTreeUri(app, Uri.parse(uri)) }.getOrNull()
            ?.takeIf { runCatching { it.exists() && it.canWrite() }.getOrDefault(false) }
    }

    /** Display name of the picked folder, or null. */
    fun folderName(): String? = root()?.name

    /** Called when the user picks a folder (or stops copying with null). */
    fun setFolder(uri: Uri?) {
        prefs.edit().clear().apply()
        _state.value = State(active = uri != null)
        if (uri != null) syncAll()
    }

    fun changed(id: String) {
        if (app.settings.current.storageUri == null) return
        synchronized(pending) { pending += id }
        exec.execute { drain() }
    }

    fun removed(id: String) {
        if (app.settings.current.storageUri == null) return
        exec.execute { guarded { root()?.let { deleteMapped(it, id) } } }
    }

    fun runsChanged() {
        if (app.settings.current.storageUri == null) return
        exec.execute { guarded { root()?.let { writeRuns(it) } } }
    }

    /** Copies everything again. Unchanged audio files are skipped. */
    fun syncAll() {
        if (app.settings.current.storageUri == null) return
        val ids = app.store.recordings.value.map { it.id }
        exec.execute {
            val root = root()
            if (root == null) {
                _state.value = _state.value.copy(working = false, error = "Can't reach the folder. Pick it again.")
                return@execute
            }
            _state.value = _state.value.copy(working = true, done = 0, total = ids.size, error = null)
            ids.forEachIndexed { i, id ->
                guarded { sync(root, id) }
                _state.value = _state.value.copy(done = i + 1)
            }
            guarded { writeRuns(root) }
            _state.value = _state.value.copy(working = false, lastSyncAt = System.currentTimeMillis())
        }
    }

    private fun drain() {
        val ids = synchronized(pending) { pending.toList().also { pending.clear() } }
        if (ids.isEmpty()) return
        val root = root()
        if (root == null) {
            _state.value = _state.value.copy(error = "Can't reach the folder. Pick it again.")
            return
        }
        _state.value = _state.value.copy(working = true, error = null)
        ids.forEach { guarded { sync(root, it) } }
        _state.value = _state.value.copy(working = false, lastSyncAt = System.currentTimeMillis())
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            CrashReporter.crumb("copy to folder failed: ${t.javaClass.simpleName} ${t.message}")
            _state.value = _state.value.copy(error = t.message ?: t.javaClass.simpleName)
        }
    }

    private fun sync(root: DocumentFile, id: String) {
        val rec = app.store.get(id) ?: return deleteMapped(root, id)
        val folderName = app.folders.get(rec.folderId)?.name?.let(::safeName)
        val dirName = safeName(stamp(rec.createdAt) + " " + rec.title)
        val want = (folderName ?: "") + "/" + dirName
        val have = prefs.getString("dir:$id", null)
        if (have != null && have != want) deleteMapped(root, id)

        val parent = if (folderName != null) childDir(root, folderName) else root
        val dir = childDir(parent, dirName)
        prefs.edit().putString("dir:$id", want).apply()

        val audio = app.store.audioFile(rec)
        if (audio.exists()) copyIfChanged(dir, "Audio." + rec.audioFileName.substringAfterLast('.', "audio"), audio)
        app.store.transcript(id)?.let { writeText(dir, "Transcript.txt", transcriptText(rec, it, app.store.speakerNames(id))) }
        OutputType.entries.forEach { t ->
            val text = app.store.output(id, t)
            if (text != null) writeText(dir, fileName(t), text)
            else if (t == OutputType.AGREEMENTS) dir.findFile(fileName(t))?.delete() // replaced by Decisions
        }
    }

    private fun deleteMapped(root: DocumentFile, id: String) {
        val have = prefs.getString("dir:$id", null) ?: return
        val parentName = have.substringBefore('/')
        val dirName = have.substringAfter('/')
        val parent = if (parentName.isEmpty()) root else root.findFile(parentName)
        parent?.findFile(dirName)?.delete()
        if (parent != null && parentName.isNotEmpty() && parent.listFiles().isEmpty()) parent.delete()
        prefs.edit().remove("dir:$id").apply()
    }

    private fun writeRuns(root: DocumentFile) {
        val runs = app.runs.runs.value
        if (runs.isEmpty()) {
            root.findFile(RUNS_FILE)?.delete()
            return
        }
        writeText(root, RUNS_FILE, app.runs.csvText())
    }

    private fun childDir(parent: DocumentFile, name: String): DocumentFile =
        parent.findFile(name)?.takeIf { it.isDirectory }
            ?: parent.createDirectory(name)
            ?: throw IllegalStateException("Couldn't make the folder $name")

    private fun create(dir: DocumentFile, name: String): DocumentFile {
        dir.findFile(name)?.let { return it }
        val ext = name.substringAfterLast('.', "")
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
        return dir.createFile(mime, name) ?: throw IllegalStateException("Couldn't make the file $name")
    }

    private fun writeText(dir: DocumentFile, name: String, text: String) {
        val bytes = text.toByteArray()
        val existing = dir.findFile(name)
        if (existing != null && existing.length() == bytes.size.toLong()) {
            // Same size: compare the content before writing again.
            val same = runCatching {
                app.contentResolver.openInputStream(existing.uri)?.use { it.readBytes().contentEquals(bytes) } ?: false
            }.getOrDefault(false)
            if (same) return
        }
        val f = existing ?: create(dir, name)
        open(f).use { it.write(bytes) }
    }

    private fun copyIfChanged(dir: DocumentFile, name: String, src: File) {
        val existing = dir.findFile(name)
        if (existing != null && existing.length() == src.length()) return
        val f = existing ?: create(dir, name)
        open(f).use { out -> src.inputStream().use { it.copyTo(out, 1 shl 16) } }
    }

    private fun open(f: DocumentFile) =
        runCatching { app.contentResolver.openOutputStream(f.uri, "wt") }.getOrNull()
            ?: app.contentResolver.openOutputStream(f.uri, "w")
            ?: throw IllegalStateException("Couldn't write ${f.name}")

    companion object {
        const val RUNS_FILE = "Transcript runs.csv"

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
