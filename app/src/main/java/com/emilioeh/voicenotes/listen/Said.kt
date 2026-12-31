package com.emilioeh.voicenotes.listen

import android.content.Context
import java.util.Locale

/**
 * How words are said when they aren't said the way they're spelled. The page keeps the book's spelling; only
 * the voice gets "ker-nul" for "colonel". A spelling by sound is always one word, with hyphens if need be, so
 * the words said still line up with the words on the page.
 *
 * What counts, first to last: what the person chose for this one place, what they chose for the whole piece,
 * what was worked out for this place (look-alike words) or this piece (names), and the words the voice is
 * known to get wrong (assets/said.tsv, measured on the voice-bench branch).
 */
object Said {
    /** A word with two sounds: how to spell each so the voice gets it right, and what it means then. */
    class Sense(val sound: String, val meaning: String)

    @Volatile private var known: Map<String, String> = emptyMap()
    @Volatile private var alike: Map<String, List<Sense>> = emptyMap()

    /** Reads the built-in lists, once. */
    fun load(context: Context) {
        if (known.isNotEmpty()) return
        synchronized(this) {
            if (known.isNotEmpty()) return
            fun lines(name: String) = context.assets.open(name).bufferedReader().useLines { all -> all.filter { it.isNotBlank() && it[0] != '#' }.map { it.split('\t') }.toList() }
            alike = lines("alike.tsv").groupBy({ it[0] }, { Sense(it[1], it[2]) })
            known = lines("said.tsv").associate { it[0] to it[1] }
        }
    }

    internal fun set(words: Map<String, String>, senses: Map<String, List<Sense>>) { known = words; alike = senses }

    /** The sounds a look-alike word can have, or null for any other word. */
    fun senses(word: String): List<Sense>? = alike[key(word)]

    /** The voice is known to say [word] wrong, and this is how it's spelled for it. */
    fun known(word: String): String? = known[key(word)]

    fun key(word: String) = word.lowercase(Locale.ENGLISH).replace('’', '\'')

    /** A word on the page: letters, with marks inside ("O'Brien", "Jean-Luc") but not an ending 's. */
    private val word = Regex("""\p{L}+(?:['’\-]\p{L}+)*""")
    private val ending = Regex("""['’]s$""", RegexOption.IGNORE_CASE)

    /** Where in [text] its word is, without quotes, commas or an ending 's; null for a number or a dash. */
    fun span(text: String): IntRange? = word.find(text)?.let { it.range.first until it.range.first + it.value.replace(ending, "").length }

    /** The word at [at], without quotes, commas or an ending 's, or null for a number or a dash. */
    fun bare(text: String): String? = word.find(text)?.value?.replace(ending, "")

    /**
     * [sentence] as the voice should get it. [here] says how the word at a place in the sentence sounds (counting
     * the words as [ListenState.splitWords] does), and [names] how words sound in the whole piece.
     */
    fun say(sentence: String, here: Map<Int, String> = emptyMap(), names: Map<String, String> = emptyMap()): String {
        if (known.isEmpty() && here.isEmpty() && names.isEmpty()) return sentence
        val out = StringBuilder(sentence.length + 16)
        var at = 0
        Regex("\\S+").findAll(sentence).forEachIndexed { i, piece ->
            val w = word.find(piece.value) ?: return@forEachIndexed
            val whole = w.value
            val bare = whole.replace(ending, "")
            val sound = here[i] ?: names[key(bare)] ?: known[key(bare)] ?: run {
                // "half-colonel": each half by itself.
                if ('-' !in bare) return@forEachIndexed
                bare.split('-').joinToString("-") { names[key(it)] ?: known[key(it)] ?: it }.takeIf { it != bare } ?: return@forEachIndexed
            }
            out.append(sentence, at, piece.range.first + w.range.first)
            // As it was tried out: a capital letter can change how the voice says it.
            out.append(sound)
            if (bare.length < whole.length) out.append("'s")
            at = piece.range.first + w.range.last + 1
        }
        if (at == 0) return sentence
        return out.append(sentence, at, sentence.length).toString()
    }

    /** What a person typed as a sound, made into one word the voice can read: "her MY oh nee!" becomes "her-my-oh-nee". */
    fun tidy(typed: String): String = typed.trim().lowercase(Locale.ENGLISH).replace('’', '\'').split(Regex("""[^\p{L}']+""")).filter { it.isNotEmpty() }.joinToString("-").take(60)
}
