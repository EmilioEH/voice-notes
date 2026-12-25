package com.emilioeh.voicenotes.diag

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One transcription attempt, kept so models can be compared on this phone. */
data class TranscriptRun(
    val id: String,
    val startedAt: Long,
    val recordingId: String,
    val recordingTitle: String,
    val modelId: String,
    val modelName: String,
    val engine: String,
    val audioMs: Long,
    val prepMs: Long,
    val loadMs: Long,
    val transcribeMs: Long,
    val threads: Int,
    val carefulMode: Boolean,
    val languageSetting: String,
    val languageDetected: String?,
    val words: Int,
    val segments: Int,
    val outcome: String, // finished, failed, stopped
    val error: String?,
    val peakMemoryMb: Int,
    val batteryStart: Int,
    val batteryEnd: Int,
    val tempStartC: Float,
    val tempEndC: Float,
    val worstThermal: Int, // PowerManager.THERMAL_STATUS_*
    val charging: Boolean,
    val backgroundPercent: Int, // share of the run with the app not on screen
    val diffModel: String? = null, // the other model this transcript was compared with
    val diffPercent: Float? = null, // word difference from that model's transcript
    val rating: Int? = null,
    val device: String = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
    val appVersion: String = "",
    val speakerMs: Long = 0, // time spent finding speakers
    val speakers: Int = 0, // how many speakers were found (0 when not run)
    val editPercent: Float? = null, // share of words the user changed when editing this transcript
) {
    /** How many times faster than the audio's own length. */
    val speed: Float get() = if (transcribeMs > 0) audioMs.toFloat() / transcribeMs else 0f

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("startedAt", startedAt); put("recordingId", recordingId)
        put("recordingTitle", recordingTitle); put("modelId", modelId); put("modelName", modelName)
        put("engine", engine); put("audioMs", audioMs); put("prepMs", prepMs); put("loadMs", loadMs)
        put("transcribeMs", transcribeMs); put("threads", threads); put("carefulMode", carefulMode)
        put("languageSetting", languageSetting); put("languageDetected", languageDetected ?: JSONObject.NULL)
        put("words", words); put("segments", segments); put("outcome", outcome)
        put("error", error ?: JSONObject.NULL); put("peakMemoryMb", peakMemoryMb)
        put("batteryStart", batteryStart); put("batteryEnd", batteryEnd)
        put("tempStartC", tempStartC.toDouble()); put("tempEndC", tempEndC.toDouble())
        put("worstThermal", worstThermal); put("charging", charging)
        put("backgroundPercent", backgroundPercent)
        put("diffModel", diffModel ?: JSONObject.NULL)
        put("diffPercent", diffPercent?.toDouble() ?: JSONObject.NULL)
        put("rating", rating ?: JSONObject.NULL); put("device", device); put("appVersion", appVersion)
        put("speakerMs", speakerMs); put("speakers", speakers)
        put("editPercent", editPercent?.toDouble() ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(o: JSONObject) = TranscriptRun(
            id = o.getString("id"), startedAt = o.optLong("startedAt"),
            recordingId = o.optString("recordingId"), recordingTitle = o.optString("recordingTitle"),
            modelId = o.optString("modelId"), modelName = o.optString("modelName"),
            engine = o.optString("engine"), audioMs = o.optLong("audioMs"), prepMs = o.optLong("prepMs"),
            loadMs = o.optLong("loadMs"), transcribeMs = o.optLong("transcribeMs"),
            threads = o.optInt("threads"), carefulMode = o.optBoolean("carefulMode"),
            languageSetting = o.optString("languageSetting"),
            languageDetected = o.strOrNull("languageDetected"),
            words = o.optInt("words"), segments = o.optInt("segments"), outcome = o.optString("outcome"),
            error = o.strOrNull("error"), peakMemoryMb = o.optInt("peakMemoryMb"),
            batteryStart = o.optInt("batteryStart", -1), batteryEnd = o.optInt("batteryEnd", -1),
            tempStartC = o.optDouble("tempStartC", 0.0).toFloat(), tempEndC = o.optDouble("tempEndC", 0.0).toFloat(),
            worstThermal = o.optInt("worstThermal"), charging = o.optBoolean("charging"),
            backgroundPercent = o.optInt("backgroundPercent"),
            diffModel = o.strOrNull("diffModel"),
            diffPercent = if (o.isNull("diffPercent") || !o.has("diffPercent")) null else o.optDouble("diffPercent").toFloat(),
            rating = if (o.isNull("rating") || !o.has("rating")) null else o.optInt("rating"),
            device = o.optString("device"), appVersion = o.optString("appVersion"),
            speakerMs = o.optLong("speakerMs"), speakers = o.optInt("speakers"),
            editPercent = if (o.isNull("editPercent") || !o.has("editPercent")) null else o.optDouble("editPercent").toFloat(),
        )

        private fun JSONObject.strOrNull(k: String) = if (isNull(k) || !has(k)) null else optString(k)

        fun thermalLabel(s: Int) = when (s) {
            0 -> "normal"
            1 -> "light"
            2 -> "moderate"
            3 -> "severe"
            4 -> "critical"
            5 -> "emergency"
            6 -> "shutdown"
            else -> "unknown"
        }
    }
}

