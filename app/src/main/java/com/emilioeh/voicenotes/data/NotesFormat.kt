package com.emilioeh.voicenotes.data

/**
 * The note's sections as the summary model writes them, and how they're stored:
 *  - outputs/summary.md: "## Overview" (2 or 3 sentences) and "## Key points" (bullets)
 *  - outputs/decisions.md: "- Who: what was decided", or "No decisions."
 *  - outputs/todos.md: "- [ ] what (who: Name; by: when)" with the line it came from under it,
 *    "  > 4:12 Name: words they said", or "No to-dos."
 * Plain Kotlin, so the fast checks can test it without a phone.
 */
object NotesFormat {

    /** One numbered transcript line the model can point at: a turn, or part of a long one. */
    data class Line(val n: Int, val speaker: Int, val who: String?, val startMs: Long, val segments: List<Segment>) {
        val text: String get() = segments.joinToString(" ") { it.text.trim() }.trim()
        fun render(): String = "[$n] " + (who?.let { "$it: " } ?: "") + text
    }

    data class Decision(val who: String?, val what: String, val line: Int? = null)

    /** A key point treated as a theme: what it says, and the transcript lines that bear on it. */
    data class Theme(val text: String, val lines: List<Int>)

    /** A key point read back from a note: its words and the moments behind it (when, and "Who: words"). */
    data class KeyPoint(val text: String, val moments: List<Pair<Long, String>>)

    /** A to-do the model found: who, what, when (only when it was said) and the line it points at. */
    data class Todo(val who: String?, val what: String, val by: String?, val line: Int?)

    /** A checked to-do with the words it came from. */
    data class Source(val atMs: Long, val who: String?, val said: String)

    const val NO_DECISIONS = "No decisions."
    const val NO_TODOS = "No to-dos."
    private const val OVERVIEW = "## Overview"
    private const val KEY_POINTS = "## Key points"
    private const val ASIDES = "## Said to yourself"
    private val KIND = Regex("""<!--\s*kind:\s*([a-z]+)\s*-->""")

    /** What kind of recording the notes are for. Casual ones (a walk, play, a meal) get no decisions or to-dos made up. */
    const val CASUAL = "casual"

    // ------------------------------------------------------------------ transcript lines

    /**
     * Numbers the transcript for the model: one line per turn when there are speakers (long turns
     * split every [maxWords] words or so, at sentence ends), otherwise a few sentences per line.
     */
    fun lines(segments: List<Segment>, names: Map<Int, String>, maxWords: Int = 80): List<Line> {
        val withSpeakers = Speakers.has(segments)
        val out = mutableListOf<Line>()
        var cur = mutableListOf<Segment>()
        var words = 0
        fun flush() {
            if (cur.isEmpty()) return
            val k = cur.first().speaker
            val who = if (withSpeakers && k >= 0) Speakers.name(k, names) else null
            out += Line(out.size + 1, k, who, cur.first().startMs, cur.toList())
            cur = mutableListOf()
            words = 0
        }
        for (s in segments) {
            val t = s.text.trim()
            if (t.isEmpty()) continue
            val w = t.split(Regex("\\s+")).size
            val newSpeaker = withSpeakers && cur.isNotEmpty() && cur.first().speaker != s.speaker
            if (newSpeaker || (cur.isNotEmpty() && words + w > maxWords)) flush()
            cur += s
            words += w
        }
        flush()
        return out
    }

    // ------------------------------------------------------------------ reading what the model wrote

    private val bullet = Regex("""^\s*(?:[-*•]|\d+[.)])\s+(?:\[[ xX]?\]\s*)?""")

    /** Removes Markdown bold, stray quotes and a leading label like "Overview:". */
    private fun tidy(s: String) = s.replace("**", "").replace("__", "").trim()

    private fun isNone(s: String): Boolean {
        val t = tidy(s).trim().trimEnd('.', '!').lowercase()
        return t.isEmpty() || t == "none" || t == "n/a" || t.startsWith("no decisions") || t.startsWith("no to-dos") ||
            t.startsWith("no action items") || t.startsWith("nothing was decided") || t.startsWith("there are no") ||
            t.startsWith("there were no") || t == "no"
    }

