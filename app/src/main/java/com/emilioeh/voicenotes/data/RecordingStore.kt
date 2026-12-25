package com.emilioeh.voicenotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Recording(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationMs: Long,
    val audioFileName: String,
    val source: String, // "recorded" or "imported"
    val transcriptModel: String? = null,
    val language: String? = null,
    val folderId: String? = null,
    /** Who chose the title: "app" (a placeholder the summary model may replace), "ai", "file" or "user". */
    val titleBy: String = TITLE_APP,
    /** Moments marked while recording, in milliseconds from the start. */
    val bookmarks: List<Long> = emptyList(),
) {
    /** True while the title is a placeholder that a short title from the summary model should replace. */
    val needsTitle: Boolean get() = titleBy == TITLE_APP

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("createdAt", createdAt)
        .put("durationMs", durationMs)
        .put("audioFileName", audioFileName)
        .put("source", source)
        .put("transcriptModel", transcriptModel ?: JSONObject.NULL)
        .put("language", language ?: JSONObject.NULL)
        .put("folderId", folderId ?: JSONObject.NULL)
        .put("titleBy", titleBy)
        .put("bookmarks", JSONArray(bookmarks))

    companion object {
        const val TITLE_APP = "app"
        const val TITLE_AI = "ai"
        const val TITLE_FILE = "file"
        const val TITLE_USER = "user"

        fun fromJson(o: JSONObject) = Recording(
            id = o.getString("id"),
            title = o.optString("title", "Recording"),
            createdAt = o.optLong("createdAt"),
            durationMs = o.optLong("durationMs"),
            audioFileName = o.getString("audioFileName"),
            source = o.optString("source", "recorded"),
            transcriptModel = o.optStringOrNull("transcriptModel"),
            language = o.optStringOrNull("language"),
            folderId = o.optStringOrNull("folderId"),
            titleBy = o.optStringOrNull("titleBy") ?: guessTitleBy(o),
            bookmarks = o.optJSONArray("bookmarks")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty(),
        )

        /** Recordings saved before titleBy existed: in-app ones still named "Recording <date>" get a real title. */
        private fun guessTitleBy(o: JSONObject): String {
            val recorded = o.optString("source", "recorded") == "recorded"
            return if (recorded && o.optString("title").startsWith("Recording ")) TITLE_APP else TITLE_USER
        }
    }
}

/** One piece of the transcript. [speaker] counts from 0, or is -1 when speakers weren't found. */
data class Segment(val startMs: Long, val endMs: Long, val text: String, val speaker: Int = -1)

enum class OutputType(val key: String, val label: String) {
    SUMMARY("summary", "Summary"),
    TODOS("todos", "To-dos"),
    AGREEMENTS("agreements", "Agreements"),
    DECISIONS("decisions", "Decisions"),
    CLEAN("clean", "Clean transcript"),
    ASK("ask", "Ask"),
    ;

    /** Part of a note's notes: Overview and Key points (in the summary), Decisions and To-dos. One read makes them all. */
    val isNotes: Boolean get() = this == SUMMARY || this == TODOS || this == AGREEMENTS || this == DECISIONS
}

/** Summary of what exists for a recording, for list badges. */
data class RecordingStatus(val hasTranscript: Boolean, val outputs: Set<OutputType>)

/**
 * File-based storage. Each recording lives in filesDir/recordings/<id>/:
 *   meta.json, the audio file, transcript.json, outputs/<type>.md
 */
class RecordingStore(context: Context) {

    private val root = File(context.filesDir, "recordings").apply { mkdirs() }

    private val _recordings = MutableStateFlow<List<Recording>>(emptyList())
    val recordings: StateFlow<List<Recording>> = _recordings.asStateFlow()

    /** Bumped whenever any transcript or output changes, so screens can reload. */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /**
     * Told about every saved change (id, deleted). Used to keep the copy in the user's chosen
     * folder up to date. Not called by [create], because the audio isn't written yet then.
     */
    @Volatile var listener: ((id: String, deleted: Boolean) -> Unit)? = null