/**
 * Stores transcript runs in filesDir/runs/: runs.jsonl (one run per line) and the transcript
 * text of each finished run, used to compare models on the same recording.
 */
class RunLog(private val context: Context) {
    private val dir = File(context.filesDir, "runs").apply { mkdirs() }
    private val file = File(dir, "runs.jsonl")

    private val _runs = MutableStateFlow(read())
    val runs: StateFlow<List<TranscriptRun>> = _runs.asStateFlow()

    private fun read(): List<TranscriptRun> = runCatching {
        if (!file.exists()) emptyList()
        else file.readLines().filter { it.isNotBlank() }.mapNotNull {
            runCatching { TranscriptRun.fromJson(JSONObject(it)) }.getOrNull()
        }.sortedByDescending { it.startedAt }
    }.getOrDefault(emptyList())

    private fun writeAll(list: List<TranscriptRun>) {
        file.writeText(list.sortedBy { it.startedAt }.joinToString("\n") { it.toJson().toString() } + "\n")
        _runs.value = list.sortedByDescending { it.startedAt }
    }

    /** Reads the runs again after they were brought back from a saved copy. */
    @Synchronized
    fun reload() { _runs.value = read() }

    fun newId(): String = UUID.randomUUID().toString()

    /** Told after every change, so the copy in the user's chosen folder stays current. */
    @Volatile var onChange: (() -> Unit)? = null
    private fun changed() { runCatching { onChange?.invoke() } }

    @Synchronized
    fun add(run: TranscriptRun, transcriptText: String?) {
        var r = run
        if (transcriptText != null) {
            File(dir, "${run.id}.txt").writeText(transcriptText)
            // Compare with the latest finished run of the same recording by a different model.
            val other = _runs.value.firstOrNull {
                it.recordingId == run.recordingId && it.outcome == "finished" && it.modelId != run.modelId &&
                    File(dir, "${it.id}.txt").exists()
            }
            if (other != null) {
                val pct = wordDifference(File(dir, "${other.id}.txt").readText(), transcriptText)
                r = r.copy(diffModel = other.modelName, diffPercent = pct)
            }
        }
        file.appendText(r.toJson().toString() + "\n")
        _runs.value = (listOf(r) + _runs.value).sortedByDescending { it.startedAt }
        changed()
    }

    fun latestFinishedFor(recordingId: String): TranscriptRun? =
        _runs.value.firstOrNull { it.recordingId == recordingId && it.outcome == "finished" }

    /**
     * Records how much of the latest transcript of a recording the user changed, compared with
     * what the model wrote. [text] is the edited transcript, or null when they went back to the original.
     */
    @Synchronized
    fun recordEdit(recordingId: String, text: String?) {
        val run = latestFinishedFor(recordingId) ?: return
        val original = File(dir, "${run.id}.txt").takeIf { it.exists() }?.readText() ?: return
        val pct = text?.let { wordDifference(original, it) }
        writeAll(_runs.value.map { if (it.id == run.id) it.copy(editPercent = pct) else it })
        changed()
    }

