package com.emilioeh.voicenotes.ai

import java.text.Normalizer

/**
 * BERT's uncased tokenizer (BasicTokenizer + WordPiece), as the search model was trained with.
 * A port of Hugging Face's BertTokenizer with do_lower_case=true. No Android parts, so it runs in
 * plain unit tests.
 */
class WordPiece(private val vocab: Map<String, Int>) {

    private val unk = vocab.getValue("[UNK]")
    val cls = vocab.getValue("[CLS]")
    val sep = vocab.getValue("[SEP]")

    /** Token ids for [text] with [CLS] and [SEP] around them, cut to at most [maxLen] ids in all. */
    fun encode(text: String, maxLen: Int = 512): IntArray {
        val ids = ArrayList<Int>(64)
        ids += cls
        for (word in basic(text)) {
            for (id in pieces(word)) {
                if (ids.size >= maxLen - 1) break
                ids += id
            }
            if (ids.size >= maxLen - 1) break
        }
        ids += sep
        return ids.toIntArray()
    }

    /** The word pieces of [text], as strings (for tests and for counting). */
    fun tokens(text: String): List<String> {
        val byId = vocab.entries.associate { (k, v) -> v to k }
        return basic(text).flatMap { w -> pieces(w).map { byId[it] ?: "[UNK]" } }
    }

    /** Splits on spaces and punctuation, lower-cases and drops accents. */
    internal fun basic(text: String): List<String> {
        val clean = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == 0 || cp == 0xFFFD || isControl(cp)) continue
            if (isCjk(cp)) {
                clean.append(' ').appendCodePoint(cp).append(' ')
            } else if (isWhitespace(cp)) {
                clean.append(' ')
            } else {
                clean.appendCodePoint(cp)
            }
        }
        val out = ArrayList<String>()
        for (raw in clean.split(' ')) {
            if (raw.isEmpty()) continue
            val word = stripAccents(raw.lowercase())
            // Punctuation marks become words of their own.
            val cur = StringBuilder()
            var j = 0
            while (j < word.length) {
                val cp = word.codePointAt(j)
                j += Character.charCount(cp)
                if (isPunctuation(cp)) {
                    if (cur.isNotEmpty()) { out += cur.toString(); cur.setLength(0) }
                    out += String(Character.toChars(cp))
                } else {
                    cur.appendCodePoint(cp)
                }
            }
            if (cur.isNotEmpty()) out += cur.toString()
        }
        return out
    }

    /** Greedy longest-match-first word pieces of one word. */
    internal fun pieces(word: String): List<Int> {
        if (word.codePointCount(0, word.length) > MAX_WORD_CHARS) return listOf(unk)
        val out = ArrayList<Int>(4)
        var start = 0
        while (start < word.length) {
            var end = word.length
            var found = -1
            while (start < end) {
                val sub = (if (start > 0) "##" else "") + word.substring(start, end)
                val id = vocab[sub]
                if (id != null) { found = id; break }
                end = word.offsetByCodePoints(end, -1)
            }
            if (found < 0) return listOf(unk)
            out += found
            start = end
        }
        return out
    }

    companion object {
        private const val MAX_WORD_CHARS = 100

        /** Reads a vocab.txt: one token per line, the line number is its id. */
        fun load(lines: Sequence<String>): WordPiece {
            val map = HashMap<String, Int>(32_000)
            lines.forEachIndexed { i, line -> map[line.trimEnd('\r', '\n')] = i }
            return WordPiece(map)
        }

        private fun stripAccents(s: String): String {
            val d = Normalizer.normalize(s, Normalizer.Form.NFD)
            val sb = StringBuilder(d.length)
            var i = 0
            while (i < d.length) {
                val cp = d.codePointAt(i)
                i += Character.charCount(cp)
                if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) sb.appendCodePoint(cp)
            }
            return sb.toString()
        }

        private fun isWhitespace(cp: Int): Boolean =
            cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code ||
                Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()

        private fun isControl(cp: Int): Boolean {
            if (cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return false
            val t = Character.getType(cp)
            return t == Character.CONTROL.toInt() || t == Character.FORMAT.toInt() ||
                t == Character.PRIVATE_USE.toInt() || t == Character.SURROGATE.toInt() || t == Character.UNASSIGNED.toInt()
        }

        private fun isPunctuation(cp: Int): Boolean {
            if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
            return when (Character.getType(cp)) {
                Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
                Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
                Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
                Character.OTHER_PUNCTUATION.toInt() -> true
                else -> false
            }
        }

        private fun isCjk(cp: Int): Boolean =
            cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2A6DF || cp in 0x2A700..0x2B73F ||
                cp in 0x2B740..0x2B81F || cp in 0x2B820..0x2CEAF || cp in 0xF900..0xFAFF || cp in 0x2F800..0x2FA1F
    }
}
