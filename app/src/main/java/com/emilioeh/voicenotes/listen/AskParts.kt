package com.emilioeh.voicenotes.listen

import com.emilioeh.voicenotes.data.VectorSearch

/*
 * The parts of Ask that need no Android, so plain unit tests can check them: when a spoken
 * question has ended, how the answer is cut into sentences while the model is still writing,
 * which passages the model reads, and what goes to Gemini.
 */

/**
 * Decides when a spoken question is over, from the mic's loudness in 20 ms frames.
 * It learns the room's noise from the first frames, counts as speech what is clearly louder,
 * and stops after [quietMs] of quiet once there was some speech. With no speech at all it gives
 * up after [waitMs]; it always stops at [maxMs].
 */
class SpeechEnd(
    private val quietMs: Int = 1400,
    private val waitMs: Int = 8000,
    private val maxMs: Int = 30_000,
    private val frameMs: Int = 20,
) {
    enum class Result { GOING, ENDED, NOTHING_HEARD }

    private var frames = 0
    private var floor = 0f
    private var floorFrames = 0
    private var speechFrames = 0
    private var quietFrames = 0

    /** True once there's been enough speech to treat what follows as a question. */
    val heardSpeech: Boolean get() = speechFrames * frameMs >= MIN_SPEECH_MS

    fun feed(level: Float): Result {
        frames++
        // The first 300 ms tell how loud the room is (the user usually starts talking a moment later).
        if (frames * frameMs <= 300) {
            floor = (floor * floorFrames + level) / (floorFrames + 1)
            floorFrames++
            return Result.GOING
        }
        val loud = level > maxOf(floor * 2.5f, MIN_LEVEL)
        if (loud) { speechFrames++; quietFrames = 0 } else quietFrames++
        val ms = frames * frameMs
        return when {
            ms >= maxMs -> if (heardSpeech) Result.ENDED else Result.NOTHING_HEARD
            heardSpeech && quietFrames * frameMs >= quietMs -> Result.ENDED
            !heardSpeech && ms >= waitMs -> Result.NOTHING_HEARD
            else -> Result.GOING
        }
    }

    companion object {
        /** Loudness (RMS of samples from -1 to 1) under which nothing counts as speech. */
        const val MIN_LEVEL = 0.012f
        const val MIN_SPEECH_MS = 300
    }
}

/**
 * Cuts the answer into sentences as the model writes it, so the voice can start on the first
 * sentence while the rest is still being written. Leaves out a model's hidden reasoning
 * (<think>...</think>) and Markdown marks, which mean nothing when spoken.
 */
class SentenceStream {
    private val buf = StringBuilder()
    private var inThink = false
    private val pending = StringBuilder()

    /** Adds newly written text; returns the sentences it completed. */
    fun feed(text: String): List<String> {
        pending.append(text)
        drainThink()
        val out = ArrayList<String>()
        while (true) {
            val end = sentenceEnd(buf) ?: break
            val s = tidy(buf.substring(0, end))
            buf.delete(0, end)
            if (s.isNotEmpty()) out += s
        }
        return out
    }

    /** The rest, once the model is done. */
    fun finish(): List<String> {
        if (!inThink) buf.append(pending)
        pending.clear()
        val s = tidy(buf.toString())
        buf.clear()
        return if (s.isEmpty()) emptyList() else listOf(s)
    }

    /** Moves text from [pending] to [buf], skipping anything between <think> and </think>. */
    private fun drainThink() {
        while (pending.isNotEmpty()) {
            if (inThink) {
                val close = pending.indexOf("</think>")
                if (close < 0) {
                    // Keep a possible start of "</think>" for the next piece.
                    val keep = minOf(pending.length, 7)
                    pending.delete(0, pending.length - keep)
                    return
                }
                pending.delete(0, close + 8)
                inThink = false
            } else {
                val open = pending.indexOf("<think>")
                if (open < 0) {
                    // A "<" near the end may be the start of a tag still on its way.
                    val lt = pending.lastIndexOf("<")
                    if (lt >= 0 && pending.length - lt < 7 && "<think>".startsWith(pending.substring(lt))) {
                        buf.append(pending, 0, lt)
                        pending.delete(0, lt)
                    } else {
                        buf.append(pending)
                        pending.clear()
                    }
                    return
                }
                buf.append(pending, 0, open)
                pending.delete(0, open + 7)
                inThink = true
            }
        }
    }