    /** The overview as plain sentences: no heading, label or list marks. */
    fun overview(raw: String): String {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val joined = lines.joinToString(" ") { it.replace(bullet, "") }
        return tidy(joined.replace(Regex("^(overview|summary)\\s*:\\s*", RegexOption.IGNORE_CASE), ""))
    }

    /** Bullet lines as plain text. Lines that aren't bullets are kept when nothing else is there. */
    fun bullets(raw: String): List<String> {
        val all = raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val marked = all.filter { bullet.containsMatchIn(it) }.map { tidy(it.replace(bullet, "")) }
        val list = (marked.ifEmpty { if (all.size == 1 && isNone(all[0])) emptyList() else all.map(::tidy) })
        return list.filter { it.isNotEmpty() && !isNone(it) && !it.endsWith(":") }.distinctBy { NoteItems.key(it) }
    }

    /** "- Who: what was decided" lines. */
    fun decisions(raw: String): List<Decision> = bullets(pairUp(raw)).mapNotNull { full ->
        val (line, ref) = lineRef(full)
        val colon = line.indexOf(':')
        if (colon in 1..40 && line.substring(0, colon).trim().split(' ').size <= 4) {
            val who = line.substring(0, colon).trim()
            val what = line.substring(colon + 1).trim().trimEnd('|').trim()
            if (what.isEmpty() || nameOnly(what)) null else Decision(who.takeUnless { blankWho(it) }, what, ref.firstOrNull())
        } else if (nameOnly(line)) null else Decision(null, line, ref.firstOrNull())
    }.distinctBy { NoteItems.key(it.what) }

    /** "- theme | 3, 7, 12" lines: each key point with the lines that bear on it. */
    fun themes(raw: String): List<Theme> = bullets(raw).mapNotNull { full ->
        val (text, refs) = lineRef(full)
        val t = text.trim().trimEnd('|').trim()
        if (t.isEmpty() || isNone(t)) null else Theme(t, refs)
    }.distinctBy { NoteItems.key(it.text) }

    /**
     * Splits line numbers off the end of a model's line: "what | 4, 9", "what (line 4)", "what [4]".
     * Returns the words without them and the numbers found.
     */
    fun lineRef(s: String): Pair<String, List<Int>> {
        val bar = s.lastIndexOf('|')
        if (bar > 0) {
            val tail = s.substring(bar + 1)
            if (TAIL_REFS.matches(tail) && tail.any { it.isDigit() }) return s.substring(0, bar).trim() to numbers(tail)
        }
        val m = PAREN_REFS.find(s)
        if (m != null && m.range.first > 0) return s.substring(0, m.range.first).trim() to numbers(m.groupValues[1])
        return s to emptyList()
    }

    private val TAIL_REFS = Regex("""^[\s\d,;&\-–—\[\]]*(?:lines?)?[\s\d,;&\-–—\[\]andto]*\.?$""", RegexOption.IGNORE_CASE)
    // "(line 4)" or "[4]"; a bare "(2024)" stays part of the words.
    private val PAREN_REFS = Regex("""\s*(?:\(\s*lines?\s*|\[\s*(?:lines?\s*)?)(\d+(?:\s*(?:,|and|&)\s*\d+)*)\s*[)\]]\s*\.?\s*$""", RegexOption.IGNORE_CASE)

    /** "3, 7, 10–12" as 3, 7, 10, 11, 12. A range is kept short, so a stray "1-900" can't flood the list. */
    private fun numbers(s: String): List<Int> =
        Regex("""(\d+)(?:\s*(?:-|–|—|to)\s*(\d+))?""").findAll(s).flatMap { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@flatMap emptySequence()
            val b = m.groupValues[2].toIntOrNull()
            if (b != null && b > a && b - a <= 12) (a..b).asSequence() else sequenceOf(a)
        }.distinct().toList()

