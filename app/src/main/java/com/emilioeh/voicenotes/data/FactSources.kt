package com.emilioeh.voicenotes.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Looks a claim up online for the fact checker. Only the claim's own words are sent, as a search: never a
 * recording, a transcript, a title or anything about the person. General claims go to Wikipedia, claims about
 * studies to Semantic Scholar (with Wikipedia as a second look).
 */
object FactSources {
    private const val AGENT = "VoxMotif/0.1 (Android app; fact check)"
    private const val TIMEOUT_MS = 12_000

    private val STOP = setOf(
        "a", "an", "the", "and", "or", "but", "of", "in", "on", "at", "to", "for", "from", "by", "with", "as", "is", "are",
        "was", "were", "be", "been", "being", "it", "its", "this", "that", "these", "those", "than", "then", "there", "their",
        "they", "can", "could", "will", "would", "should", "may", "might", "do", "does", "did", "has", "have", "had", "not",
        "no", "so", "very", "about", "into", "over", "after", "before", "more", "most", "less", "some", "any", "all", "each",
        "which", "who", "what", "when", "where", "how", "why", "also", "just", "only", "even", "still", "found", "study",
        "studies", "research", "researchers", "shows", "show", "showed", "says", "said",
    )

    /** The words of a claim worth searching for, at most [most]. */
    fun keywords(claim: String, most: Int = 8): String =
        Links.squash(claim).split(' ').filter { it.length > 1 && it !in STOP }.distinct().take(most).joinToString(" ")

    /** What the sources say about [claim]; empty when nothing was found or the phone is offline. */
    fun lookUp(claim: String, kind: FactCheck.Kind): List<FactCheck.Evidence> {
        val out = ArrayList<FactCheck.Evidence>()
        if (kind == FactCheck.Kind.STUDY) out += runCatching { scholar(claim) }.getOrDefault(emptyList())
        out += runCatching { wikipedia(claim) }.getOrDefault(emptyList())
        return out.take(4)
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        c.setRequestProperty("User-Agent", AGENT)
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun plain(html: String) = html.replace(Regex("<[^>]+>"), "").replace("&quot;", "\"").replace("&amp;", "&")
        .replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace(Regex("\\s+"), " ").trim()

    fun wikipedia(claim: String): List<FactCheck.Evidence> {
        var q = keywords(claim)
        var hits = search(q)
        if (hits.isEmpty()) { q = keywords(claim, 4); hits = search(q) }
        if (hits.isEmpty()) return emptyList()
        val top = hits.take(2)
        val intros = HashMap<String, String>()
        runCatching {
            val o = JSONObject(get("https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&exintro=1&exchars=900&format=json&utf8=1&titles=" +
                enc(top.joinToString("|") { it.first })))
            val pages = o.getJSONObject("query").getJSONObject("pages")
            for (k in pages.keys()) pages.getJSONObject(k).let { p -> intros[p.optString("title")] = p.optString("extract") }
        }
        return top.map { (title, snippet) ->
            val text = (plain(snippet) + " … " + (intros[title] ?: "")).trim()
            FactCheck.Evidence("Wikipedia: $title", "https://en.wikipedia.org/wiki/" + enc(title.replace(' ', '_')).replace("+", "%20"), text)
        }
    }

    private fun search(q: String): List<Pair<String, String>> {
        if (q.isBlank()) return emptyList()
        val o = JSONObject(get("https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=3&srprop=snippet&format=json&utf8=1&srsearch=" + enc(q)))
        val arr = o.getJSONObject("query").getJSONArray("search")
        return (0 until arr.length()).map { i -> arr.getJSONObject(i).let { it.optString("title") to it.optString("snippet") } }
    }

    fun scholar(claim: String): List<FactCheck.Evidence> {
        val o = JSONObject(get("https://api.semanticscholar.org/graph/v1/paper/search?limit=3&fields=title,abstract,year,url&query=" + enc(keywords(claim, 10))))
        val arr = o.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val p = arr.getJSONObject(i)
            val abs = p.optString("abstract").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
            FactCheck.Evidence("Study: " + p.optString("title") + (p.optInt("year").takeIf { it > 0 }?.let { " ($it)" } ?: ""), p.optString("url"), abs)
        }
    }
}
