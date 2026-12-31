package com.emilioeh.voicenotes.listen

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.Inflater

/**
 * What words mean, with no internet: the Open English WordNet, packed into assets/words.bin (see
 * tools/dictionary). A word on the page is seldom the word in a dictionary, so "held" leads to "hold" and
 * "ropes" to "rope", and the words before it say which of its uses comes first ("to saw" or "a saw").
 */
class Words(private val open: () -> InputStream) {
    /** One meaning, with an example and words like it when there are any. */
    class Sense(val meaning: String, val example: String?, val like: String?)

    /** The meanings of [word] as one part of speech, [kind]. */
    class Use(val word: String, val kind: String, val senses: List<Sense>)

    private class Block(val first: ByteArray, val at: Int, val size: Int)
    private class Entry(val word: String, val uses: List<Pair<Char, List<Sense>>>)
    private class Found(val forms: List<Pair<String, Char>>, val entries: List<Entry>)

    private val index: Pair<Int, List<Block>> by lazy {
        DataInputStream(open().buffered()).use { d ->
            val n = d.readInt()
            val head = d.readInt()
            8 + head to List(n) { val at = d.readInt(); val size = d.readInt(); Block(ByteArray(d.readUnsignedShort()).also(d::readFully), at, size) }
        }
    }

    private fun entry(key: String): Found? {
        val k = key.toByteArray()
        val (base, blocks) = index
        var lo = 0
        var hi = blocks.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (compare(blocks[mid].first, k) <= 0) lo = mid else hi = mid - 1 }
        val b = blocks[lo]
        val packed = ByteArray(b.size)
        DataInputStream(open()).use { d ->
            var left = (base + b.at).toLong()
            while (left > 0) { val s = d.skip(left); check(s > 0) { "words.bin is cut short" }; left -= s }
            d.readFully(packed)
        }
        val out = ByteArrayOutputStream(b.size * 4)
        val inf = Inflater(true)
        try {
            inf.setInput(packed)
            val buf = ByteArray(16_384)
            while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n) }
        } finally { inf.end() }
        val line = String(out.toByteArray(), Charsets.UTF_8).lineSequence().firstOrNull { it.startsWith(key) && it.getOrNull(key.length) == '\t' } ?: return null
        val parts = line.split('\t')
        return Found(
            parts[1].split(',').filter { it.isNotEmpty() }.map { it.dropLast(2) to it.last() },
            parts.drop(2).map { e ->
                val s = e.split('\u001e')
                val uses = LinkedHashMap<Char, MutableList<Sense>>()
                s.drop(1).forEach { x -> x.split('\u001f').let { (kind, meaning, example, like) -> uses.getOrPut(kind[0]) { mutableListOf() } += Sense(meaning, example.ifEmpty { null }, like.ifEmpty { null }) } }
                Entry(s[0], uses.map { it.key to it.value })
            },
        )
    }

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) ((a[i].toInt() and 255) - (b[i].toInt() and 255)).let { if (it != 0) return it }
        return a.size - b.size
    }

    /**
     * What [word] can mean, the likeliest use first; empty when it isn't in the dictionary. [before] is the word
     * before it in the sentence, or null when it's the first.
     */
    fun uses(word: String, before: String? = null): List<Use> {
        val w = Said.key(word)
        val found = find(w) ?: Normalizer.normalize(w, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").takeIf { it != w }?.let(::find)
        short(w)?.let { return listOf(Use(word, "short form", listOf(Sense("short for “$it”", null, null)))) }
        val clue = before?.let(::after)
        val named = before != null && word.first().isUpperCase() && word.drop(1).any { it.isLowerCase() }

        class Ranked(val use: Use, val score: Int)
        val out = mutableListOf<Ranked>()
        fun add(entry: Entry, kind: Char, senses: List<Sense>, own: Boolean, odd: Boolean) {
            val name = kind == 'e' || entry.word.any { it.isUpperCase() } && kind !in "pict"
            val score = when {
                name -> if (named) 100 else -100
                kind in "pict" -> if (before != null && Said.key(before) in ARTICLES) 15 else 50
                else -> 0
            } + (if (clue != null && kind in clue) 20 else 0) + (if (odd && kind == 'v') 6 else 0) + (if (own) 4 else 0)
            out += Ranked(Use(entry.word, KINDS.getValue(kind), senses), score)
        }
        found?.entries?.forEach { e -> e.uses.forEach { (kind, senses) -> add(e, kind, senses, own = true, odd = false) } }
        val seen = HashSet<Pair<String, Char>>()
        fun from(base: String, kind: Char, odd: Boolean): Boolean {
            if (base == w || !seen.add(base to kind)) return false
            val hit = find(base)?.entries?.filter { e -> e.word.none { it.isUpperCase() } }?.mapNotNull { e -> e.uses.firstOrNull { it.first == kind }?.let { e to it.second } }.orEmpty()
            hit.forEach { (e, senses) -> add(e, kind, senses, own = false, odd = odd) }
            return hit.isNotEmpty()
        }
        // Odd ones first ("went"), as the dictionary lists them; then the regular endings, the first that fits.
        found?.forms?.forEach { (base, kind) -> from(base, kind, odd = true) }
        for (kind in "nvar") if (seen.none { it.second == kind }) bases(w, kind).firstOrNull {
            // "The clock stopped" more often than "a stopped clock".
            from(it, if (kind == 'r') 'a' else kind, odd = kind == 'v' && before != null && w.endsWith("ed"))
        }
        return out.sortedByDescending { it.score }.map { it.use }
    }

    private fun find(w: String): Found? = runCatching { entry(w) }.getOrNull()

    companion object {
        @Volatile private var one: Words? = null
        fun of(context: Context): Words = one ?: Words { context.applicationContext.assets.open("words.bin") }.also { one = it }

        private val KINDS = mapOf('n' to "noun", 'v' to "verb", 'a' to "adjective", 'r' to "adverb", 'e' to "name", 'p' to "pronoun", 'i' to "preposition", 'c' to "conjunction", 't' to "article")
        private val ARTICLES = setOf("the", "a", "an")
        private val THINGS = ARTICLES + "my your his her its our their this that these those some any no every each another whose of in on with for from by".split(' ')
        private val DOING = "to will would can could may might shall should must don't didn't doesn't won't wouldn't can't couldn't not never i you he she it we they who let's".split(' ').toSet()
        private val BEING = "is was are were be been being am isn't wasn't aren't weren't very so too more most quite rather seem seems seemed looked felt became less".split(' ').toSet()

        /** What kind of word comes after [word], most often. */
        private fun after(word: String): String? = when (Said.key(word)) {
            in THINGS -> "na"
            in DOING -> "v"
            in BEING -> "a"
            else -> null
        }

        /** What a regular ending was put on, for a word of [kind], likeliest first. */
        internal fun bases(w: String, kind: Char): List<String> {
            val out = mutableListOf<String>()
            fun cut(end: String, vararg puts: String) { if (w.endsWith(end) && w.length > end.length + 1) puts.forEach { out += w.dropLast(end.length) + it } }
            // "stopped" is from "stop".
            fun twice(end: String) { val s = w.removeSuffix(end); if (s != w && s.length > 3 && s.last() == s[s.length - 2] && s.last() !in "aeiou") out += s.dropLast(1) }
            when (kind) {
                'n' -> { cut("ies", "y"); cut("ves", "f", "fe"); cut("s", ""); cut("es", ""); cut("men", "man") }
                'v' -> { cut("ies", "y"); cut("s", ""); cut("es", ""); cut("ied", "y"); cut("ed", "e"); twice("ed"); cut("ed", ""); cut("ying", "ie"); cut("ing", "e"); twice("ing"); cut("ing", "") }
                'a' -> { cut("ier", "y"); cut("iest", "y"); cut("er", "e"); cut("est", "e"); twice("er"); twice("est"); cut("er", ""); cut("est", "") }
                'r' -> { cut("ily", "y"); cut("ly", "", "le"); cut("ally", "") }
            }
            return out
        }

        /** What "don't" and "they'll" are short for, or null for other words. */
        internal fun short(w: String): String? {
            if ('\'' !in w) return null
            when (w) { "won't" -> return "will not"; "can't" -> return "cannot"; "shan't" -> return "shall not"; "let's" -> return "let us"; "o'clock" -> return "of the clock"; "'tis" -> return "it is"; "ma'am" -> return "madam" }
            val at = w.lastIndexOf('\'')
            val start = w.substring(0, at).let { if (it == "i") "I" else it }
            return when (w.substring(at)) {
                "'t" -> if (start.endsWith("n")) start.dropLast(1) + " not" else null
                "'ll" -> "$start will"
                "'ve" -> "$start have"
                "'re" -> "$start are"
                "'m" -> "$start am"
                "'d" -> "$start had” or “$start would"
                else -> null
            }
        }
    }
}