    /**
     * Splits the numbered lines, in order, into parts of at most [budget] tokens, so a transcript
     * longer than the model can hold is read in parts and no line is left out.
     */
    fun split(lines: List<Line>, budget: Int, count: (String) -> Int): List<List<Line>> {
        val parts = mutableListOf<MutableList<Line>>()
        var tokens = 0
        for (l in lines) {
            val t = count(l.render()) + 1
            if (parts.isEmpty() || (tokens + t > budget && parts.last().isNotEmpty())) {
                parts += mutableListOf<Line>()
                tokens = 0
            }
            parts.last() += l
            tokens += t
        }
        return parts
    }

    /**
     * Small models sometimes copy the format's words, writing "- Who: Ana" and then "What was decided: ...".
     * Joins such pairs into "- Ana: ...".
     */
    private fun pairUp(raw: String): String {
        val out = mutableListOf<String>()
        var who: String? = null
        for (r in raw.lines()) {
            val t = r.trim().removePrefix("-").removePrefix("*").trim()
            val w = Regex("""(?i)^who\s*:\s*(.+)$""").find(t)
            val what = Regex("""(?i)^what[^:]{0,25}:\s*(.+)$""").find(t)
            when {
                w != null -> { who?.let { out += "- $it" }; who = w.groupValues[1].trim() }
                what != null && who != null -> { out += "- $who: ${what.groupValues[1].trim()}"; who = null }
                else -> { who?.let { out += "- $it" }; who = null; out += r }
            }
        }
        who?.let { out += "- $it" }
        return out.joinToString("\n")
    }

    /** A line that only names someone, like "Maria (Speaker 1)" or "Speaker 2", and says nothing that was decided. */
    private fun nameOnly(s: String): Boolean {
        val t = s.trim().trimEnd('.')
        if (Regex("""(?i)^speaker \d+$""").matches(t)) return true
        val m = Regex("""(?i)^([^()]{1,40})\((speaker \d+|[^()]*speaker[^()]*)\)$""").find(t) ?: return false
        return m.groupValues[1].trim().split(Regex("\\s+")).size <= 3
    }

    /** "- Who | what | when | line" lines. */
    fun todos(raw: String): List<Todo> = raw.lines().mapNotNull { r ->
        val l = r.trim()
        if (!l.contains('|')) return@mapNotNull null
        val parts = l.replace(bullet, "").split('|').map { tidy(it) }
        if (parts.size < 2) return@mapNotNull null
        val who = parts[0].removePrefix("Who:").removePrefix("who:").trim()
        val what = parts[1].trim().trimEnd('.')
        if (what.isEmpty() || isNone(what) || what.equals("what they will do", true)) return@mapNotNull null
        val whenText = parts.getOrNull(2)?.let { cleanWhen(it) }
        val line = parts.drop(2).asReversed().firstNotNullOfOrNull { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
            ?.takeIf { parts.size >= 4 || whenText == null }
        Todo(who.takeUnless { blankWho(it) }, what.replaceFirstChar { it.uppercase() }, whenText, line)
    }.distinctBy { NoteItems.key(it.what) }

    private fun blankWho(w: String): Boolean {
        val t = w.trim().lowercase()
        return t.isEmpty() || t == "-" || t == "?" || t == "unknown" || t == "none" || t == "who" || t == "n/a"
    }

    private val timeWords = Regex(
        """\b(today|tonight|tomorrow|morning|afternoon|evening|night|noon|midnight|week|weekend|month|year|quarter|""" +
            """monday|tuesday|wednesday|thursday|friday|saturday|sunday|""" +
            """january|february|march|april|may|june|july|august|september|october|november|december|""" +
            """jan|feb|mar|apr|jun|jul|aug|sep|sept|oct|nov|dec|eod|end of|next|asap|soon|later|hour|hours|minutes|days)\b|\d""",
        RegexOption.IGNORE_CASE,
    )

    /** A when that names a time, or null for "-", "not specified", "when asked" and the like. */
    fun cleanWhen(raw: String): String? {
        var t = tidy(raw).trim().trimEnd('.')
        t = t.replace(Regex("^(?:(?:when|by|due)\\s*:\\s*|by\\s+)", RegexOption.IGNORE_CASE), "")
        if (t.isEmpty() || t == "-" || t == "–" || isNone(t)) return null
        val lower = t.lowercase()
        val vague = listOf("not specified", "unspecified", "not said", "not mentioned", "no time", "unknown", "none given", "n/a", "tbd")
        if (vague.any { lower.contains(it) }) return null
        if (Regex("""^\d+$""").matches(t)) return null // a line number in the wrong place
        if (!timeWords.containsMatchIn(t)) return null
        return t
    }

    /** Keeps [by] only when its words were said in the line or the ones around it. */
    fun whenSaid(by: String?, nearby: String): String? {
        if (by == null) return null
        val said = nearby.lowercase()
        val words = by.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 && it !in setOf("the", "end", "next", "this", "by") }
        if (words.isEmpty()) return by.takeIf { said.contains(by.lowercase()) }
        return by.takeIf { words.any { said.contains(it) } }
    }

