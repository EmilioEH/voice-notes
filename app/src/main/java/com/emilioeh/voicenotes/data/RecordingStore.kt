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
    CLEAN("clean", "Clean transcript"),
    ASK("ask", "Ask"),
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

    fun transcript(id: String): List<Segment>? {
        val f = File(dir(id), "transcript.json")
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Segment(o.getLong("s"), o.getLong("e"), o.getString("t"), o.optInt("k", -1))
            }
        }.getOrNull()
    }

    @Synchronized
    fun saveTranscript(id: String, segments: List<Segment>, model: String, language: String?) {
        writeSegments(id, segments)
        // A new transcript gets fresh speaker labels and no saved edits.
        File(dir(id), "speakers.json").delete()
        File(dir(id), "transcript.original.json").delete()
        get(id)?.let { writeMeta(it.copy(transcriptModel = model, language = language)) }
        refresh()
        changed(id)
    }

    private fun writeSegments(id: String, segments: List<Segment>) {
        val arr = JSONArray()
        segments.forEach {
            val o = JSONObject().put("s", it.startMs).put("e", it.endMs).put("t", it.text)
            if (it.speaker >= 0) o.put("k", it.speaker)
            arr.put(o)
        }
        File(dir(id), "transcript.json").writeText(arr.toString())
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
        val o = JSONObject()
        names.filterValues { it.isNotBlank() }.forEach { (k, v) -> o.put(k.toString(), v.trim()) }
        File(dir(id), "speakers.json").writeText(o.toString())
        _version.value = _version.value + 1
        changed(id)
    }

    /** Replaces the speaker labels of an existing transcript. Names are cleared, since the numbers changed. */
    @Synchronized
    fun saveSpeakers(id: String, segments: List<Segment>) {
        writeSegments(id, segments)
        File(dir(id), "speakers.json").delete()
        _version.value = _version.value + 1
        changed(id)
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