    private fun changed(id: String, deleted: Boolean = false) {
        runCatching { listener?.invoke(id, deleted) }
    }

    init {
        refresh()
    }

    @Synchronized
    fun refresh() {
        val list = root.listFiles()?.mapNotNull { dir ->
            val meta = File(dir, "meta.json")
            if (!meta.exists()) return@mapNotNull null
            runCatching { Recording.fromJson(JSONObject(meta.readText())) }.getOrNull()
        }.orEmpty().sortedByDescending { it.createdAt }
        _recordings.value = list
        _version.value = _version.value + 1
    }

    fun dir(id: String) = File(root, id)
    fun audioFile(r: Recording) = File(dir(r.id), r.audioFileName)

    fun get(id: String): Recording? = _recordings.value.firstOrNull { it.id == id }
        ?: File(dir(id), "meta.json").takeIf { it.exists() }
            ?.let { runCatching { Recording.fromJson(JSONObject(it.readText())) }.getOrNull() }

    /** Creates the folder and metadata for a new recording; the caller writes the audio file. */
    @Synchronized
    fun create(
        title: String,
        source: String,
        extension: String,
        folderId: String? = null,
        createdAt: Long = System.currentTimeMillis(),
        titleBy: String = Recording.TITLE_FILE,
    ): Recording {
        val id = UUID.randomUUID().toString()
        val ext = extension.trimStart('.').ifBlank { "audio" }.lowercase()
        val r = Recording(
            id = id,
            title = title,
            createdAt = createdAt,
            durationMs = 0,
            audioFileName = "audio.$ext",
            source = source,
            folderId = folderId,
            titleBy = titleBy,
        )
        dir(id).mkdirs()
        writeMeta(r)
        refresh()
        return r
    }

    /**
     * Adds a recording from a copy the older Vox Motif saved, with its words, speakers' names and notes.
     * It's put together out of sight and appears whole. The caller calls [refresh] after a few.
     */
    fun bringIn(
        createdAt: Long, extension: String, folderId: String?, write: (java.io.OutputStream) -> Unit, size: Long,
        duration: (File) -> Long, text: (Long) -> com.emilioeh.voicenotes.storage.OldCopies.Parsed?, titleElse: String, outputs: Map<OutputType, String>,
    ): Recording {
        val id = UUID.randomUUID().toString()
        val ext = extension.lowercase()
        val tmp = File(root.parentFile, "arriving/$id").apply { mkdirs() }
        try {
            val audio = File(tmp, "audio.$ext")
            audio.outputStream().use(write)
            if (audio.length() != size) throw IllegalStateException("The sound file didn't copy in full.")
            val ms = duration(audio)
            val t = text(ms)
            val title = t?.title ?: titleElse
            val r = Recording(
                id = id, title = title, createdAt = createdAt, durationMs = ms, audioFileName = audio.name,
                source = if (ext == "wav") "recorded" else "imported", folderId = folderId,
                titleBy = if (title.startsWith("Recording ") && OutputType.SUMMARY !in outputs) Recording.TITLE_APP else Recording.TITLE_USER,
            )
            if (t != null && t.segments.isNotEmpty()) {
                writeSegments(File(tmp, "transcript.json"), t.segments)
                if (t.names.isNotEmpty()) File(tmp, "speakers.json").writeText(JSONObject().apply { t.names.forEach { (k, v) -> put(k.toString(), v) } }.toString())
            }
            if (outputs.isNotEmpty()) File(tmp, "outputs").mkdirs()
            outputs.forEach { (type, o) -> File(tmp, "outputs/${type.key}.md").writeText(o) }
            File(tmp, "meta.json").writeText(r.toJson().toString(2))
            if (!tmp.renameTo(dir(id))) throw IllegalStateException("The recording couldn't be put in place.")
            return r
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Synchronized
    fun save(r: Recording) {
        writeMeta(r)
        refresh()
        changed(r.id)
    }

    /** Moves recordings into a folder, or out of any folder when [folderId] is null. */
    @Synchronized
    fun setFolder(ids: Collection<String>, folderId: String?) {
        ids.forEach { id -> get(id)?.let { writeMeta(it.copy(folderId = folderId)) } }
        refresh()
        ids.forEach { changed(it) }
    }

    private fun writeMeta(r: Recording) {
        File(dir(r.id), "meta.json").writeText(r.toJson().toString(2))
    }

    @Synchronized
    fun delete(id: String) {
        dir(id).deleteRecursively()
        textCache.remove(id)
        refresh()
        changed(id, deleted = true)
    }

    // ---- transcript ----

    fun transcript(id: String): List<Segment>? = readSegments(File(dir(id), "transcript.json"))

    /** What the model wrote, kept when the user edited the transcript; null when not edited. */
    fun originalTranscript(id: String): List<Segment>? = readSegments(File(dir(id), "transcript.original.json"))

    private fun readSegments(f: File): List<Segment>? {
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Segment(o.getLong("s"), o.getLong("e"), o.getString("t"), o.optInt("k", -1))
            }
        }.getOrNull()
    }