    /** "1: yes" lines from the check, by item number. */
    fun verdicts(raw: String): Map<Int, Boolean> {
        val out = HashMap<Int, Boolean>()
        for (l in raw.lines()) {
            val m = Regex("""^\s*[-*]?\s*(?:item\s*)?(\d+)\s*[:.)\-]\s*\**\s*(yes|no)\b""", RegexOption.IGNORE_CASE).find(l) ?: continue
            out[m.groupValues[1].toInt()] = m.groupValues[2].equals("yes", true)
        }
        return out
    }

    /** The lines a theme points at that are in [lines], or the best-matching line when it points at none. */
    fun linesFor(theme: Theme, lines: List<Line>, max: Int = 5): List<Line> {
        val byN = lines.associateBy { it.n }
        val given = theme.lines.mapNotNull { byN[it] }.distinct().take(max)
        if (given.isNotEmpty()) return given
        return listOfNotNull(lineFor(Todo(null, theme.text, null, null), lines))
    }

    /**
     * The line a decision points at, or the line whose words match it best. When the model points at
     * a question or request and the person it names answers in the next line, that answer is the moment.
     */
    fun lineFor(d: Decision, lines: List<Line>): Line? {
        val line = lineFor(Todo(d.who, d.what, null, d.line), lines) ?: return null
        val who = d.who?.lowercase() ?: return line
        if (line.who?.lowercase() == who) return line
        val next = lines.firstOrNull { it.n == line.n + 1 } ?: return line
        return if (next.who?.lowercase() == who) next else line
    }

    private val PROMISE = Regex("""\b(i['’]ll|i will|i['’]m going to|we['’]ll|we will|let me)\b""", RegexOption.IGNORE_CASE)

    /**
     * Lines where someone says they will do something ("I'll ...", "we will ...") that none of the
     * to-dos found points at, so the model can be asked about them once more.
     */
    fun unclaimedPromises(lines: List<Line>, found: List<Todo>, max: Int = 4): List<Line> {
        val cited = found.mapNotNull { lineFor(it, lines)?.n }.toSet()
        return lines.filter { it.n !in cited && (PROMISE.containsMatchIn(it.text) || LiveTags.soundsLikePlan(it.text)) }.take(max)
    }

    /** The line a to-do points at, or the line whose words match it best when it points nowhere. */
    fun lineFor(todo: Todo, lines: List<Line>): Line? {
        todo.line?.let { n -> lines.firstOrNull { it.n == n }?.let { return it } }
        val want = words(todo.what)
        if (want.isEmpty()) return null
        return lines.maxByOrNull { l -> overlap(want, words(l.text)) + if (todo.who != null && l.who == todo.who) 0.5 else 0.0 }
            ?.takeIf { overlap(want, words(it.text)) >= 2 }
    }

    /** The sentence in [line] that matches the to-do best, with when it starts. */
    fun source(todo: Todo, line: Line): Source = source(todo.what, line)

