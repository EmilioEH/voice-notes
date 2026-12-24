package com.emilioeh.voicenotes.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Words worth a second look: where the quick live draft and the finished transcript heard
 * different words, so one of them likely misheard. They're underlined in the transcript, and a
 * tap on the line plays that moment.
 */
object LiveWords {
    /** A word of the finished transcript that the live draft heard differently, and when it starts. */
    data class Unsure(val atMs: Long, val word: String)

    private val SMALL = mapOf(
        "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10", "eleven" to "11",
        "twelve" to "12", "fifteen" to "15", "twenty" to "20", "thirty" to "30", "forty" to "40",
        "fifty" to "50", "hundred" to "100", "first" to "1st", "second" to "2nd", "third" to "3rd",
    )

    /** A word as compared: lower case, no punctuation, small numbers as digits. */
    fun norm(w: String): String {
        val s = w.lowercase().replace('’', '\'').filter { it.isLetterOrDigit() || it == '\'' }.trim('\'')
        return SMALL[s] ?: s
    }

    /** Everyday words the two passes often hear a little differently: a slip there changes nothing. */
    private val COMMON = setOf(
        "about", "after", "again", "always", "another", "anyway", "around", "because", "before", "being",
        "could", "doesn't", "don't", "every", "going", "gonna", "gotta", "great", "into", "it's", "just",
        "kinda", "know", "let's", "like", "little", "maybe", "might", "other", "people", "pretty", "really",
        "right", "should", "something", "sort", "still", "that's", "their", "there", "these", "thing",
        "things", "think", "those", "though", "through", "today", "wanna", "where", "which", "while",
        "would", "yeah", "you're", "actually", "basically", "literally", "okay", "alright", "probably",
    )

    /**
     * Words where a mishearing matters: names (a capital letter mid-sentence), numbers, and longer
     * words that aren't everyday filler. Short words like "and" or "while" are never underlined.
     */
    private fun worthFlagging(original: String, n: String, midSentence: Boolean): Boolean = when {
        n.any { it.isDigit() } -> true
        midSentence && original.firstOrNull { it.isLetter() }?.isUpperCase() == true && n != "i" && !n.startsWith("i'") -> true
        else -> n.length >= 5 && n !in COMMON
    }

    /**
     * The finished words ([final], with their start times) that the [draft] doesn't have in the same
     * order. Empty when there's no draft for this stretch (live text was off).
     */
    fun unsure(final: List<Pair<Long, String>>, draft: List<Pair<Long, String>>): List<Unsure> {
        val a = final.map { norm(it.second) }
        val b = draft.map { norm(it.second) }.filter { it.isNotEmpty() }
        if (a.isEmpty() || b.isEmpty()) return emptyList()
        // Longest common run of words, in order.
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            dp[i][j] = if (a[i] == b[j] && a[i].isNotEmpty()) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        val matched = BooleanArray(a.size)
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] && a[i].isNotEmpty() -> { matched[i] = true; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        // When the two hardly agree at all, the draft probably lost track (noise, crosstalk):
        // underlining everything would only be noise too.
        if (a.size >= 6 && matched.count { it } < a.size / 3) return emptyList()
        return a.indices.filter { k ->
            val mid = k > 0 && final[k - 1].second.trimEnd().lastOrNull()?.let { it !in ".?!" } == true
            !matched[k] && worthFlagging(final[k].second, a[k], mid)
        }.map { Unsure(final[it].first, final[it].second) }
    }

    /**
     * Where unsure words sit in a transcript line's text, as character ranges. A word that appears
     * more than once is matched to the copy nearest its time (spread evenly over the line).
     */
    fun ranges(seg: Segment, unsure: List<Unsure>): List<IntRange> {
        val inLine = unsure.filter { it.atMs >= seg.startMs - 300 && it.atMs <= seg.endMs + 300 }
        if (inLine.isEmpty()) return emptyList()
        val words = Regex("\\S+").findAll(seg.text).toList()
        if (words.isEmpty()) return emptyList()
        val span = (seg.endMs - seg.startMs).coerceAtLeast(1)
        val out = LinkedHashSet<IntRange>()
        for (u in inLine) {
            val want = norm(u.word)
            val best = words.withIndex().filter { norm(it.value.value) == want }.minByOrNull { (k, _) ->
                val at = seg.startMs + span * k / words.size
                kotlin.math.abs(at - u.atMs)
            } ?: continue
            val r = best.value.range
            // Leave trailing punctuation out of the underline.
            var end = r.last
            while (end > r.first && !seg.text[end].isLetterOrDigit()) end--
            out += r.first..end
        }
        return out.sortedBy { it.first }
    }

    fun toJson(list: List<Unsure>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("at", it.atMs).put("w", it.word)) }
    }.toString()

    fun fromJson(text: String): List<Unsure> = runCatching {
        val a = JSONArray(text)
        List(a.length()) { a.getJSONObject(it).let { o -> Unsure(o.getLong("at"), o.getString("w")) } }
    }.getOrDefault(emptyList())
}
