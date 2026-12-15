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
                    val words = b.substring(0, i + 1).trim().split(Regex("\\s+")).count { it.isNotBlank() }
                    if (c == '\n' || words >= 4) return j
                }
                i++
            }
            return null
        }

        /** Plain spoken text: no Markdown, list marks or source numbers like [2]. */
        fun tidy(s: String): String = s
            .replace(Regex("\\[\\d+(,\\s*\\d+)*]"), "")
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
    /** "This piece", the folder's name, or "Another folder". */
    val where: String,
    val score: Float = 0f,
    /** The paragraph of the open piece it starts at (to jump there), or -1. */
    val block: Int = -1,
    val recordingId: String? = null,
    val readId: String? = null,
    val startMs: Long = -1,
    val section: String? = null,
) {
    val fromThisPiece: Boolean get() = where == AskPrompt.THIS_PIECE
}

object AskPrompt {
    const val THIS_PIECE = "This piece"
    const val ELSEWHERE = "Another folder"

    val system = "You answer questions out loud for someone who is listening to something on their phone: " +
        "an article, a study, a book or a recording. Answer only from the text you are given. " +
        "Reply in one to three short sentences of plain spoken English, the way a friend would say it, " +
        "with the answer itself first. No lists, no headings, no Markdown, no source numbers. " +
        "If the text doesn't answer the question, say in one short sentence that this doesn't seem to cover it. " +
        "Never make up facts, names or numbers."

    /**
     * The model's prompt. [recent] is what was just heard; [passages] the best matches, best first.
     * Passages are added until [budget] tokens (as [count] measures them) are used.
     */
    fun build(
        question: String,
        title: String,
        recent: String,
        passages: List<AskPassage>,
        count: (String) -> Int,
        budget: Int = 2300,
    ): Pair<String, List<AskPassage>> {
        val sb = StringBuilder()
        var used = 0
        if (recent.isNotBlank()) {
            val r = trimToTokens(recent, count, budget / 3)
            sb.append("What they just heard in \"").append(title).append("\":\n\"\"\"\n").append(r).append("\n\"\"\"\n\n")
            used += count(r)
        }
        val kept = ArrayList<AskPassage>()
        val lines = StringBuilder()
        for (p in passages) {
            val head = if (p.fromThisPiece) "From this piece" else "From \"${p.title}\" (${p.where})"
            val line = "$head:\n${p.text.trim()}\n\n"
            val t = count(line)
            if (used + t > budget) continue
            lines.append(line)
            used += t
            kept += p
        }
        if (lines.isNotEmpty()) sb.append("More passages that may help:\n\n").append(lines)
        sb.append("Question: ").append(question.trim())
        return sb.toString() to kept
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
    fun keywordBlocks(blocks: List<String>, question: String, limit: Int = 4): List<Int> {
        val terms = VectorSearch.terms(question)
        if (terms.isEmpty()) return emptyList()
        val rx = terms.map { Regex("\\b" + Regex.escape(it)) }
        return blocks.indices
            .map { i -> i to rx.count { it.containsMatchIn(blocks[i].lowercase()) } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
    }

    /** What goes to Gemini: the question and the passages, so it can answer with them in hand. */
    fun forGemini(question: String, title: String, recent: String, passages: List<AskPassage>): String = buildString {
        append(question.trim()).append("\n\n")
        append("I'm listening to \"").append(title).append("\" in my notes app. Here's what I just heard")
        if (passages.isNotEmpty()) append(" and the passages that seem related")
        append(". Please answer using these first, then what you know, and say which is which.\n\n")
        if (recent.isNotBlank()) append("Just heard:\n").append(recent.trim()).append("\n\n")
        passages.forEachIndexed { i, p ->
            append("Passage ").append(i + 1).append(" (")
            append(if (p.fromThisPiece) "this piece" else "\"${p.title}\", ${p.where}")
            append("):\n").append(p.text.trim()).append("\n\n")
        }
    }.trim()

    /** A different Kokoro voice for answers, so an answer never sounds like the piece itself. */
    fun answerVoice(reading: String, voices: List<String>): String {
        val prefix = reading.take(3)
        // Known good voices first: the same accent and gender, then the same accent, then any.
        val sameAccent = listOf("af_bella", "af_nicole", "af_sarah", "am_michael", "am_adam", "bf_emma", "bf_isabella", "bm_george", "bm_lewis")
            .filter { it.startsWith(prefix) }
        val any = listOf("af_bella", "af_sarah", "am_michael")
        val accent = reading.take(1)
        val sameCountry = voices.filter { it.startsWith(accent) && it.length > 3 && it[2] == '_' }
        return (sameAccent + sameCountry + any).firstOrNull { it != reading && it in voices } ?: reading
    }
}
