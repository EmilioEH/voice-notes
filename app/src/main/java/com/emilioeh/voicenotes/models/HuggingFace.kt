package com.emilioeh.voicenotes.models

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Minimal client for the public Hugging Face Hub API (no account needed). */
object HuggingFace {

    data class Repo(val id: String, val downloads: Long, val likes: Long)
    data class RepoFile(val path: String, val size: Long)

    fun search(query: String, kind: ModelKind): List<Repo> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val filter = if (kind == ModelKind.LLM) "&filter=gguf" else ""
        val json = get("https://huggingface.co/api/models?search=$q$filter&sort=downloads&direction=-1&limit=40")
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Repo(o.optString("id", o.optString("modelId")), o.optLong("downloads"), o.optLong("likes"))
        }
    }

    /** Model files in a repo that this app can use. */
    fun files(repo: String, kind: ModelKind): List<RepoFile> {
        val json = get("https://huggingface.co/api/models/$repo/tree/main?recursive=true")
        val arr = JSONArray(json)
        return (0 until arr.length()).mapNotNull {
            val o = arr.getJSONObject(it)
            if (o.optString("type") != "file") return@mapNotNull null
            val path = o.getString("path")
            val name = path.substringAfterLast('/').lowercase()
            val usable = when (kind) {
                ModelKind.LLM -> name.endsWith(".gguf") && !name.startsWith("mmproj") &&
                    !name.startsWith("mtp-") && !Regex("-\\d{5}-of-\\d{5}").containsMatchIn(name)
                ModelKind.WHISPER -> name.endsWith(".bin") && name.startsWith("ggml")
                ModelKind.SPEAKER, ModelKind.VOICE, ModelKind.SEARCH, ModelKind.LIVE -> false
            }
            if (!usable) return@mapNotNull null
            val size = o.optJSONObject("lfs")?.optLong("size") ?: o.optLong("size")
            RepoFile(path, size)
        }.sortedBy { it.size }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept", "application/json")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Hugging Face answered with error $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
