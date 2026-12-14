package com.emilioeh.voicenotes.ai

import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.Speakers

/**
 * Turns a transcript into a summary, a to-do list, a cleaned-up transcript, or an answer
 * to a question. Long transcripts are split into parts that fit the model's context;
 * each part is processed, then the partial results are combined.
 */
class Summarizer(
    private val engine: LlamaEngine,
    private val temperature: Float,
    private val onPhase: (String, Float?) -> Unit,
    private val onText: (String) -> Unit,
) {
    class Cancelled : Exception("cancelled")

    private val system = "You are a careful assistant that works with transcripts of voice recordings " +
        "such as meetings, calls, interviews, lectures and personal notes. The transcript was made by " +
        "speech recognition, so it may contain misheard words; use context to interpret them. " +
        "Only use information that is in the transcript. Never invent names, numbers or facts. " +
        "When lines start with a speaker's name and a colon, that person said those words; " +
        "say who said or agreed to what when it matters. " +
        "Answer in the same language as the transcript."

    fun run(type: OutputType, segments: List<Segment>, question: String?, names: Map<Int, String> = emptyMap()): String {
        val ctx = engine.contextSize.coerceAtLeast(2048)
        val overhead = 600
        val (partBudget, maxOut) = when (type) {
            // The cleaned transcript is about as long as the input, so parts must leave room for it.
            OutputType.CLEAN -> {
                val part = ((ctx - overhead) / 2.2).toInt().coerceAtMost(3000)
                part to (part * 1.2).toInt()
            }
            else -> {
                val out = 1200
                (ctx - overhead - out).coerceAtMost(12000) to out
            }
        }

        val parts = split(segments, partBudget, names)
        val n = parts.size

        val results = mutableListOf<String>()
        parts.forEachIndexed { i, part ->
            val label = if (n > 1) "Reading part ${i + 1} of $n" else "Reading the transcript"
            val prompt = mapPrompt(type, part, i, n, question)
            if (type == OutputType.CLEAN && i > 0) onText("\n\n")
            val out = generate(prompt, maxOut, label, i.toFloat() / n, 1f / n, stream = type == OutputType.CLEAN || n == 1)
            results += out
        }

        if (type == OutputType.CLEAN) return results.joinToString("\n\n")
        if (n == 1) return results.first()
        return reduce(type, results, partBudget, maxOut, question)
    }

    /**
     * A short title for the recording, made from its summary. Returns null when the model gives
     * nothing usable, so the old name stays.
     */
    fun title(summary: String): String? {
        val body = summary.replace(Regex("^_Made with [^\n]*_\\s*"), "").take(4000)
        if (body.isBlank()) return null
        val prompt = "Write a short title for this recording, based on its summary below. Use 3 to 7 words " +
            "that say what it's about, like a note's title. No quotes, no ending punctuation, no date. " +
            "Reply with the title only.\n\nSummary:\n\"\"\"\n$body\n\"\"\""
        val out = engine.generate(system, prompt, 64, 0.2f, { _, _ -> }, { }) ?: throw Cancelled()
        return tidyTitle(cleanOutput(out))
    }

    private fun reduce(type: OutputType, partials: List<String>, budget: Int, maxOut: Int, question: String?): String {
        var current = partials
        var round = 0
        while (current.size > 1) {
            round++
            // Group partial results so each group fits in one prompt.
            val groups = mutableListOf<MutableList<String>>()
            var tokens = 0
            for (p in current) {
                val t = engine.countTokens(p)
                if (groups.isEmpty() || tokens + t > budget) {
                    groups += mutableListOf<String>()
                    tokens = 0
                }
                groups.last() += p
                tokens += t
            }
            if (groups.size == current.size && groups.size > 1) {
                // Each partial is too large to pair up; merge two at a time anyway.
                groups.clear()
                current.chunked(2).forEach { groups += it.toMutableList() }
            }
            val last = groups.size == 1
            current = groups.mapIndexed { gi, g ->
                val label = if (last) "Putting it all together" else "Combining notes (${gi + 1} of ${groups.size})"
                generate(reducePrompt(type, g, question), maxOut, label, null, null, stream = last)
            }
            if (round > 6) break
        }
        return current.joinToString("\n\n")
    }

    private fun generate(
        prompt: String, maxOut: Int, label: String,
        base: Float?, span: Float?, stream: Boolean,
    ): String {
        onPhase(label, base)
        val out = engine.generate(
            system, prompt, maxOut, temperature,
            promptCb = { done, total ->
                if (base != null && span != null && total > 0) onPhase(label, base + span * 0.8f * done / total)
            },
            textCb = { if (stream) onText(it) },
        ) ?: throw Cancelled()
        return cleanOutput(out)
    }

    /** Splits the transcript at segment boundaries into parts of at most [budget] tokens. */
    private fun split(segments: List<Segment>, budget: Int, names: Map<Int, String>): List<String> {
        // With speaker labels, each turn becomes its own line that starts with the speaker's name.
        if (Speakers.has(segments)) {
            val parts = mutableListOf<String>()
            val sb = StringBuilder()
            var tokens = 0
            for (turn in Speakers.turns(segments)) {
                val who = if (turn.speaker >= 0) Speakers.name(turn.speaker, names) + ": " else ""
                // A very long turn is split into sentences so it can still fit in a part.
                val pieces = if (engine.countTokens(turn.text) > budget / 2)
                    turn.text.split(Regex("(?<=[.!?])\\s+")) else listOf(turn.text)
                pieces.forEachIndexed { pi, piece ->
                    val p = piece.trim()
                    if (p.isEmpty()) return@forEachIndexed
                    val t = engine.countTokens(who + p) + 1
                    if (tokens + t > budget && sb.isNotEmpty()) {
                        parts += sb.toString().trim()
                        sb.clear()
                        tokens = 0
                    }
                    val fresh = sb.isEmpty()
                    if (pi == 0 || fresh) {
                        if (!fresh) sb.append('\n')
                        sb.append(who)
                    } else sb.append(' ')
                    sb.append(p)
                    tokens += t
                }
            }
            if (sb.isNotBlank()) parts += sb.toString().trim()
            return parts.ifEmpty { listOf("") }
        }
        val parts = mutableListOf<String>()
        val sb = StringBuilder()
        var tokens = 0
        for (s in segments) {
            val line = s.text.trim()
            if (line.isEmpty()) continue
            val t = engine.countTokens(line) + 1
            if (tokens + t > budget && sb.isNotEmpty()) {
                parts += sb.toString().trim()
                sb.clear()
                tokens = 0
            }
            sb.append(line).append(' ')
            tokens += t
        }
        if (sb.isNotBlank()) parts += sb.toString().trim()
        return parts.ifEmpty { listOf("") }
    }

    private fun mapPrompt(type: OutputType, text: String, i: Int, n: Int, question: String?): String {
        val partNote = if (n > 1) "This is part ${i + 1} of $n of a longer transcript.\n\n" else ""
        val task = when (type) {
            OutputType.SUMMARY -> if (n > 1)
                "Write concise notes on this part: the main topics, key points, decisions and any numbers, dates or names that matter. Use bullet points."
            else
                "Summarize this transcript. Start with a short overview paragraph, then list the key points as bullet points. " +
                    "End with a 'Decisions' section if any decisions were made. Keep it concise and use Markdown."
            OutputType.TODOS ->
                "List every action item, task, follow-up and commitment mentioned. Write each as one checklist line " +
                    "'- [ ] task (who: Name; by: when)'. Use the speaker's name exactly as written in the transcript for who " +
                    "will do it, and leave out 'who:' or 'by:' when the transcript doesn't say. " +
                    "If there are none, reply exactly: No action items."
            OutputType.AGREEMENTS, OutputType.DECISIONS ->
                "List what people agreed to, promised or decided. Write each as one line '- Name: what they agreed or " +
                    "decided (by: when)'. Use the speaker's name exactly as written in the transcript, or 'Everyone' for a " +
                    "decision made together, and leave out '(by: ...)' when no time was given. Only include clear " +
                    "agreements, promises and decisions, not ideas or questions. If there are none, reply exactly: No agreements."
            OutputType.CLEAN ->
                "Rewrite this transcript as clean, readable text. Fix punctuation and capitalization, remove filler words " +
                    "(um, uh, you know), false starts and stutters, and split it into paragraphs. Keep the speaker's words and " +
                    "meaning; do not summarize, shorten or add anything. Reply with the cleaned text only."
            OutputType.ASK -> if (n > 1)
                "Using only this part of the transcript, write notes that help answer the question below. " +
                    "If this part has nothing relevant, reply exactly: Nothing relevant.\n\nQuestion: ${question.orEmpty()}"
            else
                "Answer the question below using only the transcript. If the transcript doesn't contain the answer, say so.\n\n" +
                    "Question: ${question.orEmpty()}"
        }
        return "$partNote$task\n\nTranscript:\n\"\"\"\n$text\n\"\"\""
    }

    private fun reducePrompt(type: OutputType, partials: List<String>, question: String?): String {
        val joined = partials.mapIndexed { i, p -> "--- Notes ${i + 1} ---\n$p" }.joinToString("\n\n")
        val task = when (type) {
            OutputType.SUMMARY ->
                "Below are notes from consecutive parts of one recording. Combine them into one summary: a short overview " +
                    "paragraph, then the key points as bullet points, then a 'Decisions' section if any decisions were made. " +
                    "Remove repetition. Use Markdown."
            OutputType.TODOS ->
                "Below are action-item lists from consecutive parts of one recording. Merge them into one checklist of " +
                    "'- [ ] task (who: Name; by: when)' lines, removing duplicates and lines that say there are no action items. " +
                    "Keep who and when. If nothing is left, reply exactly: No action items."
            OutputType.AGREEMENTS, OutputType.DECISIONS ->
                "Below are lists of agreements from consecutive parts of one recording. Merge them into one list of " +
                    "'- Name: what they agreed or decided (by: when)' lines, removing duplicates and lines that say there " +
                    "are no agreements. If nothing is left, reply exactly: No agreements."
            OutputType.ASK ->
                "Below are notes from consecutive parts of one recording. Use them to answer the question. Ignore notes that " +
                    "say 'Nothing relevant'. If none of them answer it, say the recording doesn't cover it.\n\n" +
                    "Question: ${question.orEmpty()}"
            OutputType.CLEAN -> "Combine these texts in order."
        }
        return "$task\n\n$joined"
    }

    companion object {
        /** Removes reasoning blocks some models emit, and stray whitespace. */
        /** First line only, without labels, quotes, Markdown or a trailing full stop, at most 60 characters. */
        fun tidyTitle(raw: String): String? {
            var t = raw.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
            t = t.replace(Regex("^(title|titre|título)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
            t = t.replace(Regex("[*_#`]"), "").trim().trim('"', '\'', '“', '”', '‘', '’').trim()
            t = t.trimEnd('.', ' ')
            if (t.length > 60) t = t.take(60).substringBeforeLast(' ').ifBlank { t.take(60) }
            return t.takeIf { it.length >= 2 }
        }

        fun cleanOutput(s: String): String {
            var out = s.replace(Regex("(?s)<think>.*?</think>"), "")
            val open = out.indexOf("<think>")
            if (open >= 0) out = out.substring(0, open)
            return out.trim()
        }
    }
}
