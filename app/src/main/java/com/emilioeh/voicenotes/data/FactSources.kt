package com.emilioeh.voicenotes.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Looks a claim up online for the fact checker. Only the claim's own words are sent, as a search: never a
 * recording, a transcript, a title or anything about the person. General claims go to Wikipedia, claims about
 * studies to Semantic Scholar, or PubMed when Semantic Scholar is busy (with Wikipedia as a second look). From each
 * article only the few sentences that share the most words with the claim are kept.
 */
object FactSources {
    private const val AGENT = "VoxMotif/0.1 (Android app; fact check)"
    private const val TIMEOUT_MS = 8_000

    /** When the current claim's time is up; requests after it are skipped. */
    @Volatile private var deadline = Long.MAX_VALUE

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
    fun lookUp(claim: String, kind: FactCheck.Kind, topic: String = "", until: Long = Long.MAX_VALUE): List<FactCheck.Evidence> {
        deadline = until
        try { return lookUpNow(claim, kind, topic) } finally { deadline = Long.MAX_VALUE }
    }

    private fun lookUpNow(claim: String, kind: FactCheck.Kind, topic: String): List<FactCheck.Evidence> {
        val out = ArrayList<FactCheck.Evidence>()
        if (kind == FactCheck.Kind.STUDY) {
            out += runCatching { scholar(claim) }.getOrDefault(emptyList())
            if (out.isEmpty()) out += runCatching { pubmed(claim) }.getOrDefault(emptyList())
        }
        out += runCatching { wikipedia(claim, topic) }.getOrDefault(emptyList())
        return out.take(4)
    }

    private fun get(url: String): String {
        if (System.currentTimeMillis() >= deadline) error("out of time for this claim")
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

    fun wikipedia(claim: String, topic: String = ""): List<FactCheck.Evidence> {
        // The article the model named first, then a full search and a shorter one, so a claim worded unlike the
        // article still finds it.
        val titles = LinkedHashSet<String>()
        if (topic.isNotBlank()) search(topic).take(1).forEach { titles += it.first }
        search(keywords(claim)).forEach { titles += it.first }
        search(keywords(claim, 3)).forEach { titles += it.first }
        // The claim's first word alone often is the article's name (a drug, a food, a place).
        if (topic.isBlank()) search(keywords(claim, 1)).take(1).forEach { titles += it.first }
        val picked = (titles.take(2) + titles.filter { t -> Links.squash(t) == keywords(claim, 1) }).distinct().take(3)
        return picked.mapNotNull { title ->
            val text = runCatching { article(title) }.getOrNull() ?: return@mapNotNull null
            val best = bestSentences(text, "$claim $topic")
            if (best.isBlank()) null
            else FactCheck.Evidence("Wikipedia: $title", "https://en.wikipedia.org/wiki/" + enc(title.replace(' ', '_')).replace("+", "%20"), best)
        }
    }

    /** An article's plain text (its first part when it's very long). */
    private fun article(title: String): String {
        val o = JSONObject(get("https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&format=json&utf8=1&titles=" + enc(title)))
        val pages = o.getJSONObject("query").getJSONObject("pages")
        val k = pages.keys().asSequence().firstOrNull() ?: return ""
        return pages.getJSONObject(k).optString("extract").take(120_000)
    }

    private fun stem(w: String): String {
        var x = w
        for (suf in listOf("ing", "es", "ed", "s")) if (x.length > suf.length + 3 && x.endsWith(suf)) { x = x.dropLast(suf.length); break }
        return x.take(6)
    }

    /**
     * The article's first sentence, then the [most] sentences of [text] that share the most words with [claim], in
     * their order in the text. A word that's in most sentences (like the article's own subject) tells nothing apart, so
     * it doesn't count.
     */
    fun bestSentences(text: String, claim: String, most: Int = 6): String {
        val words = keywords(claim, 12).split(' ').filter { it.isNotBlank() }.map(::stem).toSet()
        if (words.isEmpty()) return ""
        val sentences = text.replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?])\\s+(?=[A-Z0-9])")).filter { it.length in 20..600 }
        if (sentences.isEmpty()) return ""
        val stems = sentences.map { s -> Links.squash(s).split(' ').map(::stem).toSet() }
        val common = words.filter { w -> stems.count { w in it } > sentences.size * 0.3 }.toSet()
        val useful = (words - common).ifEmpty { words }
        val top = sentences.indices.map { i -> i to useful.count { it in stems[i] } }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(most).map { it.first }.sorted()
        return (listOf(sentences[0].trim()) + top.filter { it != 0 }.map { sentences[it].trim() }).joinToString(" … ")
    }

    private fun search(q: String): List<Pair<String, String>> {
        if (q.isBlank()) return emptyList()
        val o = JSONObject(get("https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=3&srprop=snippet&format=json&utf8=1&srsearch=" + enc(q)))
        val arr = o.getJSONObject("query").getJSONArray("search")
        return (0 until arr.length()).map { i -> arr.getJSONObject(i).let { it.optString("title") to it.optString("snippet") } }
    }

    fun pubmed(claim: String): List<FactCheck.Evidence> {
        val ids = JSONObject(get("https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi?db=pubmed&retmode=json&retmax=3&term=" + enc(keywords(claim, 6))))
            .getJSONObject("esearchresult").getJSONArray("idlist")
        if (ids.length() == 0) return emptyList()
        val idList = (0 until ids.length()).joinToString(",") { ids.getString(it) }
        val xml = get("https://eutils.ncbi.nlm.nih.gov/entrez/eutils/efetch.fcgi?db=pubmed&retmode=xml&id=$idList")
        return Regex("<PubmedArticle>(.*?)</PubmedArticle>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
            val a = m.groupValues[1]
            val title = Regex("<ArticleTitle[^>]*>(.*?)</ArticleTitle>", RegexOption.DOT_MATCHES_ALL).find(a)?.groupValues?.get(1)?.let(::plain) ?: return@mapNotNull null
            val abs = Regex("<AbstractText[^>]*>(.*?)</AbstractText>", RegexOption.DOT_MATCHES_ALL).findAll(a).joinToString(" ") { plain(it.groupValues[1]) }
            val pmid = Regex("<PMID[^>]*>(\\d+)</PMID>").find(a)?.groupValues?.get(1)
            if (abs.isBlank()) null else FactCheck.Evidence("Study: $title", pmid?.let { "https://pubmed.ncbi.nlm.nih.gov/$it/" }.orEmpty(), abs)
        }.toList()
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