    /** The sentence in [line] that matches [text] best, with when it starts. */
    fun source(text: String, line: Line): Source {
        val want = words(text)
        val seg = line.segments.maxByOrNull { overlap(want, words(it.text)) } ?: line.segments.first()
        var said = seg.text.trim()
        if (said.length < 40 && line.segments.size > 1) {
            // A very short sentence ("Sure, I can do that.") reads better with the one before it.
            val i = line.segments.indexOf(seg)
            if (i > 0) said = line.segments[i - 1].text.trim() + " " + said
        }
        if (said.length > 220) said = said.take(217).substringBeforeLast(' ') + "…"
        return Source(seg.startMs, line.who, said)
    }

    /**
     * The lines that back up a point: of the lines the model pointed at, those that share a word with
     * it (names of the people talking don't count, they're in every line). When none does, the line
     * that matches it best, if any shares two words. Empty means nothing in the transcript backs it.
     */
    fun backing(text: String, pointed: List<Line>, all: List<Line>, names: Collection<String>, max: Int = 5): List<Line> {
        val skip = names.flatMap { words(it) }.toSet()
        val want = words(text) - skip
        if (want.isEmpty()) return emptyList()
        val kept = pointed.filter { overlap(want, words(it.text) - skip) >= 1 }.take(max)
        if (kept.isNotEmpty()) return kept
        val best = all.maxByOrNull { overlap(want, words(it.text) - skip) } ?: return emptyList()
        return if (overlap(want, words(best.text) - skip) >= 2) listOf(best) else emptyList()
    }

