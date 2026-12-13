package com.emilioeh.voicenotes.listen

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A page saved for listening. */
data class Read(
    val id: String,
    val url: String,
    val title: String,
    val site: String,
    val createdAt: Long,
    val blocks: List<Block>,
    /** Sentence the listener reached last time. */
    val position: Int = 0,
    /** Sentences in total, once it has been opened for listening. */
    val sentences: Int = 0,
) {
    val words: Int get() = blocks.sumOf { b -> b.text.split(Regex("\\s+")).count { it.isNotBlank() } }
    /** About how long it reads, at a narrator's 150 words a minute. */
    val minutes: Int get() = maxOf(1, (words + 75) / 150)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("url", url).put("title", title).put("site", site).put("createdAt", createdAt)
        .put("position", position).put("sentences", sentences)
        .put("blocks", JSONArray().apply { blocks.forEach { put(JSONObject().put("t", it.text).put("h", it.heading)) } })

    companion object {
        fun fromJson(o: JSONObject): Read {
            val arr = o.getJSONArray("blocks")
            return Read(
                id = o.getString("id"), url = o.optString("url"), title = o.getString("title"),
                site = o.optString("site"), createdAt = o.getLong("createdAt"),
                blocks = (0 until arr.length()).map { arr.getJSONObject(it).let { b -> Block(b.getString("t"), b.optBoolean("h")) } },
                position = o.optInt("position"), sentences = o.optInt("sentences"),
            )
        }
    }
}

/** Pages saved for listening, one JSON file each, kept on the phone. */
class ReadStore(context: Context) {
    private val dir = File(context.filesDir, "reads").apply { mkdirs() }
    private val _reads = MutableStateFlow<List<Read>>(emptyList())
    val reads: StateFlow<List<Read>> = _reads.asStateFlow()

    init { reload() }

    private fun reload() {
        _reads.value = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> runCatching { Read.fromJson(JSONObject(f.readText())) }.getOrNull() }
            .sortedByDescending { it.createdAt }
    }

    fun get(id: String): Read? = _reads.value.firstOrNull { it.id == id }

    @Synchronized
    fun save(r: Read) {
        val tmp = File(dir, "${r.id}.json.tmp")
        tmp.writeText(r.toJson().toString())
        tmp.renameTo(File(dir, "${r.id}.json"))
        _reads.value = (listOf(r) + _reads.value.filter { it.id != r.id }).sortedByDescending { it.createdAt }
    }

    fun setPosition(id: String, sentence: Int, total: Int) {
        val r = get(id) ?: return
        if (r.position == sentence && r.sentences == total) return
        save(r.copy(position = sentence, sentences = total))
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
        _reads.value = _reads.value.filter { it.id != id }
    }

    /**
     * Fetches the page at [url] and saves its cleaned article. [shared] is the text that came with
     * the link (a page title, or the text itself when no link was shared). Returns the saved read.
     */
    suspend fun addFromShare(shared: String, subject: String?): Read = withContext(Dispatchers.IO) {
        val url = Regex("https?://\\S+").find(shared)?.value?.trimEnd(')', ']', '.', ',', '"', '\'')
        val article = if (url != null) {
            val html = fetch(url)
            ArticleText.extract(html.first, html.second)
        } else {
            ArticleText.fromPlainText(shared, subject?.takeIf { it.isNotBlank() })
        }
        if (article.blocks.isEmpty()) throw IllegalStateException("No article text was found on that page.")
        val r = Read(
            id = "r" + System.currentTimeMillis().toString(36),
            url = url ?: "", title = article.title, site = article.site,
            createdAt = System.currentTimeMillis(), blocks = article.blocks,
        )
        save(r)
        r
    }

    /** The page's HTML and its final address after redirects. */
    private fun fetch(start: String): Pair<String, String> {
        var url = URL(start)
        repeat(8) {
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
                setRequestProperty("Accept-Language", "en")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    url = URL(url, c.getHeaderField("Location") ?: throw IllegalStateException("The page moved without saying where."))
                    return@repeat
                }
                if (code != 200) throw IllegalStateException(
                    when (code) {
                        401, 403 -> "That site doesn't let apps read the page (error $code)."
                        404 -> "That page wasn't found (error 404)."
                        else -> "The site answered with error $code."
                    },
                )
                val type = c.contentType.orEmpty()
                if (type.isNotEmpty() && !type.contains("html") && !type.contains("text")) {
                    throw IllegalStateException("That link isn't a web page (it's $type). PDF and EPUB come in the next round.")
                }
                val charset = Regex("charset=([\\w-]+)").find(type)?.groupValues?.get(1) ?: "UTF-8"
                val bytes = c.inputStream.use { it.readBytes() }
                return String(bytes, runCatching { charset(charset) }.getOrDefault(Charsets.UTF_8)) to url.toString()
            } finally {
                c.disconnect()
            }
        }
        throw IllegalStateException("The page redirected too many times.")
    }
}