    /** What a re-run kept of the user's work: lines they fixed or removed, and speaker names. */
    data class Kept(val edits: Boolean, val names: Int)

    /**
     * Saves a new model transcript. Lines the user fixed or removed, and the names they gave
     * speakers, are kept on top of it (see [TranscriptMerge]); the plain model version is kept
     * so "Undo my edits" still works.
     */
    @Synchronized
    fun saveTranscript(id: String, segments: List<Segment>, model: String, language: String?): Kept {
        val old = transcript(id)
        val original = originalTranscript(id)
        val merged = if (old != null && original != null) TranscriptMerge.keepEdits(original, old, segments) else segments
        val names = if (old != null) TranscriptMerge.carryNames(old, speakerNames(id), merged) else emptyMap()
        writeSegments(id, merged)
        val orig = File(dir(id), "transcript.original.json")
        if (merged != segments) writeSegments(orig, segments) else orig.delete()
        writeNames(id, names)
        get(id)?.let { writeMeta(it.copy(transcriptModel = model, language = language)) }
        refresh()
        changed(id)
        return Kept(merged != segments, names.size)
    }

    private fun writeSegments(id: String, segments: List<Segment>) = writeSegments(File(dir(id), "transcript.json"), segments)

    private fun writeSegments(f: File, segments: List<Segment>) {
        val arr = JSONArray()
        segments.forEach {
            val o = JSONObject().put("s", it.startMs).put("e", it.endMs).put("t", it.text)
            if (it.speaker >= 0) o.put("k", it.speaker)
            arr.put(o)
        }
        f.writeText(arr.toString())
    }

    // ---- editing ----

    /** True when the user edited the transcript and the model's version is kept to go back to. */
    fun isEdited(id: String) = File(dir(id), "transcript.original.json").exists()

    /** Saves the user's edits. The first time, the model's version is kept so they can go back. */
    @Synchronized
    fun editTranscript(id: String, segments: List<Segment>) {
        val cur = File(dir(id), "transcript.json")
        val orig = File(dir(id), "transcript.original.json")
        if (!orig.exists() && cur.exists()) cur.copyTo(orig)
        writeSegments(id, segments.filter { it.text.isNotBlank() })
        _version.value = _version.value + 1
        changed(id)
    }

    /** Throws away the user's edits and goes back to what the model wrote. */
    @Synchronized
    fun restoreOriginalTranscript(id: String) {
        val orig = File(dir(id), "transcript.original.json")
        if (!orig.exists()) return
        orig.copyTo(File(dir(id), "transcript.json"), overwrite = true)
        orig.delete()
        _version.value = _version.value + 1
        changed(id)
    }

    // ---- speakers ----

    /** Names the user gave the speakers of a recording, by speaker number. */
    /** Words worth a second look (the live draft heard them differently), when the recording had live text. */
    fun unsureWords(id: String): List<LiveWords.Unsure> =
        File(dir(id), "unsure.json").takeIf { it.exists() }?.let { LiveWords.fromJson(it.readText()) } ?: emptyList()