    companion object {
        /**
         * Where the first sentence in [b] ends: after . ! ? or a line break, once whitespace follows,
         * so "3.5" and "e.g." in the middle of a word don't cut it. Short bits (under 4 words) wait
         * for more, so the voice doesn't say "Yes." on its own with a gap after it.
         */
        fun sentenceEnd(b: CharSequence): Int? {
            var i = 0
            while (i < b.length - 1) {
                val c = b[i]
                val endMark = c == '.' || c == '!' || c == '?' || c == '\n'
                if (endMark && (c == '\n' || b[i + 1].isWhitespace())) {
                    var j = i + 1
                    while (j < b.length && b[j].isWhitespace()) j++
                    if (j >= b.length) return null // wait to see what comes next
                    // "…a giant peach. [2] Next…": the source mark belongs to the sentence before it.
                    if (b[j] == '[') {
                        val close = b.indexOf(']', j)
                        // A mark still being written: wait for it (unless it's long, so not a mark).
                        if (close < 0 && b.length - j <= 24) return null
                        if (close >= 0 && CITE.matches(b.subSequence(j, close + 1))) {
                            j = close + 1
                            while (j < b.length && b[j].isWhitespace()) j++
                            if (j >= b.length) return null
                        }
                    }
                    val words = b.substring(0, i + 1).trim().split(Regex("\\s+")).count { it.isNotBlank() }
                    if (c == '\n' || words >= 4) return j
                }
                i++
            }
            return null
        }

        /** A source mark the model puts after a sentence: [2], [2, 3] or [Passage 2]. */
        internal val CITE = Regex("\\[(?:passage\\s*)?\\d+(?:\\s*,\\s*(?:passage\\s*)?\\d+)*]", RegexOption.IGNORE_CASE)

        /** Plain text: no Markdown or list marks. Source marks stay, written the same way: [2] or [2,3]. */
        fun tidy(s: String): String = s
            .replace(CITE) { m -> "[" + Regex("\\d+").findAll(m.value).joinToString(",") { it.value } + "]" }
            .replace(Regex("[*_#`>]"), "")
            .replace(Regex("^\\s*([-•]|\\d+[.)])\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([,.!?;:])"), "$1")
            .trim()
    }
}

/** A passage the answer may use, with where it's from. */
data class AskPassage(
    val text: String,
    val title: String,
    /** "Just heard", "This piece", the folder's name, or "Another folder". */
    val where: String,
    val score: Float = 0f,
    /** The paragraph of the open piece it starts at (to jump there), or -1. */
    val block: Int = -1,
    val recordingId: String? = null,
    val readId: String? = null,
    val startMs: Long = -1,
    /** The chapter (or other heading) it sits under, for a page or book. */
    val section: String? = null,
    /** The printed page it starts on, where the book or PDF has page numbers; 0 when unknown. */
    val page: Int = 0,
    /** The sentence of the open piece to jump to, or -1. */
    val sentence: Int = -1,
    /** The few words shown for it as a source: the part the answer leaned on. */
    val snippet: String? = null,
) {
    val fromThisPiece: Boolean get() = where == AskPrompt.THIS_PIECE || where == AskPrompt.JUST_HEARD || where == AskPrompt.THE_LINE

    /** Chapter and page, as far as they're known: "Chapter 3 · page 41", or "" when neither is. */
    val place: String get() = listOfNotNull(
        section?.takeIf { it.isNotBlank() }?.let(AskPrompt::chapterName),
        page.takeIf { it > 0 }?.let { "page $it" },
    ).joinToString(" · ")

    /**
     * How it's named in the list of sources. In the piece being asked about it's only the chapter and
     * page (nothing at all when neither is known), since asking inside the piece already says where.
     */
    val label: String get() = when (where) {
        AskPrompt.JUST_HEARD -> "What you just heard"
        AskPrompt.THE_LINE -> "Around your line"
        AskPrompt.THIS_PIECE -> place
        else -> "$title · ${place.ifEmpty { where }}"
    }
}

/** The questions offered for a line picked in the text, each with what the model is asked. */
enum class LineAsk(val label: String, val toModel: String) {
    EXPLAIN("Explain it simply", "Explain in simple, everyday words what the line they picked means."),
    AGAIN("Where does this come up again?", "Where else in this piece does the idea in the line they picked come up, and what is said about it there?"),
    SAID("Have I said something like this?", "What did they say in their own recordings that is like the line they picked? Talk to them: start with \"You said\", then how it's alike."),
}

/** One sentence of an answer, with the sources it came from (numbered from 1, as shown). */
data class AnswerLine(val text: String, val sources: List<Int> = emptyList())

object AskPrompt {
    const val THIS_PIECE = "This piece"
    const val JUST_HEARD = "Just heard"
    /** The words around a line picked in the text. */
    const val THE_LINE = "The line"
    const val ELSEWHERE = "Another folder"

