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
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("createdAt", createdAt)
        .put("durationMs", durationMs)
        .put("audioFileName", audioFileName)
        .put("source", source)
        .put("transcriptModel", transcriptModel ?: JSONObject.NULL)
        .put("language", language ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Recording(
            id = o.getString("id"),
            title = o.optString("title", "Recording"),
            createdAt = o.optLong("createdAt"),
            durationMs = o.optLong("durationMs"),
            audioFileName = o.getString("audioFileName"),
            source = o.optString("source", "recorded"),
            transcriptModel = o.optStringOrNull("transcriptModel"),
            language = o.optStringOrNull("language"),
        )
    }
}

data class Segment(val startMs: Long, val endMs: Long, val text: String)

enum class OutputType(val key: String, val label: String) {
    SUMMARY("summary", "Summary"),
    TODOS("todos", "To-dos"),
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
    fun create(title: String, source: String, extension: String): Recording {
        val id = UUID.randomUUID().toString()
        val ext = extension.trimStart('.').ifBlank { "audio" }.lowercase()
        val r = Recording(
            id = id,
            title = title,
            createdAt = System.currentTimeMillis(),
            durationMs = 0,
            audioFileName = "audio.$ext",
            source = source,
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
    }

    private fun writeMeta(r: Recording) {
        File(dir(r.id), "meta.json").writeText(r.toJson().toString(2))
    }

    @Synchronized
    fun delete(id: String) {
        dir(id).deleteRecursively()
        refresh()
    }

    // ---- transcript ----

    fun transcript(id: String): List<Segment>? {
        val f = File(dir(id), "transcript.json")
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Segment(o.getLong("s"), o.getLong("e"), o.getString("t"))
            }
        }.getOrNull()
    }

    @Synchronized
    fun saveTranscript(id: String, segments: List<Segment>, model: String, language: String?) {
        val arr = JSONArray()
        segments.forEach { arr.put(JSONObject().put("s", it.startMs).put("e", it.endMs).put("t", it.text)) }
        File(dir(id), "transcript.json").writeText(arr.toString())
        get(id)?.let { writeMeta(it.copy(transcriptModel = model, language = language)) }
        refresh()
    }

    // ---- AI outputs ----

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
    }

    fun status(id: String): RecordingStatus {
        val d = dir(id)
        val outs = OutputType.entries.filter { File(d, "outputs/${it.key}.md").exists() }.toSet()
        return RecordingStatus(File(d, "transcript.json").exists(), outs)
    }
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key) || !has(key)) null else optString(key)
