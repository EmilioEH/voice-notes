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
        /** Each key point (a theme) with the moments behind it. */
        val keyPoints: List<Pair<String, List<Source>>>,
        /** What the person recording said to themselves in between, in a casual recording. */
        val asides: List<Pair<String, List<Source>>>,
        /** "work", "errand", "memo" or "casual". */
        val kind: String,
        /** Each decision with the moment it was made, when found. */
        val decisions: List<Pair<Decision, Source?>>,
        val todos: List<Pair<Todo, Source?>>,
        /** Prompt tokens the model carried on from instead of reading again, over all questions. */
        val reused: Int,
        val asks: Int,
        /** What the model answered for decisions and to-dos and what the check kept, for the log. */
        val trace: String,
    )

    private val system = "You are a careful assistant that writes notes from transcripts of voice recordings " +
        "such as meetings, calls, appointments and personal notes. The transcript was made by speech recognition, " +
        "so it may contain misheard words; use context to interpret them, and leave out what still doesn't make " +
        "sense rather than guessing. It may also catch background voices and announcements, which are not part " +
        "of the conversation. Only use what is in the transcript. " +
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
        val points = mutableListOf<Pair<String, List<Source>>>()
        val asides = mutableListOf<Pair<String, List<Source>>>()
        // Who's talking, so a point doesn't count as backed up just because a line has a name in it.
        val speakers = (names.values + lines.mapNotNull { it.who }).toSet()
        var kind = WORK
        val decisions = mutableListOf<Pair<Decision, Source?>>()
        val todos = mutableListOf<Pair<Todo, Source?>>()

        parts.forEachIndexed { i, part ->
            val base = i.toFloat() / n
            val span = 1f / n
            val where = if (n > 1) " (part ${i + 1} of $n)" else ""
            val prefix = prefix(part, i, n)
            val ask = { step: Int, label: String, question: String, max: Int, temp: Float ->
                generate(prefix, question, max, temp, label + where, base + span * step / 6f, span / 6f)
            }
            // A check quotes each item's line, so with many items it is asked in batches that fit
            // in the room left after the transcript part.
            val room = ctx - sysTokens - engine.countTokens(prefix) - 120

            // What kind of recording it is, from the first part: a walk or play with a child is not a
            // meeting, and treating it like one turns "I'll grab the leaves for you" into a to-do.
            if (i == 0) {
                val kindRaw = ask(0, "Reading the transcript", KIND_ASK, 8, 0f)
                kind = kindOf(kindRaw)
                trace.append("kind: ").append(kindRaw.trim()).append(" -> ").append(kind).append('\n')
            }
            val casual = kind == NotesFormat.CASUAL

            val overviewRaw = ask(0, "Reading the transcript", if (casual) CASUAL_OVERVIEW else overviewAsk(n), 260, temperature)
            overviews += NotesFormat.overview(overviewRaw)

            // In a casual recording, what the person recording says to the recorder itself is often the
            // part worth keeping. It gets its own short list.
            if (casual) {
                val asidesRaw = ask(1, "Finding what you said to yourself", ASIDES_ASK, 300, temperature.coerceAtMost(0.3f))
                trace.append("part ${i + 1}: asides\n").append(asidesRaw.trim()).append('\n')
                for (t in NotesFormat.themes(asidesRaw)) {
                    val backed = backed(t, part, speakers)
                    if (backed.isNotEmpty()) asides += t.text to backed.map { NotesFormat.source(t.text, it) }
                }
            }

            // Key points are themes, each with the lines behind it, so the note can play those moments.
            // A point is kept only when a line it points at (or the best match) shares its words.
            val pointsRaw = ask(1, "Writing key points", if (casual) CASUAL_POINTS else POINTS, 600, temperature)
            for (t in NotesFormat.themes(pointsRaw)) {
                val backed = backed(t, part, speakers)
                if (backed.isEmpty()) trace.append("dropped point with nothing behind it: ").append(t.text).append('\n')
                else points += t.text to backed.map { NotesFormat.source(t.text, it) }
            }

            val structured = temperature.coerceAtMost(0.2f)
            // Nothing gets decided on a walk with a child; asking only invites made-up ones.
            val decisionsRaw = if (casual) "None" else ask(2, "Writing decisions", DECISIONS, 400, structured)
            trace.append("part ${i + 1}: decisions\n").append(decisionsRaw.trim()).append('\n')
            var found = NotesFormat.decisions(decisionsRaw).map { it to NotesFormat.lineFor(it, part) }
            // Lines that sound like a decision ("we decided", "let's go with") that none of the
            // decisions points at get one more look; whatever comes back still goes through the check.
            if (!casual) {
                val cited = found.mapNotNull { it.second?.n }.toSet()
                val maybe = part.filter { it.n !in cited && com.emilioeh.voicenotes.data.LiveTags.soundsLikeDecision(it.text) }.take(3)
                if (maybe.isNotEmpty()) {
                    val moreRaw = ask(2, "Writing decisions", missedDecisionAsk(maybe), 60 + maybe.size * 40, structured)
                    trace.append("part ${i + 1}: second look at decision lines ${maybe.joinToString { it.n.toString() }}\n").append(moreRaw.trim()).append('\n')
                    val known = found.map { NoteItems.key(it.first.what) }.toSet()
                    found = found + NotesFormat.decisions(moreRaw).filter { NoteItems.key(it.what) !in known }.map { it to NotesFormat.lineFor(it, part) }
                }
            }
            val decided = confirm("decisions", found.map { (d, line) -> "${d.who ?: "Someone"}: ${d.what}" to line }, DECISION_RULE, room) { q, max ->
                ask(3, "Checking decisions", q, max, 0f)
            }
            found.forEachIndexed { k, (d, line) ->
                if (decided[k]) decisions += d.copy(line = line?.n) to line?.let { NotesFormat.source(d.what, it) }
            }
            trace.append("kept ${decided.count { it }} of ${found.size} decisions\n")

            val todosRaw = ask(4, "Finding to-dos", if (casual) CASUAL_TODOS else TODOS, 600, structured)
            var candidates = NotesFormat.withoutRepeats(NotesFormat.todos(todosRaw), { it.what }, { it.line })
            // A small model sometimes skips a plain "I'll ..." line. Ask once more about those lines only;
            // whatever comes back still goes through the check below. Not in casual talk, where
            // "I'll get it for you" is about right now.
            val unclaimed = if (casual) emptyList() else NotesFormat.unclaimedPromises(part, candidates)
            if (unclaimed.isNotEmpty()) {
                val moreRaw = ask(4, "Finding to-dos", missedAsk(unclaimed), 80 + unclaimed.size * 40, structured)
                trace.append("part ${i + 1}: second look at lines ${unclaimed.joinToString { it.n.toString() }}\n").append(moreRaw.trim()).append('\n')
                val known = candidates.map { NoteItems.key(it.what) }.toSet()
                candidates = candidates + NotesFormat.todos(moreRaw).filter { NoteItems.key(it.what) !in known }
            }
            val items = candidates.map { t ->
                "${t.who ?: "Someone"} will ${t.what.replaceFirstChar { it.lowercase() }}" to NotesFormat.lineFor(t, part)
            }
            val promised = confirm("to-dos", items, if (casual) CASUAL_TODO_RULE else TODO_RULE, room) { q, max -> ask(5, "Checking to-dos", q, max, 0f) }
            val kept = candidates.filterIndexed { k, _ -> promised[k] }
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
        // A story told to the recorder belongs under "Said to yourself", so a key point that repeats one
        // (same moment, same words) is left out there.
        // Two items repeat each other when they come from the same moment and share words.
        fun repeats(a: Pair<String, List<NotesFormat.Source>>, b: Pair<String, List<NotesFormat.Source>>) =
            a.second.any { s -> b.second.any { it.atMs == s.atMs } } && NotesFormat.sameItem(a.first, b.first, 1, 1)
        val saidToSelf = NotesFormat.withoutRepeats(asides, { it.first })
            .fold(mutableListOf<Pair<String, List<NotesFormat.Source>>>()) { kept, a -> kept.apply { if (none { repeats(it, a) }) add(a) } }
            .take(3)
        val pointsLeft = points.filterNot { p -> saidToSelf.any { repeats(p, it) } }
        var keyPoints = NotesFormat.withoutRepeats(pointsLeft, { it.first })
        if (n > 1) {
            onPhase("Putting it all together", 0.97f)
            overview = combine(
                "Below are short overviews of consecutive parts of one recording. Write one overview of the whole " +
                    "recording in 2 or 3 sentences: what it was, who took part, and how it ended. It should make " +
                    "sense on its own to someone who wasn't there. Plain text, no heading, no list.",
                overviews, 300,
            ).let { NotesFormat.overview(it) }.ifBlank { overviews.joinToString(" ") }
            if (keyPoints.size > 8) keyPoints = mergeThemes(keyPoints)
        }

        return Result(
            overview = overview,
            keyPoints = keyPoints,
            asides = saidToSelf,
            kind = kind,
            decisions = NotesFormat.withoutRepeats(decisions, { it.first.what }, { it.first.line }),
            todos = NotesFormat.withoutRepeats(todos, { it.first.what }, { it.first.line }),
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

    /** The lines that back up a theme, checked against their words (see [NotesFormat.backing]). */
    private fun backed(t: NotesFormat.Theme, part: List<Line>, speakers: Collection<String>): List<Line> {
        val byN = part.associateBy { it.n }
        return NotesFormat.backing(t.text, t.lines.mapNotNull { byN[it] }.distinct(), part, speakers)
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

    private fun missedAsk(lines: List<Line>): String =
        "These lines may contain a promise to do something after this conversation:\n" +
            lines.joinToString("\n") { it.render() } + "\n\n" +
            "For each line where someone commits to doing something later, write a to-do as before: " +
            "'- Who | what they will do | when | line number'. When is a time only if someone said one, otherwise '-'. " +
            "Leave out lines that are only ideas, habits or things done right now. If there are none, reply exactly: None."

    private fun missedDecisionAsk(lines: List<Line>): String =
        "These lines may record a decision:\n" +
            lines.joinToString("\n") { it.render() } + "\n\n" +
            "For each line where something was settled or chosen that still holds after this conversation, write a decision as before: " +
            "'- Who: what was decided | line number'. Leave out ideas, questions and things someone will do later. " +
            "If there are none, reply exactly: None."

    private fun checkAsk(kind: String, items: List<Pair<String, Line?>>, rule: String): String {
        val list = items.mapIndexed { k, (text, line) ->
            val said = line?.let { "\n   Line [${it.n}]: ${it.render().substringAfter("] ")}" }.orEmpty()
            "${k + 1}. $text$said"
        }.joinToString("\n")
        return "Here are possible $kind found in the transcript above.\n\n$list\n\n" +
            "For each one, read the transcript where it came from. $rule\n\n" +
            "Reply with one line per item, like:\n1: yes\n2: no"
    }

    /**
     * Asks the model whether each item really belongs, quoting the line it came from, in batches whose
     * question and answer fit in [room] tokens. Returns one yes or no per item. When a batch's answer
     * can't be read, its items are kept rather than lost.
     */
    private fun confirm(
        kind: String, items: List<Pair<String, Line?>>, rule: String, room: Int,
        ask: (String, Int) -> String,
    ): List<Boolean> {
        if (items.isEmpty()) return emptyList()
        val batches = mutableListOf<MutableList<Pair<String, Line?>>>()
        for (item in items) {
            val last = batches.lastOrNull()
            if (last != null) {
                val tried = last + item
                if (engine.countTokens(checkAsk(kind, tried, rule)) + 30 + tried.size * 8 <= room) { last += item; continue }
            }
            batches += mutableListOf(item)
        }
        val out = mutableListOf<Boolean>()
        for (batch in batches) {
            val raw = ask(checkAsk(kind, batch, rule), 30 + batch.size * 8)
            val verdicts = NotesFormat.verdicts(raw)
            trace.append("check $kind: ").append(raw.trim().replace('\n', ' ')).append('\n')
            batch.indices.forEach { k -> out += verdicts.isEmpty() || verdicts[k + 1] != false }
        }
        return out
    }

    /**
     * Combines many themes from a long recording's parts into fewer. The model lists which of the
     * numbered themes each new one covers, so the new theme keeps their moments.
     */
    private fun mergeThemes(themes: List<Pair<String, List<Source>>>): List<Pair<String, List<Source>>> {
        val raw = combine(
            "Below are numbered key points from consecutive parts of one recording. Combine them into 4 to 10 " +
                "themes, keeping important facts, numbers, dates and names and removing repetition. Write one line " +
                "per theme: '- theme | numbers of the key points it covers'. For example:\n" +
                "- The launch moves to May | 1, 4\nNo heading, no other text.",
            listOf(themes.mapIndexed { k, (t, _) -> "${k + 1}. $t" }.joinToString("\n")), 800,
        )
        val merged = NotesFormat.themes(raw).map { t ->
            val from = t.lines.mapNotNull { themes.getOrNull(it - 1) }
            // Take moments from each combined key point in turn, so a theme from both parts keeps both.
            val spread = (0 until (from.maxOfOrNull { it.second.size } ?: 0)).flatMap { k -> from.mapNotNull { it.second.getOrNull(k) } }
            t.text to spread.distinctBy { it.atMs }.take(8).sortedBy { it.atMs }
        }
        return merged.ifEmpty { themes }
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
        const val WORK = "work"

        /** Reads the one-word answer to [KIND_ASK]; anything unclear counts as work, the careful default. */
        fun kindOf(raw: String): String {
            val t = raw.lowercase()
            return listOf(NotesFormat.CASUAL, "memo", "errand", WORK).firstOrNull { Regex("\\b$it\\b").containsMatchIn(t) } ?: WORK
        }

        const val KIND_ASK = "What kind of recording is this? Reply with one word:\n" +
            "work - a meeting, a work call, an interview or planning something\n" +
            "errand - a call or visit with a business, a doctor or a service\n" +
            "memo - someone talking to themselves to note ideas, plans or thoughts\n" +
            "casual - everyday time with family or friends, like a walk, a meal, a game or playing with a child\n" +
            "Answer with the one word only."

        const val ASIDES_ASK = "Did the person recording stop talking with the others and speak to the recorder " +
            "itself, like a voice memo? For example a thought about their work or their day, or a story told to " +
            "no one there. List only that, as 1 to 3 short points in plain words, each one about one thing, with a " +
            "bar and the numbers of the lines. For example:\n" +
            "- Annoyed that the car's warning light came back on | 12, 13\n" +
            "Leave out everything said to the others there: explaining something to a child, jokes, games, " +
            "pretend play and answers to their questions. Don't mix two stories into one point. " +
            "If there's nothing like that, reply exactly: None."

        const val CASUAL_OVERVIEW = "This is everyday time together, not a meeting. In one or two short sentences, " +
            "say plainly what they did, like 'Ava and her dad looked for bugs in the yard and played a pretend " +
            "game.' Say only what happened; don't guess at meanings or add anything that wasn't said. Plain " +
            "text, no heading, no list."

        const val CASUAL_POINTS = "List 2 to 5 key points of this recording: what was done and talked about, in " +
            "plain words. After each point write a bar and the numbers of the lines where it comes up. For " +
            "example:\n- Ava and her dad looked for bugs under rocks | 3, 6\n" +
            "When it's pretend play or a game, say it's pretend (like 'Ava pretends the blocks are a cake'), " +
            "don't report it as fact. Keep separate stories apart and don't join details from one into another. " +
            "Leave out what the person recording said to themselves, and phrases that don't make sense. " +
            "No heading, no other text."

        const val CASUAL_TODOS = "This is a casual recording, so it most likely has no to-dos. List only a real task " +
            "someone said they will do on another day or later, outside what they were doing together, like " +
            "buying, calling, booking, sending or fixing something. Leave out anything done during the walk, " +
            "game or play, pretend play, and things said to a child in the moment (like 'I'll get it for you').\n" +
            "Write one line per to-do: '- Who | what they will do | when | line number'. When is a time only if " +
            "someone said one, otherwise '-'.\nIf there are no to-dos, reply exactly: None."

        const val CASUAL_TODO_RULE = "Answer yes only if it is a real task someone said they will do on another day " +
            "or later, outside what they were doing together (like buying, calling, booking, sending or fixing " +
            "something). Answer no if it happens during the walk, game or play, is pretend play, or is something " +
            "said to a child in the moment."

        const val POINTS = "List the key points of this recording as 3 to 8 themes: what was talked about, with " +
            "important facts, numbers, dates and names. After each theme write a bar and the numbers of the lines " +
            "where it comes up. For example:\n" +
            "- The launch moves to May | 4, 9, 15\n- The budget is 12,000 dollars | 21\n" +
            "Leave out background voices, announcements, and passing asides that aren't part of the conversation, " +
            "like items read off a shopping list. Keep separate stories and topics apart; don't join details " +
            "from one into another. Leave out phrases that don't make sense rather than guessing " +
            "what they meant. No heading, no other text."

        const val DECISIONS = "List the decisions made in this recording: things that were settled or chosen and " +
            "still hold after this conversation. Leave out requests or instructions in the moment (like 'hand me " +
            "that' or 'sit down'), questions, ideas someone is only thinking about, plain facts, and things someone " +
            "will do later. Write one line per decision: the name of the person who decided, as written in the " +
            "transcript, or 'Everyone' when it was decided together, then a colon, what was decided, a bar and " +
            "the number of the line where it was decided. For example:\n" +
            "- Ana: Go with the Austin venue | 14\n- Everyone: Meet again in May | 30\n" +
            "If nothing was decided, reply exactly: None."

        const val DECISION_RULE = "Answer yes only if it is something settled or chosen that still holds after " +
            "this moment. Answer no if it is a request or instruction in the moment (like 'hand me that' or " +
            "'sit down'), a question, an idea someone is only thinking about, or a plain fact."

        const val TODO_RULE = "Answer yes only if a speaker, or the group, clearly committed to doing it after " +
            "this conversation: they said they will do it, or agreed when asked. Answer no if it is something they " +
            "usually do or describe doing, a suggestion or idea nobody took on, an idea someone is only wondering " +
            "about or thinking aloud (like 'maybe it could...' or 'it would be cool if...'), something done right " +
            "there in the conversation (like answering a question or giving their details), or something already done."

        const val TODOS = "List the to-dos from this recording. A to-do is something a speaker, or the group, " +
            "committed to doing after this conversation: they said they will do it, or agreed when asked.\n" +
            "Leave out: things people usually do or describe doing, suggestions or ideas nobody took on, ideas " +
            "someone is only wondering about or thinking aloud (like 'maybe it could...' or 'it would be cool if...'), questions " +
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