    @Synchronized
    fun rate(runId: String, stars: Int) {
        writeAll(_runs.value.map { if (it.id == runId) it.copy(rating = stars) else it })
        changed()
    }

    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
        _runs.value = emptyList()
        changed()
    }

    /** All runs as a CSV file in the cache, ready to share. */
    fun exportCsv(): File {
        val out = File(context.cacheDir, "exports/voice-notes-transcript-runs.csv")
        out.parentFile?.mkdirs()
        out.writeText(csvText())
        return out
    }

    /** All runs as CSV text, one row per run. */
    fun csvText(): String {
        val header = listOf(
            "started", "recording", "model", "engine", "audio_seconds", "prep_seconds", "load_seconds",
            "transcribe_seconds", "speed_x_realtime", "outcome", "error", "words", "segments",
            "language_setting", "language_detected", "threads", "careful_mode", "peak_memory_mb",
            "battery_start_pct", "battery_end_pct", "battery_used_pct", "temp_start_c", "temp_end_c",
            "worst_heat_level", "charging", "background_pct", "compared_with", "word_difference_pct",
            "rating", "device", "app_version", "speaker_seconds", "speakers_found", "edited_words_pct",
        )
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        val rows = _runs.value.sortedBy { it.startedAt }.map { r ->
            listOf(
                fmt.format(java.util.Date(r.startedAt)), r.recordingTitle, r.modelName, r.engine,
                sec(r.audioMs), sec(r.prepMs), sec(r.loadMs), sec(r.transcribeMs), "%.2f".format(r.speed),
                r.outcome, r.error ?: "", r.words.toString(), r.segments.toString(),
                r.languageSetting, r.languageDetected ?: "", r.threads.toString(), r.carefulMode.toString(),
                r.peakMemoryMb.toString(), r.batteryStart.toString(), r.batteryEnd.toString(),
                (r.batteryStart - r.batteryEnd).toString(), "%.1f".format(r.tempStartC), "%.1f".format(r.tempEndC),
                TranscriptRun.thermalLabel(r.worstThermal), r.charging.toString(), r.backgroundPercent.toString(),
                r.diffModel ?: "", r.diffPercent?.let { "%.1f".format(it) } ?: "", r.rating?.toString() ?: "",
                r.device, r.appVersion, sec(r.speakerMs), r.speakers.toString(),
                r.editPercent?.let { "%.1f".format(it) } ?: "",
            )
        }
        return (listOf(header) + rows).joinToString("\n") { row -> row.joinToString(",") { csv(it) } } + "\n"
    }

    private fun sec(ms: Long) = "%.1f".format(ms / 1000.0)
    private fun csv(v: String) = if (v.any { it == ',' || it == '"' || it == '\n' }) "\"" + v.replace("\"", "\"\"") + "\"" else v

    companion object {
        /** Word-level edit distance as a percent of the first transcript's length. */
        fun wordDifference(a: String, b: String): Float {
            fun words(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s']"), " ")
                .split(Regex("\\s+")).filter { it.isNotBlank() }
            val x = words(a)
            val y = words(b)
            if (x.isEmpty()) return if (y.isEmpty()) 0f else 100f
            // Keep memory small on long transcripts: two rows only.
            var prev = IntArray(y.size + 1) { it }
            var cur = IntArray(y.size + 1)
            for (i in 1..x.size) {
                cur[0] = i
                for (j in 1..y.size) {
                    val cost = if (x[i - 1] == y[j - 1]) 0 else 1
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                }
                val t = prev; prev = cur; cur = t
            }
            return prev[y.size] * 100f / x.size
        }
    }
}

/** Samples memory, heat and whether the app is on screen while a run goes. */
class RunSampler(private val context: Context, private val isForeground: () -> Boolean) {
    @Volatile private var running = false
    private var thread: Thread? = null

    @Volatile var peakRssKb = 0L; private set
    @Volatile var worstThermal = 0; private set
    @Volatile private var samples = 0
    @Volatile private var backgroundSamples = 0

    fun start() {
        running = true
        sample()
        thread = Thread({
            while (running) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                sample()
            }
        }, "run-sampler").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        sample()
    }

    val backgroundPercent: Int get() = if (samples == 0) 0 else backgroundSamples * 100 / samples

    private fun sample() {
        runCatching {
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmRSS:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.let { if (it > peakRssKb) peakRssKb = it }
        }
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            val t = pm.currentThermalStatus
            if (t > worstThermal) worstThermal = t
        }
        samples++
        if (!isForeground()) backgroundSamples++
    }

    data class Battery(val percent: Int, val tempC: Float, val charging: Boolean)

    companion object {
        fun battery(context: Context): Battery {
            val i: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
            val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            return Battery(if (level >= 0 && scale > 0) level * 100 / scale else -1, temp, plugged)
        }
    }
}
