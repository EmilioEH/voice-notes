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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DownloadProgress(val downloaded: Long, val total: Long, val failed: String? = null) {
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

    val baseDir: File = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }

    private val _models = MutableStateFlow(allModels())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    init {
        refreshInstalled()
        if (activeDownloads().isNotEmpty()) startPolling()
    }

    fun file(m: ModelInfo) = File(File(baseDir, m.kind.folder), m.file)
    private fun partFile(m: ModelInfo) = File(File(baseDir, m.kind.folder), m.file + ".part")

    fun byId(id: String?): ModelInfo? = id?.let { i -> _models.value.firstOrNull { it.id == i } }

    fun installedOf(kind: ModelKind): List<ModelInfo> =
        _models.value.filter { it.kind == kind && it.id in _installed.value }

    /** The selected model of a kind, falling back to the first installed one. */
    fun selected(kind: ModelKind): ModelInfo? {
        val id = if (kind == ModelKind.WHISPER) settings.current.whisperModelId else settings.current.llmModelId
        return byId(id)?.takeIf { it.id in _installed.value } ?: installedOf(kind).firstOrNull()
    }

    fun select(m: ModelInfo) {
        settings.update {
            if (m.kind == ModelKind.WHISPER) copy(whisperModelId = m.id) else copy(llmModelId = m.id)
        }
    }

    private fun refreshInstalled() {
        _installed.value = _models.value.filter { file(it).exists() && it.id !in activeDownloads() }.map { it.id }.toSet()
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
        if (m.id in activeDownloads()) return null
        if (m.sizeBytes > 0 && freeBytes() < m.sizeBytes + 500_000_000L) {
            return "Not enough free space for ${m.name}. It needs ${formatBytes(m.sizeBytes)}."
        }
        val part = partFile(m)
        part.parentFile?.mkdirs()
        part.delete()
        val req = DownloadManager.Request(Uri.parse(m.url))
            .setTitle("Voice Notes: ${m.name}")
            .setDescription(formatBytes(m.sizeBytes))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationUri(Uri.fromFile(part))
        val downloadId = dm.enqueue(req)
        val map = activeDownloads().toMutableMap().apply { put(m.id, downloadId) }
        saveActive(map)
        _downloads.value = _downloads.value + (m.id to DownloadProgress(0, m.sizeBytes))
        startPolling()
        return null
    }

    fun cancelDownload(m: ModelInfo) {
        val map = activeDownloads().toMutableMap()
        map.remove(m.id)?.let { dm.remove(it) }
        saveActive(map)
        partFile(m).delete()
        _downloads.value = _downloads.value - m.id
        refreshInstalled()
    }

    fun clearFailure(m: ModelInfo) {
        _downloads.value = _downloads.value - m.id
    }

    fun delete(m: ModelInfo) {
        cancelDownload(m)
        file(m).delete()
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
        val progress = _downloads.value.toMutableMap()
        for ((modelId, downloadId) in active) {
            val m = byId(modelId)
            val cursor = dm.query(DownloadManager.Query().setFilterById(downloadId))
            if (cursor == null || !cursor.moveToFirst()) {
                cursor?.close()
                remaining.remove(modelId)
                progress[modelId] = DownloadProgress(0, 0, "The download was cancelled")
                continue
            }
            cursor.use { c ->
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        remaining.remove(modelId)
                        progress.remove(modelId)
                        if (m != null) {
                            val target = file(m)
                            target.delete()
                            if (!partFile(m).renameTo(target)) {
                                progress[modelId] = DownloadProgress(0, 0, "Could not save the downloaded file")
                            }
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        remaining.remove(modelId)
                        dm.remove(downloadId)
                        m?.let { partFile(it).delete() }
                        progress[modelId] = DownloadProgress(0, 0, failureText(reason))
                    }
                    else -> progress[modelId] = DownloadProgress(done, if (total > 0) total else (m?.sizeBytes ?: 0))
                }
            }
        }
        saveActive(remaining)
        _downloads.value = progress
        refreshInstalled()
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
