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

    data class Decision(val who: String?, val what: String)

    /** A to-do the model found: who, what, when (only when it was said) and the line it points at. */
    data class Todo(val who: String?, val what: String, val by: String?, val line: Int?)

    /** A checked to-do with the words it came from. */
    data class Source(val atMs: Long, val who: String?, val said: String)

    const val NO_DECISIONS = "No decisions."
    const val NO_TODOS = "No to-dos."
    private const val OVERVIEW = "## Overview"
    private const val KEY_POINTS = "## Key points"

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
    fun decisions(raw: String): List<Decision> = bullets(pairUp(raw)).mapNotNull { line ->
        val colon = line.indexOf(':')
        if (colon in 1..40 && line.substring(0, colon).trim().split(' ').size <= 4) {
            val who = line.substring(0, colon).trim()
            val what = line.substring(colon + 1).trim()
            if (what.isEmpty() || nameOnly(what)) null else Decision(who.takeUnless { blankWho(it) }, what)
        } else if (nameOnly(line)) null else Decision(null, line)
    }.distinctBy { NoteItems.key(it.what) }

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

    /** The line a to-do points at, or the line whose words match it best when it points nowhere. */
    fun lineFor(todo: Todo, lines: List<Line>): Line? {
        todo.line?.let { n -> lines.firstOrNull { it.n == n }?.let { return it } }
        val want = words(todo.what)
        if (want.isEmpty()) return null
        return lines.maxByOrNull { l -> overlap(want, words(l.text)) + if (todo.who != null && l.who == todo.who) 0.5 else 0.0 }
            ?.takeIf { overlap(want, words(it.text)) >= 2 }
    }

    /** The sentence in [line] that matches the to-do best, with when it starts. */
    fun source(todo: Todo, line: Line): Source {
        val want = words(todo.what)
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

    fun summaryMarkdown(overview: String, keyPoints: List<String>): String = buildString {
        append(OVERVIEW).append('\n').append(overview.trim()).append("\n\n")
        append(KEY_POINTS).append('\n')
        if (keyPoints.isEmpty()) append("- Nothing stood out.\n") else keyPoints.forEach { append("- ").append(it).append('\n') }
    }.trimEnd()

    /** Overview and key points from a summary in the new shape, or null for an older summary. */
    fun splitSummary(md: String?): Pair<String, String>? {
        if (md == null) return null
        val body = md.replace(Regex("^_Made with [^\n]*_\\s*"), "")
        val o = body.indexOf(OVERVIEW)
        val k = body.indexOf(KEY_POINTS)
        if (o < 0 || k < 0 || k < o) return null
        val overview = body.substring(o + OVERVIEW.length, k).trim()
        val points = body.substring(k + KEY_POINTS.length).trim()
        return overview to points
    }

    fun isNewShape(summaryMd: String?) = splitSummary(summaryMd) != null

    fun decisionsMarkdown(list: List<Decision>): String =
        if (list.isEmpty()) NO_DECISIONS
        else list.joinToString("\n") { d -> "- " + (d.who?.let { "$it: " } ?: "") + d.what }

    fun todosMarkdown(list: List<Pair<Todo, Source?>>): String =
        if (list.isEmpty()) NO_TODOS
        else list.joinToString("\n") { (t, src) ->
            val meta = listOfNotNull(t.who?.let { "who: $it" }, t.by?.let { "by: $it" })
            val head = "- [ ] " + t.what + if (meta.isEmpty()) "" else " (" + meta.joinToString("; ") + ")"
            if (src == null) head
            else head + "\n  > " + Speakers.stamp(src.atMs) + " " + (src.who?.let { "$it: " } ?: "") + src.said.replace('\n', ' ')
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