    /** Short notes typed while recording, by the moment they were typed (ms from the start). */
    fun momentNotes(id: String): Map<Long, String> {
        val f = File(dir(id), "moment-notes.json")
        if (!f.exists()) return emptyMap()
        return runCatching {
            val o = JSONObject(f.readText())
            o.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to o.getString(k) } }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun saveMomentNotes(id: String, notes: Map<Long, String>) {
        if (notes.isEmpty()) return
        val o = JSONObject()
        notes.forEach { (at, text) -> o.put(at.toString(), text) }
        File(dir(id), "moment-notes.json").writeText(o.toString())
        _version.value = _version.value + 1
    }

    fun speakerNames(id: String): Map<Int, String> {
        val f = File(dir(id), "speakers.json")
        if (!f.exists()) return emptyMap()
        return runCatching {
            val o = JSONObject(f.readText())
            o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to o.getString(k) } }
                .filter { it.second.isNotBlank() }.toMap()
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun saveSpeakerNames(id: String, names: Map<Int, String>) {
        writeNames(id, names)
        _version.value = _version.value + 1
        changed(id)
    }

    private fun writeNames(id: String, names: Map<Int, String>) {
        val f = File(dir(id), "speakers.json")
        val clean = names.filterValues { it.isNotBlank() }
        if (clean.isEmpty()) { f.delete(); return }
        val o = JSONObject()
        clean.forEach { (k, v) -> o.put(k.toString(), v.trim()) }
        f.writeText(o.toString())
    }

