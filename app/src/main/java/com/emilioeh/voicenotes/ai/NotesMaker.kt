package com.emilioeh.voicenotes.ai

import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.NotesFormat
import com.emilioeh.voicenotes.data.NotesFormat.Decision
import com.emilioeh.voicenotes.data.NotesFormat.Line
import com.emilioeh.voicenotes.data.NotesFormat.Source
import com.emilioeh.voicenotes.data.NotesFormat.Todo
import com.emilioeh.voicenotes.data.Segment

/**
 * Makes a note's Overview, Key points, Decisions and To-dos from one read of the transcript.
 * The model reads the numbered transcript once; each section is a short question after it, and
 * the model carries on from what it already read instead of reading the transcript again.
 * A transcript too long for the model is read in parts, and the parts' answers are combined.
 */
class NotesMaker(
    private val engine: LlamaEngine,
    private val temperature: Float,
    private val onPhase: (String, Float?) -> Unit,
    private val onText: (String) -> Unit,
) {
    data class Result(
        val overview: String,
        val keyPoints: List<String>,
        val decisions: List<Decision>,
        val todos: List<Pair<Todo, Source?>>,
        /** Prompt tokens the model carried on from instead of reading again, over all questions. */
        val reused: Int,
        val asks: Int,
        /** What the model answered for decisions and to-dos and what the check kept, for the log. */
        val trace: String,
    )

    private val system = "You are a careful assistant that writes notes from transcripts of voice recordings " +
        "such as meetings, calls, appointments and personal notes. The transcript was made by speech recognition, " +
        "so it may contain misheard words; use context to interpret them. Only use what is in the transcript. " +
        "Never invent names, numbers, dates or facts. Lines start with a number in brackets and, when known, " +
        "the name of the person talking. Answer in the same language as the transcript."

    private var reused = 0
    private val trace = StringBuilder()
    private var asks = 0

    fun run(segments: List<Segment>, names: Map<Int, String>): Result {
        val lines = NotesFormat.lines(segments, names)
        if (lines.isEmpty()) throw IllegalStateException("The transcript is empty")
        val ctx = engine.contextSize.coerceAtLeast(2048)
        val sysTokens = engine.countTokens(system)
        // Room left after the instructions for the longest question and its answer (the to-dos ask,
        // about 250 tokens, with up to 600 tokens of answer), plus the chat template. Whatever doesn't
        // fit goes into the next part, so a long recording is read in parts and nothing is cut off.
        val budget = (ctx - sysTokens - 1150).coerceAtLeast(600)
        val parts = NotesFormat.split(lines, budget) { engine.countTokens(it) }
        val n = parts.size

        val overviews = mutableListOf<String>()
        val points = mutableListOf<String>()
        val decisions = mutableListOf<Decision>()
        val todos = mutableListOf<Pair<Todo, Source?>>()

        parts.forEachIndexed { i, part ->
            val base = i.toFloat() / n
            val span = 1f / n
            val where = if (n > 1) " (part ${i + 1} of $n)" else ""
            val prefix = prefix(part, i, n)
            val ask = { step: Int, label: String, question: String, max: Int, temp: Float ->
                generate(prefix, question, max, temp, label + where, base + span * step / 5f, span / 5f)
            }

            val overviewRaw = ask(0, "Reading the transcript", overviewAsk(n), 260, temperature)
            overviews += NotesFormat.overview(overviewRaw)

            val pointsRaw = ask(1, "Writing key points", POINTS, 500, temperature)
            points += NotesFormat.bullets(pointsRaw)

            val structured = temperature.coerceAtMost(0.2f)
            val decisionsRaw = ask(2, "Writing decisions", DECISIONS, 400, structured)
            trace.append("part ${i + 1}: decisions\n").append(decisionsRaw.trim()).append('\n')
            decisions += NotesFormat.decisions(decisionsRaw)

            val todosRaw = ask(3, "Finding to-dos", TODOS, 600, structured)
            val candidates = NotesFormat.todos(todosRaw)
            // The check quotes each to-do's line, so with many to-dos it is asked in batches that fit
            // in the room left after the transcript part.
            val room = ctx - sysTokens - engine.countTokens(prefix) - 120
            val kept = checkBatches(candidates, part, room).flatMap { batch ->
                val verdictRaw = ask(4, "Checking to-dos", checkAsk(batch, part), 30 + batch.size * 8, 0f)
                val verdicts = NotesFormat.verdicts(verdictRaw)
                trace.append("check: ").append(verdictRaw.trim().replace('\n', ' ')).append('\n')
                // If the check gave nothing readable, keep what the model listed rather than lose it.
                if (verdicts.isEmpty()) batch
                else batch.filterIndexed { k, _ -> verdicts[k + 1] != false }
            }
            trace.append("part ${i + 1}: to-do candidates\n").append(todosRaw.trim()).append('\n')
            for (t in kept) {
                val line = NotesFormat.lineFor(t, part)
                // A time counts when it was said in that line, or in a question just before it.
                val nearby = if (line == null) "" else
                    part.filter { it.n == line.n || (it.n == line.n - 1 && it.text.contains('?')) }.joinToString(" ") { it.text }
                val by = NotesFormat.whenSaid(t.by, nearby)
                // Whoever said the line made the promise, unless the model says the whole group did.
                val group = t.who?.lowercase()?.let { it == "everyone" || it == "we" || it.contains("team") || it == "both" } == true
                val who = if (line?.who != null && !group) line.who else t.who ?: line?.who
                todos += t.copy(who = who, by = by, line = line?.n) to line?.let { NotesFormat.source(t, it) }
            }
            trace.append("kept ${kept.size} of ${candidates.size}\n")
        }

        var overview = overviews.first()
        var keyPoints = points.distinctBy { NoteItems.key(it) }
        if (n > 1) {
            onPhase("Putting it all together", 0.97f)
            overview = combine(
                "Below are short overviews of consecutive parts of one recording. Write one overview of the whole " +
                    "recording in 2 or 3 sentences: what it was, who took part, and how it ended. It should make " +
                    "sense on its own to someone who wasn't there. Plain text, no heading, no list.",
                overviews, 300,
            ).let { NotesFormat.overview(it) }.ifBlank { overviews.joinToString(" ") }
            if (keyPoints.size > 8) {
                val merged = NotesFormat.bullets(
                    combine(
                        "Below are key points from consecutive parts of one recording. Combine them into 4 to 10 " +
                            "short bullet lines that start with '- ', keeping important facts, numbers, dates and names " +
                            "and removing repetition. No heading.",
                        listOf(keyPoints.joinToString("\n") { "- $it" }), 700,
                    ),
                )
                if (merged.isNotEmpty()) keyPoints = merged
            }
        }

        return Result(
            overview = overview,
            keyPoints = keyPoints,
            decisions = decisions.distinctBy { NoteItems.key(it.what) },
            todos = todos.distinctBy { NoteItems.key(it.first.what) },
            reused = reused,
            asks = asks,
            trace = trace.toString(),
        )
    }

    /** A short title made from the overview and key points. Null keeps the old name. */
    fun title(overview: String, keyPoints: List<String>): String? {
        val body = (overview + "\n" + keyPoints.take(5).joinToString("\n") { "- $it" }).take(3000)
        val prompt = "Write a short title for this recording, based on its notes below. Use 3 to 7 words " +
            "that say what it's about, like a note's title. No quotes, no ending punctuation, no date. " +
            "Reply with the title only.\n\nNotes:\n\"\"\"\n$body\n\"\"\""
        val out = engine.generate(system, prompt, 64, 0.2f, { _, _ -> }, { }) ?: throw Summarizer.Cancelled()
        return Summarizer.tidyTitle(Summarizer.cleanOutput(out))
    }

    // ------------------------------------------------------------------ prompts

    private fun prefix(part: List<Line>, i: Int, n: Int): String {
        val note = if (n > 1) "This is part ${i + 1} of $n of a longer recording.\n" else ""
        return "Transcript of a recording. ${note}Each line starts with its number in brackets.\n" +
            "\"\"\"\n" + part.joinToString("\n") { it.render() } + "\n\"\"\"\n\n"
    }

    private fun overviewAsk(n: Int) = if (n > 1)
        "Write 2 or 3 sentences on this part of the recording: what it covers and who takes part. Plain text, no heading, no list."
    else
        "Write an overview of this recording in 2 or 3 sentences: what it was, who took part, and how it ended. " +
            "It should make sense on its own to someone who wasn't there. Plain text, no heading, no list."

    private fun checkAsk(candidates: List<Todo>, part: List<Line>): String {
        val list = candidates.mapIndexed { k, t ->
            val line = NotesFormat.lineFor(t, part)
            val said = line?.let { "\n   Line [${it.n}]: ${it.render().substringAfter("] ")}" }.orEmpty()
            "${k + 1}. ${t.who ?: "Someone"} will ${t.what.replaceFirstChar { it.lowercase() }}$said"
        }.joinToString("\n")
        return "Here are possible to-dos found in the transcript above.\n\n$list\n\n" +
            "For each one, read the transcript where it came from. Answer yes only if a speaker, or the group, " +
            "clearly committed to doing it after this conversation: they said they will do it, or agreed when asked. " +
            "Answer no if it is something they usually do or describe doing, a suggestion or idea nobody took on, " +
            "something done right there in the conversation (like answering a question or giving their details), " +
            "or something already done.\n\n" +
            "Reply with one line per item, like:\n1: yes\n2: no"
    }

    /** Splits the to-dos into groups whose check question and answer fit in [room] tokens. */
    private fun checkBatches(candidates: List<Todo>, part: List<Line>, room: Int): List<List<Todo>> {
        val batches = mutableListOf<MutableList<Todo>>()
        for (t in candidates) {
            val last = batches.lastOrNull()
            if (last != null) {
                val tried = last + t
                if (engine.countTokens(checkAsk(tried, part)) + 30 + tried.size * 8 <= room) { last += t; continue }
            }
            batches += mutableListOf(t)
        }
        return batches
    }

    private fun combine(task: String, items: List<String>, max: Int): String {
        val joined = items.mapIndexed { i, p -> "--- ${i + 1} ---\n$p" }.joinToString("\n\n")
        asks++
        val out = engine.generate(system, "$task\n\n$joined", max, temperature, { _, _ -> }, { }) ?: throw Summarizer.Cancelled()
        return Summarizer.cleanOutput(out)
    }

    private fun generate(prefix: String, question: String, max: Int, temp: Float, label: String, base: Float, span: Float): String {
        onPhase(label, base)
        onText("")
        asks++
        val out = engine.generate(
            system, prefix + question, max, temp,
            promptCb = { done, total -> if (total > 0) onPhase(label, base + span * 0.8f * done / total) },
            textCb = { onText(it) },
            shared = prefix,
        ) ?: throw Summarizer.Cancelled()
        reused += engine.lastReused
        return Summarizer.cleanOutput(out)
    }


    companion object {
        const val POINTS = "List the key points of this recording as 3 to 8 short bullet lines that start with '- '. " +
            "Include important facts, numbers, dates and names. No heading, no other text."

        const val DECISIONS = "List the decisions made in this recording: things that were settled or chosen, " +
            "not ideas still being discussed and not things someone will do later. Write one line per decision: " +
            "the name of the person who decided, as written in the transcript, or 'Everyone' when it was decided " +
            "together, then a colon and what was decided. For example:\n" +
            "- Ana: Go with the Austin venue\n- Everyone: Meet again in May\n" +
            "If nothing was decided, reply exactly: None."

        const val TODOS = "List the to-dos from this recording. A to-do is something a speaker, or the group, " +
            "committed to doing after this conversation: they said they will do it, or agreed when asked.\n" +
            "Leave out: things people usually do or describe doing, suggestions or ideas nobody took on, questions " +
            "answered or details given during the conversation (like a date of birth or a phone number), and things " +
            "already done.\n" +
            "Write one line per to-do: '- Who | what they will do | when | line number'.\n" +
            "Who is the name of the person who will do it, as written in the transcript, or 'Everyone'. " +
            "What is a short task that starts with a verb. When is a time only if someone said one, otherwise '-'. " +
            "Line number is the number of the line where they committed. For example:\n" +
            "- Ana | send the budget to the team | Friday | 12\n- Ben | call the landlord | - | 20\n" +
            "Check every line where someone says they will do something, like 'I'll ...' or 'I will ...'.\n" +
            "If there are no to-dos, reply exactly: None."
    }
}
