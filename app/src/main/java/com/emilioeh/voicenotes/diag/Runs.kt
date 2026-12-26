package com.emilioeh.voicenotes.diag

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the app was up to at one moment. Kept in a file all the time, so it's still there after Android closes the app. */
data class RunState(
    /** One of the app's own pages was showing. */
    val onScreen: Boolean = false,
    val recording: Boolean = false,
    /** Things the user asked for that stop when the app closes, like notes being written. */
    val work: List<String> = emptyList(),
    /** The work done by itself while the phone charges. Android stops it at will and starts it again another night. */
    val charging: Boolean = false,
    /** The large model in memory, if any. */
    val model: String? = null,
) {
    /** A close right now would be noticed: it's in front of the user, or something they asked for is lost. */
    val matters: Boolean get() = onScreen || recording || work.isNotEmpty()

    fun describe(): String = buildList {
        add(if (onScreen) "on the screen" else "in the background")
        if (recording) add("recording")
        addAll(work)
        if (charging) add("doing its work for while the phone charges")
        if (size == 1 && !onScreen) add("doing nothing")
    }.joinToString(", ")

    fun toJson(): String = JSONObject().put("screen", onScreen).put("recording", recording).put("work", JSONArray(work))
        .put("charging", charging).apply { if (model != null) put("model", model) }.toString()

    companion object {
        fun fromJson(s: String): RunState = JSONObject(s).let { o ->
            val w = o.optJSONArray("work") ?: JSONArray()
            RunState(
                o.optBoolean("screen"), o.optBoolean("recording"), (0 until w.length()).map { w.getString(it) },
                o.optBoolean("charging"), o.optString("model").ifBlank { null },
            )
        }
    }
}

/**
 * One folder for each time the app ran, from its start until it was closed: its steps, its engine log and what
 * it was up to last. A report about a close reads the folder of that run, never what came after.
 */
class Runs(private val dir: File) {

    class Run(val folder: File, val startedAt: Long, val pid: Int) {
        val steps get() = File(folder, "steps.txt")
        val engineLog get() = File(folder, "engine.log")
        val state: RunState? get() = runCatching { RunState.fromJson(File(folder, "state.json").readText()) }.getOrNull()

        fun save(state: RunState) {
            val tmp = File(folder, "state.json.tmp")
            tmp.writeText(state.toJson())
            tmp.renameTo(File(folder, "state.json"))
        }

        fun lastSteps(n: Int): List<String> = runCatching { steps.readLines().takeLast(n) }.getOrDefault(emptyList())
        fun lastEngineLines(n: Int): List<String> = runCatching { engineLog.readLines().takeLast(n) }.getOrDefault(emptyList())
    }

    fun start(now: Long, pid: Int): Run {
        val f = File(dir, "$now-$pid").apply { mkdirs() }
        // Android remembers the last 16 closes, so a few more runs than that is enough.
        all().dropLast(KEPT).forEach { it.folder.deleteRecursively() }
        return Run(f, now, pid)
    }

    /** Oldest first. */
    fun all(): List<Run> = dir.listFiles().orEmpty().mapNotNull { f ->
        val p = f.name.split('-')
        val at = p.getOrNull(0)?.toLongOrNull()
        val pid = p.getOrNull(1)?.toIntOrNull()
        if (at == null || pid == null) null else Run(f, at, pid)
    }.sortedBy { it.startedAt }

    /** The run that ended with the close of process [pid] at [closedAt]. */
    fun endedAt(closedAt: Long, pid: Int): Run? = all().lastOrNull { it.pid == pid && it.startedAt <= closedAt }

    companion object {
        private const val KEPT = 24

        /** With the day, since a report can be about last night. The engine log uses the same form. */
        fun stamp(at: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at))
    }
}