    /** Voiceprints of this recording's speakers, by speaker number (see [Voiceprints]). */
    fun voices(id: String): Map<Int, FloatArray> {
        val f = File(dir(id), "voices.json")
        if (!f.exists()) return emptyMap()
        return runCatching {
            val o = JSONObject(f.readText())
            o.keys().asSequence().mapNotNull { k ->
                val v = o.getJSONArray(k)
                k.toIntOrNull()?.let { it to FloatArray(v.length()) { i -> v.getDouble(i).toFloat() } }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun saveVoices(id: String, voices: Map<Int, FloatArray>) {
        val f = File(dir(id), "voices.json")
        if (voices.isEmpty()) { f.delete(); return }
        val o = JSONObject()
        voices.forEach { (k, v) -> o.put(k.toString(), JSONArray().apply { v.forEach { put(it.toDouble()) } }) }
        f.writeText(o.toString())
    }

    /** Name suggestions the user turned down, as "speaker:name". */
    fun dismissedHints(id: String): Set<String> {
        val f = File(dir(id), "hints-no.json")
        if (!f.exists()) return emptySet()
        return runCatching { JSONArray(f.readText()).let { a -> List(a.length()) { a.getString(it) }.toSet() } }.getOrDefault(emptySet())
    }

    @Synchronized
    fun dismissHint(id: String, speaker: Int, name: String) {
        val all = dismissedHints(id) + "$speaker:${name.lowercase()}"
        File(dir(id), "hints-no.json").writeText(JSONArray(all.toList()).toString())
        _version.value = _version.value + 1
    }

    /**
     * New speaker labels for an existing transcript, from the diarizer's turns. The user's words
     * stay as they are, and names move to whichever new speaker took over that voice.
     * Returns how many names were kept.
     */
    @Synchronized
    fun saveSpeakers(id: String, turns: List<Triple<Long, Long, Int>>): Int {
        val old = transcript(id) ?: return 0
        val (labeled, original) = TranscriptMerge.relabel(old, originalTranscript(id), turns)
        val names = TranscriptMerge.carryNames(old, speakerNames(id), labeled)
        writeSegments(id, labeled)
        original?.let { writeSegments(File(dir(id), "transcript.original.json"), it) }
        writeNames(id, names)
        _version.value = _version.value + 1
        changed(id)
        return names.size
    }

    // ---- AI outputs ----

    /** To-dos ticked off in this note: item key to when it was ticked. Kept beside the note, on the phone. */
    fun ticks(id: String): Map<String, Long> {
        val f = File(dir(id), "ticks.json")
        if (!f.exists()) return emptyMap()
        return runCatching {
            val o = JSONObject(f.readText())
            o.keys().asSequence().associateWith { o.getLong(it) }
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun setTick(id: String, key: String, done: Boolean) {
        if (!dir(id).exists()) return
        val now = ticks(id).toMutableMap()
        if (done) now[key] = System.currentTimeMillis() else now.remove(key)
        val o = JSONObject()
        now.forEach { (k, v) -> o.put(k, v) }
        File(dir(id), "ticks.json").writeText(o.toString())
        _version.value = _version.value + 1
    }

    /** Days picked by hand for this note's to-dos: item key to the day (epoch day). Kept beside the note. */
    fun schedules(id: String): Map<String, Long> {
        val f = File(dir(id), "schedule.json")
        if (!f.exists()) return emptyMap()
        return runCatching {
            val o = JSONObject(f.readText())
            o.keys().asSequence().associateWith { o.getLong(it) }
        }.getOrDefault(emptyMap())
    }

    /** Sets the day for a to-do, or clears it (null) so it goes back to what was said. */
    @Synchronized
    fun setSchedule(id: String, key: String, epochDay: Long?) {
        if (!dir(id).exists()) return
        val now = schedules(id).toMutableMap()
        if (epochDay != null) now[key] = epochDay else now.remove(key)
        val o = JSONObject()
        now.forEach { (k, v) -> o.put(k, v) }
        File(dir(id), "schedule.json").writeText(o.toString())
        _version.value = _version.value + 1
    }

    fun output(id: String, type: OutputType): String? =
        File(dir(id), "outputs/${type.key}.md").takeIf { it.exists() }?.readText()

    fun askQuestion(id: String): String? =
        File(dir(id), "outputs/ask_question.txt").takeIf { it.exists() }?.readText()

    @Synchronized
    fun saveOutput(id: String, type: OutputType, text: String, question: String? = null) {
        val out = File(dir(id), "outputs").apply { mkdirs() }
        File(out, "${type.key}.md").writeText(text)
        if (question != null) File(out, "ask_question.txt").writeText(question)
        _version.value = _version.value + 1
        changed(id)
    }

    /** Saves several outputs at once and removes [remove], so the note changes in one step. */
    @Synchronized
    fun saveOutputs(id: String, texts: Map<OutputType, String>, remove: Set<OutputType> = emptySet()) {
        val out = File(dir(id), "outputs").apply { mkdirs() }
        texts.forEach { (type, text) -> File(out, "${type.key}.md").writeText(text) }
        remove.forEach { File(out, "${it.key}.md").delete() }
        _version.value = _version.value + 1
        changed(id)
    }

    // ---- search ----

    /** Transcript and AI output text, original and lower case, cached until the files change. */
    class SearchText(val stamp: Long, val text: String, val lower: String)

    private val textCache = java.util.concurrent.ConcurrentHashMap<String, SearchText>()

    fun searchText(id: String): SearchText {
        val d = dir(id)
        val files = listOf(File(d, "transcript.json"), File(d, "speakers.json")) + OutputType.entries.map { File(d, "outputs/${it.key}.md") }
        val stamp = files.sumOf { if (it.exists()) it.lastModified() + it.length() else 0L }
        textCache[id]?.takeIf { it.stamp == stamp }?.let { return it }
        val text = buildString {
            transcript(id)?.let { segs -> append(segs.joinToString(" ") { it.text.trim() }) }
            speakerNames(id).values.forEach { append("\n").append(it) }
            OutputType.entries.forEach { t -> output(id, t)?.let { append("\n\n").append(it) } }
        }
        return SearchText(stamp, text, text.lowercase()).also { textCache[id] = it }
    }

    fun status(id: String): RecordingStatus {
        val d = dir(id)
        val outs = OutputType.entries.filter { File(d, "outputs/${it.key}.md").exists() }.toSet()
        return RecordingStatus(File(d, "transcript.json").exists(), outs)
    }
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key) || !has(key)) null else optString(key)