    /** What the model is told. A spoken answer is short; a written one can be a little longer. */
    fun system(spoken: Boolean, reading: Boolean = false): String =
        "You answer questions for someone who is ${if (reading) "reading" else "listening to"} something on their phone: " +
            "an article, a study, a book or a recording. Answer only from the numbered passages you are given. " +
            (if (spoken) "Your answer is read out loud, so reply in one to three short sentences of plain spoken English, the way a friend would say it, "
            else "Reply in two to four short sentences of plain English, ") +
            "with the answer itself first. No lists, no headings, no Markdown. " +
            "End every sentence with the number of the passage it came from in square brackets, like [2]. " +
            "If the passages don't answer the question, say in one short sentence that this doesn't seem to cover it. " +
            "Never make up facts, names or numbers."

    /** True for the model's "this doesn't seem to cover it" sentence (in its usual wordings). */
    fun saysNotCovered(sentence: String): Boolean =
        Regex("\\b(this|that|it|they|the passages?)\\s+(doesn't|does not|don't|do not)\\s+(seem to\\s+)?(cover|answer)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(sentence) && sentence.length < 140

    /**
     * The model's prompt, and the passages in it, numbered from 1 in that order. [recent] is what was
     * just heard (sentence by sentence, the first being sentence [recentAt] of the piece); it's passage 1,
     * taking up to a [recentShare]th of the [budget] (its last sentences, when it's longer). Then
     * [passages], best first, while they fit in [budget] tokens (as [count] measures them).
     */
    fun build(
        question: String,
        title: String,
        recent: List<String>,
        passages: List<AskPassage>,
        count: (String) -> Int,
        budget: Int = 1500,
        recentAt: Int = -1,
        recentShare: Int = 3,
        /** The line picked in the text that the question is about. [recent] is then what's written around it. */
        line: String? = null,
    ): Pair<String, List<AskPassage>> {
        val sb = StringBuilder()
        val kept = ArrayList<AskPassage>()
        var used = 0
        if (recent.isNotEmpty()) {
            var r = recent
            val most = budget / recentShare.coerceAtLeast(1)
            while (r.size > 1 && count(r.joinToString(" ")) > most) r = r.drop(1)
            val text = trimToTokens(r.joinToString(" "), count, most)
            sb.append(if (line != null) "[1] From \"" else "[1] What they just heard in \"").append(title)
                .append(if (line != null) "\", around the line they picked:\n" else "\":\n").append(text).append("\n\n")
            used += count(text)
            kept += AskPassage(
                text, title, if (line != null) THE_LINE else JUST_HEARD,
                sentence = if (recentAt >= 0) recentAt + (recent.size - r.size) else -1,
            )
        }
        for (p in passages) {
            val n = kept.size + 1
            val head = if (p.fromThisPiece) "[$n] From this piece" else "[$n] From \"${p.title}\" (${p.where})"
            val line = "$head:\n${p.text.trim()}\n\n"
            val t = count(line)
            if (used + t > budget) continue
            sb.append(line)
            used += t
            kept += p
        }
        if (line != null) sb.append("The line they picked: \"").append(line.trim().take(LINE_CHARS)).append("\"\n")
        sb.append("Question: ").append(question.trim())
        return sb.toString() to kept
    }

    private const val LINE_CHARS = 1_000

    /**
     * Whether the question is about what was just heard rather than the piece as a whole: it says so
     * ("what does that mean?", "who is he?") or has too few words of its own to search with.
     */
    fun aboutWhatWasHeard(question: String): Boolean {
        val q = question.lowercase()
        if (Regex("\\b(just|that|this|these|those|he|she|they|it|him|her|them)\\b").containsMatchIn(q) && VectorSearch.terms(q).size <= 2) return true
        return VectorSearch.terms(q).size <= 1
    }

    /** [line] without its source marks, and the numbers in them. */
    fun parse(line: String): AnswerLine {
        val nums = SentenceStream.CITE.findAll(line).flatMap { m -> Regex("\\d+").findAll(m.value).map { it.value.toInt() } }.distinct().toList()
        val text = line.replace(SentenceStream.CITE, "").replace(Regex("\\s+([,.!?;:])"), "$1").replace(Regex("\\s+"), " ").trim()
        return AnswerLine(text, nums)
    }

    /**
     * Which passage (numbered from 1) a sentence of the answer most likely came from, by the words
     * they share, for when the model didn't say. Null when none shares at least two words.
     */
    fun guessSource(sentence: String, passages: List<AskPassage>): Int? {
        val terms = VectorSearch.terms(sentence).toSet()
        if (terms.isEmpty()) return null
        return passages.indices
            .map { i -> i to shared(terms, passages[i].text) }
            .filter { it.second >= 2 }
            .maxByOrNull { it.second }
            ?.first?.plus(1)
    }

    /** The sentence in [sentences] that shares the most words with [about] (0 if none does). */
    fun bestSentence(sentences: List<String>, about: String): Int {
        val terms = VectorSearch.terms(about).toSet()
        if (sentences.isEmpty() || terms.isEmpty()) return 0
        var best = 0
        var most = 0
        sentences.forEachIndexed { i, s -> val n = shared(terms, s); if (n > most) { most = n; best = i } }
        return best
    }

    /** A passage cut into sentences. */
    fun sentencesOf(text: String): List<String> =
        text.trim().split(Regex("(?<=[.!?…])[\"”’)]?\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun shared(terms: Set<String>, text: String): Int {
        val words = VectorSearch.terms(text).toSet()
        return terms.count { t -> t in words || words.any { w -> w.length >= 5 && t.length >= 5 && w.take(5) == t.take(5) } }
    }

    /** The end of [text] that fits in [max] tokens, cut at a word. */
    fun trimToTokens(text: String, count: (String) -> Int, max: Int): String {
        if (count(text) <= max) return text
        val words = text.split(Regex("\\s+"))
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (count(words.subList(mid, words.size).joinToString(" ")) <= max) hi = mid else lo = mid + 1
        }
        return words.subList(lo, words.size).joinToString(" ")
    }

    /**
     * Paragraphs of the open piece that share the question's rarer words, best first. Used when the
     * piece isn't in the search index yet.
     */
    fun keywordBlocks(blocks: List<String>, question: String, limit: Int = 6): List<Int> {
        val terms = VectorSearch.terms(question)
        if (terms.isEmpty()) return emptyList()
        val rx = terms.map { Regex("\\b" + Regex.escape(it)) }
        val lower = blocks.map { it.lowercase() }
        val has = rx.map { r -> lower.map { r.containsMatchIn(it) } }
        // A word on nearly every page (a book's own subject, like "peach") says little about where the
        // answer is; a rare one ("magic") says a lot. So each word counts by how rare it is.
        val weight = has.map { col -> val n = col.count { it }; if (n == 0) 0.0 else Math.log(1.0 + blocks.size.toDouble() / n) }
        return blocks.indices
            .map { i -> i to rx.indices.sumOf { t -> if (has[t][i]) weight[t] else 0.0 } }
            .filter { it.second > 0.0 }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
    }

    /** A heading as a chapter's name: a bare number or roman numeral becomes "Chapter 3". */
    fun chapterName(heading: String): String {
        val h = heading.trim().trimEnd('.', ':')
        return if (Regex("^(\\d{1,3}|[ivxlcdm]{1,7})$", RegexOption.IGNORE_CASE).matches(h)) "Chapter ${h.uppercase()}" else h.take(48)
    }

    /** The heading paragraph [block] sits under, and the printed page it starts on (0 when unknown). */
    fun placeOf(blocks: List<Block>, block: Int): Pair<String?, Int> {
        if (block !in blocks.indices) return null to 0
        val heading = (block downTo 0).firstOrNull { blocks[it].heading }?.let { blocks[it].text }
        val page = (block downTo maxOf(0, block - 3)).map { blocks[it].page }.firstOrNull { it > 0 } ?: 0
        return heading to page
    }

    /** What goes to Gemini: the question and the passages, so it can answer with them in hand. */
    fun forGemini(question: String, title: String, recent: String, passages: List<AskPassage>, line: String? = null): String = buildString {
        append(question.trim()).append("\n\n")
        if (line != null) append("It's about this line:\n").append(line.trim()).append("\n\n")
        if (line != null) append("I'm reading \"").append(title).append("\" in my notes app. Here's what's around it")
        else append("I'm listening to \"").append(title).append("\" in my notes app. Here's what I just heard")
        val more = passages.filter { it.where != JUST_HEARD && it.where != THE_LINE }
        if (more.isNotEmpty()) append(" and the passages that seem related")
        append(". Please answer using these first, then what you know, and say which is which.\n\n")
        if (recent.isNotBlank()) append(if (line != null) "Around the line:\n" else "Just heard:\n").append(recent.trim()).append("\n\n")
        more.forEachIndexed { i, p ->
            append("Passage ").append(i + 1).append(" (")
            append(if (p.fromThisPiece) "this piece" else "\"${p.title}\", ${p.where}")
            append("):\n").append(p.text.trim()).append("\n\n")
        }
    }.trim()
}