    /**
     * True when two items say the same thing: most of their words match, or they come from the same
     * line and share a word ("Get the leaves for Lily" and "Grab leaves for Lily").
     */
    fun sameItem(a: String, b: String, lineA: Int? = null, lineB: Int? = null): Boolean {
        val wa = words(a)
        val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty()) return NoteItems.key(a) == NoteItems.key(b)
        val shared = wa.count { it in wb }
        if (lineA != null && lineA == lineB && shared >= 1) return true
        return shared.toDouble() / minOf(wa.size, wb.size) >= 0.75 || shared.toDouble() / (wa + wb).size >= 0.5
    }

    /** [items] with later near-copies left out (see [sameItem]). */
    fun <T> withoutRepeats(items: List<T>, text: (T) -> String, line: (T) -> Int? = { null }): List<T> {
        val out = mutableListOf<T>()
        for (it in items) if (out.none { o -> sameItem(text(o), text(it), line(o), line(it)) }) out += it
        return out
    }

    private val stop = setOf(
        "the", "and", "for", "that", "this", "with", "will", "you", "your", "they", "them", "have", "has", "are", "was",
        "were", "can", "could", "should", "would", "about", "into", "from", "what", "when", "then", "there", "their",
        "just", "like", "yeah", "okay", "going", "gonna", "get", "got", "need", "make", "sure",
    )

    private fun words(s: String): Set<String> =
        s.lowercase().split(Regex("[^a-z0-9']+")).map { it.trim('\'') }.filter { it.length >= 3 && it !in stop }
            .map { it.removeSuffix("s") }.toSet()

    private fun overlap(a: Set<String>, b: Set<String>): Double = a.count { it in b }.toDouble()

    // ------------------------------------------------------------------ writing and reading the files

    fun summaryMarkdown(overview: String, keyPoints: List<String>): String =
        summaryWithMoments(overview, keyPoints.map { it to emptyList() })

    /** The summary file, each key point followed by the moments behind it as "  > m:ss Who: words" lines. */
    fun summaryWithMoments(
        overview: String,
        keyPoints: List<Pair<String, List<Source>>>,
        asides: List<Pair<String, List<Source>>> = emptyList(),
        kind: String? = null,
    ): String = buildString {
        if (kind != null) append("<!-- kind: ").append(kind).append(" -->\n")
        append(OVERVIEW).append('\n').append(overview.trim()).append("\n\n")
        append(KEY_POINTS).append('\n')
        if (keyPoints.isEmpty()) append("- Nothing stood out.\n")
        else keyPoints.forEach { (p, moments) ->
            append("- ").append(p).append('\n')
            moments.forEach { append(sourceLine(it)).append('\n') }
        }
        if (asides.isNotEmpty()) {
            append('\n').append(ASIDES).append('\n')
            asides.forEach { (p, moments) ->
                append("- ").append(p).append('\n')
                moments.forEach { append(sourceLine(it)).append('\n') }
            }
        }
    }.trimEnd()

    /** The kind the notes were made for ("casual", "work", ...), or null for older notes. */
    fun kind(summaryMd: String?): String? = summaryMd?.let { KIND.find(it)?.groupValues?.get(1) }

    /** The text without the kind mark, for copying and sharing. */
    fun withoutKind(md: String): String = md.replace(Regex("""<!--\s*kind:[^>]*-->\s*"""), "")

    /** What the person recording said to themselves, in between talking with others, or empty. */
    fun asides(summaryMd: String?): List<KeyPoint> {
        if (summaryMd == null) return emptyList()
        val a = summaryMd.indexOf(ASIDES)
        if (a < 0) return emptyList()
        return keyPoints(summaryMd.substring(a + ASIDES.length))
    }

    private fun sourceLine(src: Source) =
        "  > " + Speakers.stamp(src.atMs) + " " + (src.who?.let { "$it: " } ?: "") + src.said.replace('\n', ' ')

    /** The key points of a summary's Key points part, each with the moments listed under it. */
    fun keyPoints(pointsMd: String): List<KeyPoint> {
        val out = mutableListOf<KeyPoint>()
        for (raw in pointsMd.lines()) {
            if (raw.isBlank()) continue
            val src = readSource(raw)
            if (src != null) {
                if (out.isNotEmpty()) out[out.size - 1] = out.last().let { it.copy(moments = it.moments + src) }
                continue
            }
            val t = lineRef(raw.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim()).first.trimEnd('|').trim()
            if (t.isNotEmpty()) out += KeyPoint(t, emptyList())
        }
        return out
    }

    /** Overview and key points from a summary in the new shape, or null for an older summary. */
    fun splitSummary(md: String?): Pair<String, String>? {
        if (md == null) return null
        val body = md.replace(Regex("^_Made with [^\n]*_\\s*"), "")
        val o = body.indexOf(OVERVIEW)
        val k = body.indexOf(KEY_POINTS)
        if (o < 0 || k < 0 || k < o) return null
        val overview = body.substring(o + OVERVIEW.length, k).trim()
        val rest = body.substring(k + KEY_POINTS.length)
        val points = rest.substringBefore(ASIDES).trim()
        return overview to points
    }

    fun isNewShape(summaryMd: String?) = splitSummary(summaryMd) != null

    fun decisionsMarkdown(list: List<Decision>): String = decisionsWithSources(list.map { it to null })

    /** The decisions file, each decision followed by the line it came from when known. */
    fun decisionsWithSources(list: List<Pair<Decision, Source?>>): String =
        if (list.isEmpty()) NO_DECISIONS
        else list.joinToString("\n") { (d, src) ->
            "- " + (d.who?.let { "$it: " } ?: "") + d.what + (src?.let { "\n" + sourceLine(it) } ?: "")
        }

    fun todosMarkdown(list: List<Pair<Todo, Source?>>): String =
        if (list.isEmpty()) NO_TODOS
        else list.joinToString("\n") { (t, src) ->
            val meta = listOfNotNull(t.who?.let { "who: $it" }, t.by?.let { "by: $it" })
            val head = "- [ ] " + t.what + if (meta.isEmpty()) "" else " (" + meta.joinToString("; ") + ")"
            if (src == null) head else head + "\n" + sourceLine(src)
        }

    /** A source line "  > 4:12 Name: words" read back: when, and the words with the name. */
    fun readSource(line: String): Pair<Long, String>? {
        val m = Regex("""^\s*>\s*(\d+):(\d{2})(?::(\d{2}))?\s+(.*)$""").find(line) ?: return null
        val a = m.groupValues[1].toLong()
        val b = m.groupValues[2].toLong()
        val c = m.groupValues[3].takeIf { it.isNotEmpty() }?.toLong()
        val secs = if (c != null) a * 3600 + b * 60 + c else a * 60 + b
        return secs * 1000 to m.groupValues[4].trim()
    }
}
