package com.emilioeh.voicenotes.models

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.emilioeh.voicenotes.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class DownloadProgress(
    val downloaded: Long,
    val total: Long,
    val failed: String? = null,
    /** What the download is waiting on, when it isn't moving (e.g. "Waiting for Wi-Fi"). */
    val note: String? = null,
) {
    val fraction: Float? get() = if (total > 0) downloaded.toFloat() / total else null
}

/**
 * Downloads, lists and deletes models. Downloads go through Android's DownloadManager,
 * which handles big files, retries and shows its own notification.
 */
class ModelManager(private val context: Context, private val settings: Settings) {

    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)
    private val dm = context.getSystemService(DownloadManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var poller: Job? = null
    /** Downloads the app runs itself (voice models), by model id. */
    private val direct = java.util.concurrent.ConcurrentHashMap<String, Job>()

    val baseDir: File = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }

    private val _models = MutableStateFlow(allModels())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    /** Set after the first look at the disk, so later changes count as new downloads. */
    private var started = false

    init {
        refreshInstalled()
        started = true
        if (activeDownloads().isNotEmpty()) startPolling()
        upgradeSpeakerModel()
        upgradeLiveModel()
    }

    /**
     * Live text moved to the fast 0.16 second version of the same model. A phone that had the
     * 1.1 second one gets the new one on its own (same size), and the old folder goes.
     */
    private fun upgradeLiveModel() {
        val m = byId(ModelCatalog.LIVE_ID) ?: return
        val olds = ModelCatalog.OLD_LIVE_SUBDIRS.map { File(File(baseDir, ModelKind.LIVE.folder), it) }.filter { it.exists() }
        if (olds.isEmpty()) return
        olds.forEach { runCatching { it.deleteRecursively() } }
        if (m.id !in _installed.value && m.id !in activeModelIds()) runCatching { download(m) }
    }

    /**
     * Speaker labels changed models (a Mandarin voice model, then pyannote, now Nemotron). Phones
     * that had an older set get the missing files on their own, and old files go once it's all here.
     */
    private fun upgradeSpeakerModel() {
        val m = byId(ModelCatalog.SPEAKER_ID) ?: return
        val old = listOf(ModelCatalog.OLD_SPEAKER_EMBEDDING, ModelCatalog.OLD_SPEAKER_SEGMENTATION).map { File(dir(m), it) }
        if (m.id in _installed.value) {
            old.forEach { it.delete() }
            return
        }
        val hadOlder = old.any { it.exists() } || File(dir(m), ModelCatalog.SPEAKER_EMBEDDING).exists()
        if (hadOlder && m.id !in activeModelIds()) {
            runCatching { download(m) }
        }
    }

    /** Folder that holds a model's files. */
    fun dir(m: ModelInfo): File = File(baseDir, m.kind.folder).let { if (m.subdir != null) File(it, m.subdir) else it }
    /** The model's main file. */
    fun file(m: ModelInfo) = File(dir(m), m.file)
    private fun target(m: ModelInfo, name: String) = File(dir(m), name)
    private fun partFile(m: ModelInfo, name: String) = File(dir(m), "$name.part")

    // Active downloads are stored as "modelId::fileName" -> DownloadManager id.
    private fun keyOf(m: ModelInfo, name: String) = "${m.id}::$name"
    private fun modelIdOf(key: String) = key.substringBefore("::")
    private fun fileOf(key: String, m: ModelInfo?) = key.substringAfter("::", "").ifEmpty { m?.file ?: "" }
    private fun activeModelIds(): Set<String> =
        activeDownloads().keys.map { modelIdOf(it) }.toSet() + direct.filterValues { it.isActive }.keys

    fun byId(id: String?): ModelInfo? = id?.let { i -> _models.value.firstOrNull { it.id == i } }

    fun installedOf(kind: ModelKind): List<ModelInfo> =
        _models.value.filter { it.kind == kind && it.id in _installed.value }

    /** The selected model of a kind, falling back to the first installed one. */
    fun selected(kind: ModelKind): ModelInfo? {
        val id = when (kind) {
            ModelKind.WHISPER -> settings.current.whisperModelId
            ModelKind.LLM -> settings.current.llmModelId
            ModelKind.SPEAKER, ModelKind.VOICE, ModelKind.SEARCH, ModelKind.LIVE -> null
        }
        return byId(id)?.takeIf { it.id in _installed.value } ?: installedOf(kind).firstOrNull()
    }

    fun select(m: ModelInfo) {
        settings.update {
            when (m.kind) {
                ModelKind.WHISPER -> copy(whisperModelId = m.id)
                ModelKind.LLM -> copy(llmModelId = m.id)
                ModelKind.SPEAKER, ModelKind.VOICE, ModelKind.SEARCH, ModelKind.LIVE -> this
            }
        }
    }

    /** Looks again at which models are on the phone, for files placed there by hand (or by tests). */
    fun rescan() = refreshInstalled()

    private fun refreshInstalled() {
        val active = activeModelIds()
        val before = _installed.value
        val now = _models.value
            .filter { m -> m.id !in active && m.allFiles.all { target(m, it).exists() } }
            .map { it.id }.toSet()
        _installed.value = now
        if (!started) return
        // Parakeet v2 is the better model for English: once it's downloaded it takes over from v3,
        // unless another model was picked by hand.
        val v2 = ModelCatalog.ENGLISH_SPEECH_ID
        if (v2 in now && v2 !in before && settings.current.whisperModelId in setOf(null, ModelCatalog.MULTILINGUAL_SPEECH_ID)) {
            byId(v2)?.let { select(it) }
        }
        if (ModelCatalog.SPEAKER_ID in now && ModelCatalog.SPEAKER_ID !in before) {
            byId(ModelCatalog.SPEAKER_ID)?.let { m ->
                File(dir(m), ModelCatalog.OLD_SPEAKER_EMBEDDING).delete()
                File(dir(m), ModelCatalog.OLD_SPEAKER_SEGMENTATION).delete()
            }
        }
    }

    // ---------- custom models from Hugging Face ----------

    private fun allModels(): List<ModelInfo> = ModelCatalog.builtIn + customModels()

    private fun customModels(): List<ModelInfo> = runCatching {
        val arr = JSONArray(prefs.getString("custom", "[]"))
        (0 until arr.length()).map { ModelInfo.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun addCustom(kind: ModelKind, repo: String, file: String, size: Long): ModelInfo {
        val id = "hf:$repo/$file"
        _models.value.firstOrNull { it.id == id }?.let { return it }
        val m = ModelInfo(
            id = id, kind = kind,
            name = file.substringAfterLast('/').removeSuffix(".gguf").removeSuffix(".bin"),
            description = "From Hugging Face: $repo",
            repo = repo, file = file, sizeBytes = size, custom = true,
        )
        val arr = JSONArray()
        (customModels() + m).forEach { arr.put(it.toJson()) }
        prefs.edit().putString("custom", arr.toString()).apply()
        _models.value = allModels()
        return m
    }

    // ---------- downloads ----------

    fun freeBytes(): Long = runCatching { StatFs(baseDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)

    /** Starts a download. Returns an error message, or null on success. */
    fun download(m: ModelInfo): String? {
        if (m.id in activeModelIds()) return null
        if (m.sizeBytes > 0 && freeBytes() < m.sizeBytes + 500_000_000L) {
            return "Not enough free space for ${m.name}. It needs ${formatBytes(m.sizeBytes)}."
        }
        dir(m).mkdirs()
        if (m.kind == ModelKind.VOICE || m.kind == ModelKind.SEARCH) {
            downloadDirect(m)
            return null
        }
        val map = activeDownloads().toMutableMap()
        for (name in m.allFiles) {
            if (target(m, name).exists()) continue
            val part = partFile(m, name)
            part.delete()
            val req = DownloadManager.Request(Uri.parse(m.urlOf(name)))
                .setTitle("Vox Motif: ${m.name}" + if (m.extraFiles.isNotEmpty()) " ($name)" else "")
                .setDescription(formatBytes(m.sizeBytes))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
                .setDestinationUri(Uri.fromFile(part))
            map[keyOf(m, name)] = dm.enqueue(req)
        }
        saveActive(map)
        _downloads.value = _downloads.value + (m.id to DownloadProgress(0, m.sizeBytes))
        startPolling()
        return null
    }

    fun cancelDownload(m: ModelInfo) {
        direct.remove(m.id)?.cancel()
        val map = activeDownloads().toMutableMap()
        map.keys.filter { modelIdOf(it) == m.id }.forEach { k -> map.remove(k)?.let { dm.remove(it) } }
        saveActive(map)
        m.allFiles.forEach { partFile(m, it).delete() }
        _downloads.value = _downloads.value - m.id
        refreshInstalled()
    }

    fun clearFailure(m: ModelInfo) {
        _downloads.value = _downloads.value - m.id
    }

    fun delete(m: ModelInfo) {
        cancelDownload(m)
        m.allFiles.forEach { target(m, it).delete() }
        if (m.subdir != null) dir(m).deleteRecursively()
        refreshInstalled()
    }

    private fun activeDownloads(): Map<String, Long> = runCatching {
        val o = JSONObject(prefs.getString("active", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())

    private fun saveActive(map: Map<String, Long>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString("active", o.toString()).apply()
    }

    private fun startPolling() {
        if (poller?.isActive == true) return
        poller = scope.launch {
            while (isActive) {
                val active = activeDownloads()
                if (active.isEmpty()) break
                pollOnce(active)
                delay(1000)
            }
        }
    }

    private fun pollOnce(active: Map<String, Long>) {
        val remaining = active.toMutableMap()
        val failures = mutableMapOf<String, String>()
        val doneBytes = mutableMapOf<String, Long>() // per model, bytes of files still downloading
        val notes = mutableMapOf<String, String>()
        for ((key, downloadId) in active) {
            val modelId = modelIdOf(key)
            val m = byId(modelId)
            val name = fileOf(key, m)
            val cursor = dm.query(DownloadManager.Query().setFilterById(downloadId))
            if (cursor == null || !cursor.moveToFirst()) {
                cursor?.close()
                remaining.remove(key)
                failures[modelId] = "The download was cancelled"
                continue
            }
            cursor.use { c ->
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        remaining.remove(key)
                        if (m != null) {
                            val t = target(m, name)
                            t.delete()
                            if (!partFile(m, name).renameTo(t)) failures[modelId] = "Could not save the downloaded file"
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        remaining.remove(key)
                        dm.remove(downloadId)
                        failures[modelId] = failureText(reason)
                    }
                    else -> {
                        doneBytes[modelId] = (doneBytes[modelId] ?: 0L) + done.coerceAtLeast(0)
                        val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        when (status) {
                            DownloadManager.STATUS_PAUSED -> notes[modelId] = pausedText(reason)
                            DownloadManager.STATUS_PENDING -> if (done <= 0) notes[modelId] = "Waiting for Android to start the download"
                        }
                    }
                }
            }
        }
        // A failed file fails the whole model: stop its other files too.
        for ((modelId, _) in failures) {
            remaining.keys.filter { modelIdOf(it) == modelId }.forEach { k -> remaining.remove(k)?.let { dm.remove(it) } }
            byId(modelId)?.let { m -> m.allFiles.forEach { partFile(m, it).delete() } }
        }
        saveActive(remaining)

        val progress = _downloads.value.filter { (id, p) -> p.failed != null || direct[id]?.isActive == true }.toMutableMap()
        val stillActive = remaining.keys.map { modelIdOf(it) }.toSet()
        for (modelId in stillActive) {
            val m = byId(modelId) ?: continue
            val finished = m.allFiles.sumOf { n -> target(m, n).takeIf { it.exists() }?.length() ?: 0L }
            progress[modelId] = DownloadProgress(finished + (doneBytes[modelId] ?: 0L), m.sizeBytes, note = notes[modelId])
        }
        failures.forEach { (id, msg) -> progress[id] = DownloadProgress(0, 0, msg) }
        _downloads.value = progress
        refreshInstalled()
    }

    private fun pausedText(reason: Int) = when (reason) {
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi. Android holds big downloads until you're on Wi-Fi."
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for an internet connection"
        DownloadManager.PAUSED_WAITING_TO_RETRY -> "The connection dropped. Android will retry by itself."
        else -> "Paused by Android"
    }

    // ---------- downloads the app runs itself ----------

    /**
     * Downloads a model's files over HTTPS inside the app, resuming a partial file. Used for
     * read-aloud voices, where Android's DownloadManager could sit at 0 with no reason shown
     * (it can hold files over its mobile-data size limit for Wi-Fi without saying so).
     */
    private fun downloadDirect(m: ModelInfo) {
        if (direct[m.id]?.isActive == true) return
        _downloads.value = _downloads.value + (m.id to DownloadProgress(0, m.sizeBytes, note = "Connecting to Hugging Face…"))
        val job = scope.launch {
            val what = "downloading ${m.name}"
            com.emilioeh.voicenotes.diag.CrashReporter.working(what, true)
            try {
                for (name in m.allFiles) {
                    if (target(m, name).exists()) continue
                    fetchFile(m, name)
                }
                _downloads.value = _downloads.value - m.id
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (direct.containsKey(m.id)) { // not cancelled
                    _downloads.value = _downloads.value + (m.id to DownloadProgress(0, 0, failed = directFailureText(e)))
                }
            } finally {
                com.emilioeh.voicenotes.diag.CrashReporter.working(what, false)
                direct.remove(m.id)
                refreshInstalled()
            }
        }
        direct[m.id] = job
        refreshInstalled()
    }

    private class HttpFailure(val code: Int) : Exception("HTTP $code")

    private suspend fun fetchFile(m: ModelInfo, name: String) {
        val part = partFile(m, name)
        part.parentFile?.mkdirs() // some files may sit in a subfolder
        var url = URL(m.urlOf(name))
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            val have = if (part.exists()) part.length() else 0L
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "VoiceNotes-Android")
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw HttpFailure(code)
                conn.disconnect()
                if (++redirects > 8) throw HttpFailure(code)
                url = URL(url, loc)
                continue
            }
            if (code == 416 && have > 0) { // the part file is already complete
                conn.disconnect()
                break
            }
            if (code != 200 && code != 206) { conn.disconnect(); throw HttpFailure(code) }
            val append = code == 206 && have > 0
            val start = if (append) have else 0L
            try {
                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(256 * 1024)
                        var got = start
                        var lastReport = 0L
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            got += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 300) {
                                lastReport = now
                                reportDirect(m, name, got)
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            break
        }
        val t = target(m, name)
        t.delete()
        if (!part.renameTo(t)) throw java.io.IOException("Could not save $name")
    }

    private fun reportDirect(m: ModelInfo, current: String, currentBytes: Long) {
        if (!direct.containsKey(m.id)) return
        val finished = m.allFiles.filter { it != current }.sumOf { n -> target(m, n).takeIf { it.exists() }?.length() ?: 0L }
        _downloads.value = _downloads.value + (m.id to DownloadProgress(finished + currentBytes, m.sizeBytes))
    }

    private fun directFailureText(e: Exception): String = when (e) {
        is HttpFailure -> when (e.code) {
            401, 403 -> "Hugging Face refused the download (error ${e.code})."
            404 -> "The file wasn't found on Hugging Face (error 404)."
            else -> "Hugging Face answered with error ${e.code}. Try again."
        }
        is java.net.UnknownHostException -> "No internet connection. Check Wi-Fi or mobile data, then try again."
        is java.net.SocketTimeoutException -> "The connection timed out. Try again; it picks up where it stopped."
        is java.io.IOException ->
            if (freeBytes() < 50_000_000L) "The phone ran out of space."
            else "The download stopped: ${e.message ?: e.javaClass.simpleName}. Try again; it picks up where it stopped."
        else -> "The download failed: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun failureText(reason: Int) = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Not enough free space"
        DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_CANNOT_RESUME -> "The connection dropped. Try again."
        401, 403 -> "Hugging Face refused the download. This model may need you to accept its license on huggingface.co."
        404 -> "The file was not found on Hugging Face"
        else -> "Download failed (code $reason). Try again."
    }

    companion object {
        fun formatBytes(b: Long): String = when {
            b <= 0 -> "size unknown"
            b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
            else -> "%.0f MB".format(b / 1e6)
        }
    }
}
