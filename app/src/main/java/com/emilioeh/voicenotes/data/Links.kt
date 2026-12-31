package com.emilioeh.voicenotes.data

import kotlin.math.min

/**
 * Connections: key points from different recordings and readings that share an idea underneath
 * while being about different things on the surface.
 *
 * The steps (plain Kotlin here, so it can be tested off the phone):
 * 1. Key points per item: a recording's notes already list them, each with the moment it was said; the
 *    language model keeps only real ideas that what was said backs up. Casual recordings are left out.
 *    A reading's are the lines the person highlighted, put into words by the language model, and then the ones
 *    it pulls out by itself, each with a quote checked against the text.
 * 2. Tags per point, from the language model: concrete ones (what it's about) and abstract ones (the
 *    pattern underneath, in words that could fit another field).
 * 3. Matching in code: two points link when their abstract tags mean the same thing while their
 *    concrete tags don't. Vague tags that would fit anything are dropped first.
 * 4. A checker (a second, different language model) reads the best pairs and only lets through those that
 *    share a specific idea; the rest are never shown.
 */
object Links {

    /** One key point, with where it came from so the app can open it there. */
    data class Point(
        /** "rec:<id>" or "read:<id>". */
        val source: String,
        val text: String,
        /** Words from the item that back the point: what was said, or a quote from the reading. */
        val quote: String = "",
        /** Where it was said in a recording, in milliseconds, or -1. */
        val atMs: Long = -1,
        /** The paragraph of a reading it came from, or -1. */
        val block: Int = -1,
        /** From words the person highlighted, not found by the model (see [Highlighted]). */
        val mine: Boolean = false,
    ) {
        val key: String get() = source + "|" + text
    }

    data class Tags(val concrete: List<String>, val abstract: List<String>) {
        val all: List<String> get() = concrete + abstract
        val isEmpty: Boolean get() = abstract.isEmpty()
    }

    data class Tagged(val point: Point, val tags: Tags)

    /** Two points that share an idea. [shared] is the abstract tag that matched best, from [a]. */
    /** [why] is the writer's few sentences on how the two connect (empty before the writer). */
    data class Link(val a: Point, val b: Point, val shared: String, val sharedB: String, val score: Float, val why: String = "")

    // ------------------------------------------------------------------ key points from a reading

    const val POINTS_SYSTEM = "You pull the main ideas out of a passage of writing. You only use what the passage says."

    /** About how many words of a reading go to the model at once. */
    const val SECTION_WORDS = 1200
    /** Most parts of one reading read for key points; a long book gets parts spread through it. */
    const val MAX_SECTIONS = 8

    /** A part of a reading: its text and the first paragraph it starts at. */
    data class Section(val text: String, val firstBlock: Int)

    /**
     * Cuts a reading's paragraphs (text, isHeading) into parts of about [SECTION_WORDS] words, starting a
     * new part at a heading once the current one is half full. At most [max] parts, spread evenly.
     */
    fun sections(blocks: List<Pair<String, Boolean>>, words: Int = SECTION_WORDS, max: Int = MAX_SECTIONS): List<Section> {
        val all = ArrayList<Section>()
        val sb = StringBuilder()
        var n = 0
        var first = -1
        fun flush() {
            if (n >= 40) all += Section(sb.toString().trim(), first)
            sb.setLength(0); n = 0; first = -1
        }
        blocks.forEachIndexed { i, (text, heading) ->
            val t = text.trim()
            if (t.isEmpty()) return@forEachIndexed
            if (heading && n >= words / 2) flush()
            if (first < 0) first = i
            sb.append(t).append(if (heading) "\n" else "\n\n")
            if (!heading) n += wordCount(t)
            if (n >= words) flush()
        }
        flush()
        if (all.size <= max) return all
        return (0 until max).map { k -> all[(k * all.size) / max] }
    }

    fun pointsPrompt(section: String, most: Int): String = buildString {
        append("Passage:\n<<<\n").append(section.trim()).append("\n>>>\n\n")
        append("Write up to ").append(most).append(" key ideas from this passage, the most important first. ")
        append("For each, one line: the idea in your own words, then a bar, then the quote. For example:\n")
        append("Short daily practice does more than rare long sessions. | ten minutes every day did more than an hour on Sunday\n")
        append("An idea is a claim, a lesson, a finding, or a way of doing something that someone could use elsewhere. ")
        append("Not an idea: what happens next in a story, who says what to whom, a description of a place or a scene, ")
        append("or a passing remark. For a story, only write an idea if the story itself makes a point; otherwise write NONE. ")
        append("The idea is one plain sentence of 25 words or fewer that makes sense on its own. ")
        append("The quote is a short phrase of 5 to 20 words copied word for word from the passage that backs the idea. ")
        append("If the passage has no real idea (story events, a list of links, thanks, a table of contents, references), write NONE.")
    }

    // ------------------------------------------------------------------ checking a recording's key points

    const val CHECK_SYSTEM = "You sort notes from a recording into real ideas worth keeping and everything else. You are strict."

    /**
     * Asks which of a recording's key points are real ideas backed by what was said. [points] are (point, what was
     * said) pairs; the model answers with the numbers to keep.
     */
    fun checkPrompt(points: List<Pair<String, String>>): String = buildString {
        append("Each numbered note below is a key point from a recording, followed by what was said that backs it.\n\n")
        points.forEachIndexed { i, (p, said) ->
            append(i + 1).append(". ").append(p.replace('\n', ' ').trim()).append('\n')
            append("   Said: \"").append(said.replace('\n', ' ').trim().take(300)).append("\"\n")
        }
        append("\nKeep a note only if both are true:\n")
        append("- It is a real idea: a claim, a lesson, a decision with its reason, a finding, or a way of doing something.\n")
        append("- What was said backs it up (a question alone, or words about something else, do not).\n")
        append("Drop notes that describe the setting or who is talking, small talk, play, jokes, a story's events, ")
        append("likes and dislikes, or plain facts with no lesson.\n\n")
        append("Judge every note on its own. Answer with one line per note, in order, in this exact form:\n")
        append("1 | keep\n2 | drop\n")
    }

    private val KEEP_LINE = Regex("""^\s*\**\s*(\d+)\s*\**\s*[.):|-]*\s*\**\s*(keep|drop)\b""", RegexOption.IGNORE_CASE)

    /** The point numbers (from 0) the model kept. Anything it didn't clearly keep is dropped. */
    fun parseKeep(reply: String, count: Int): Set<Int> {
        val out = HashSet<Int>()
        for (line in reply.lines()) {
            val m = KEEP_LINE.find(line) ?: continue
            val n = m.groupValues[1].toIntOrNull() ?: continue
            if (n in 1..count && m.groupValues[2].equals("keep", true)) out += n - 1
        }
        return out
    }

    /** The model's key points for one part, keeping only those whose quote really is in the passage. */
    fun parsePoints(reply: String, section: String, most: Int): List<Pair<String, String>> {
        val hay = squash(section)
        val out = ArrayList<Pair<String, String>>()
        for (raw in reply.lines()) {
            val line = raw.trim().removePrefix("-").removePrefix("*").trim().replace(Regex("""^\d+[.)]\s*"""), "")
                .replace(Regex("""(?i)^(key )?idea\s*\d*\s*[:.)]\s*"""), "")
            val bar = line.indexOf('|')
            if (bar <= 0) continue
            val idea = line.substring(0, bar).trim().trim('"', '*').trim()
            val quote = line.substring(bar + 1).trim().trim('"', '“', '”', '*').trim()
            if (idea.length < 12 || idea.equals("idea", true) || quote.isEmpty()) continue
            val q = squash(quote)
            if (q.length < 8 || !hay.contains(q)) continue
            if (out.any { squash(it.first) == squash(idea) }) continue
            out += idea.trimEnd('.') + "." to quote
            if (out.size >= most) break
        }
        return out
    }

    /** The paragraph that holds [quote], or [fallback]. */
    fun blockOf(quote: String, blocks: List<String>, fallback: Int): Int {
        val q = squash(quote)
        if (q.isEmpty()) return fallback
        val i = blocks.indexOfFirst { squash(it).contains(q) }
        return if (i >= 0) i else fallback
    }

    // ------------------------------------------------------------------ tags

    const val TAGS_SYSTEM = "You label ideas from two angles: what each is concretely about, and the general pattern underneath it."

    /** Points tagged in one go. */
    const val TAG_BATCH = 8

    fun tagsPrompt(points: List<String>): String = buildString {
        append("For each numbered idea, write one line in this exact form:\n")
        append("N | concrete: tag; tag | abstract: tag; tag; tag\n\n")
        append("Concrete tags name the specific subject, field, thing or people the idea is about, 1 to 3 words each ")
        append("(like \"toddler bedtime\", \"bridge design\", \"sales calls\").\n")
        append("Abstract tags name the specific mechanism underneath: how one thing causes or changes another, in plain ")
        append("words that could just as well describe something in a completely different field, 3 to 6 words each ")
        append("(like \"small habits add up\", \"feedback comes too late\", \"trust is built slowly\", ")
        append("\"rules work when they are visible\"). ")
        append("Never use vague tags that would fit almost anything, like \"context shapes meaning\", \"shared experience\", ")
        append("\"emotional resonance\", \"relationships matter\" or \"perspective changes things\". ")
        append("Never repeat a concrete word in an abstract tag.\n")
        append("Give 2 concrete and 3 abstract tags per idea.\n\nIdeas:\n")
        points.forEachIndexed { i, p -> append(i + 1).append(". ").append(p.replace('\n', ' ').trim()).append('\n') }
    }

    /**
     * Words that say nothing specific on their own. An abstract tag made only of these (plus small words) fits
     * almost any two ideas, so it's dropped: "context shapes meaning", "shared experience", "emotional resonance".
     */
    private val VAGUE = setOf(
        "context", "contexts", "meaning", "meanings", "meaningful", "shape", "shapes", "shaped", "shaping", "experience", "experiences",
        "shared", "sharing", "share", "emotion", "emotions", "emotional", "resonance", "resonates", "connection", "connections",
        "connected", "connect", "relationship", "relationships", "relation", "perspective", "perspectives", "matter", "matters",
        "importance", "important", "impact", "impacts", "potential", "dynamic", "dynamics", "influence", "influences",
        "change", "changes", "changing", "growth", "grow", "understanding", "understand", "human", "nature", "life", "value",
        "values", "identity", "power", "complexity", "complex", "balance", "journey", "story", "stories", "role", "roles",
        "define", "defines", "defined", "dictate", "dictates", "exist", "exists", "existence", "danger", "consequence",
        "consequences", "scale", "obligation", "obligations", "interaction", "interactions", "personal", "people", "things",
        "thing", "self", "others", "world", "reality", "truth", "feelings", "feeling", "everything", "something", "key",
        "can", "be", "is", "are", "has", "have", "matter", "affects", "affect", "creates", "create", "drives", "drive",
    )
    private val SMALL = setOf("a", "an", "the", "of", "to", "in", "on", "and", "or", "for", "with", "by", "from", "our", "its", "their", "how", "what")

    /** True for an abstract tag too vague to link anything (see [VAGUE]). */
    fun isVague(tag: String): Boolean {
        val ws = tag.lowercase().split(Regex("""[^\p{L}']+""")).filter { it.isNotBlank() && it !in SMALL }
        return ws.isEmpty() || ws.all { it in VAGUE }
    }

    private val TAG_LINE = Regex("""^\s*\**\s*(\d+)\s*[.):|-]?\s*(.*)$""")

    /** The tags for each idea in the order given; an idea the model skipped gets empty tags. */
    fun parseTags(reply: String, count: Int): List<Tags> {
        val out = MutableList(count) { Tags(emptyList(), emptyList()) }
        for (raw in reply.lines()) {
            val m = TAG_LINE.find(raw) ?: continue
            val n = m.groupValues[1].toIntOrNull() ?: continue
            if (n !in 1..count) continue
            val rest = m.groupValues[2]
            val concrete = field(rest, "concrete")
            val abstract = field(rest, "abstract")
            if (abstract.isEmpty()) continue
            out[n - 1] = Tags(concrete.take(4), abstract.filterNot { it in concrete || isVague(it) }.take(5))
        }
        return out
    }

    private fun field(line: String, name: String): List<String> {
        val m = Regex("""(?i)$name\s*:\s*([^|]*)""").find(line) ?: return emptyList()
        return m.groupValues[1].split(';', ',')
            .map { tidyTag(it) }
            .filter { it.length in 2..60 }
            .distinct()
    }

    fun tidyTag(t: String): String = t.trim().trim('"', '\'', '*', '.', '“', '”').trim().lowercase().replace(Regex("""\s+"""), " ")

    // ------------------------------------------------------------------ matching

    // The two limits below are for centred vectors (see [centred]). On made-up notes (connections bench) the
    // closest tag pair of a real link scored about 0.35 to 0.6, while the middle of all pairs was about 0.19.

    /** How similar two abstract tags must be, at best, for a pair to count at all. */
    const val MIN_BEST = 0.28f
    /** Lowest score a pair can have and still be shown. */
    const val MIN_SCORE = 0.20f
    /** Fewest tags for [centred] to take the shared direction out; fewer and the average is too unsteady. */
    const val MIN_TO_CENTRE = 8

    /**
     * The tag vectors with their average taken away, then set back to length 1. The embedding model puts all
     * short phrases close together (about 0.8 alike on average), which hides what sets two ideas apart;
     * taking out the shared part spreads them so related tags stand out.
     */
    fun centred(vectors: Map<String, FloatArray>): Map<String, FloatArray> {
        if (vectors.size < MIN_TO_CENTRE) return vectors
        val dims = vectors.values.first().size
        val mean = FloatArray(dims)
        for (v in vectors.values) for (i in 0 until min(dims, v.size)) mean[i] += v[i] / vectors.size
        return vectors.mapValues { (_, v) ->
            val c = FloatArray(dims) { i -> (if (i < v.size) v[i] else 0f) - mean[i] }
            var n = 0.0
            for (x in c) n += x * x
            if (n > 1e-12) {
                val inv = (1.0 / kotlin.math.sqrt(n)).toFloat()
                for (i in c.indices) c[i] *= inv
            }
            c
        }
    }
    /** How much shared concrete subject counts against a pair. */
    const val CONCRETE_WEIGHT = 0.5f
    /** Pairs scored in full per point, after a quick first look. */
    const val CANDIDATES = 24
    /** Most links shown. */
    const val MAX_LINKS = 60
    /** Most links any one point takes part in, so one busy point doesn't fill the page. */
    const val PER_POINT = 2
    /** Most links any one recording or reading takes part in. */
    const val PER_ITEM = 3
    /** Most pairs sent to the checker in one run, best scores first. */
    const val TO_JUDGE = 40
    /** Most pairs per point and per item among those sent to the checker (looser than what's shown). */
    const val JUDGE_PER_POINT = 3
    const val JUDGE_PER_ITEM = 8
    /**
     * Added to a pair's score for each side the person highlighted, once it's good enough to count at all. A line
     * they cared about goes ahead of one the model picked unless that one fits clearly better.
     */
    const val MINE = 0.1f
    /** Pairs of the same two items sent to the checker when a highlight is in them; one otherwise. */
    const val JUDGE_MINE_PER_PAIR = 3

    /**
     * Pairs of points from different items (and different folders, when both are filed) whose abstract
     * tags match while their concrete tags differ, best first.
     *
     * [vectorOf] gives a length-1 meaning vector for a tag (or null). [folderOf] gives an item's folder. [kin] is
     * true for two items that are about each other, like a highlight and the recording made about it.
     */
    fun match(
        points: List<Tagged>,
        vectorOf: (String) -> FloatArray?,
        folderOf: (String) -> String?,
        kin: (String, String) -> Boolean = { _, _ -> false },
    ): List<Link> {
        class P(val t: Tagged, val abs: List<Pair<String, FloatArray>>, val con: List<FloatArray>, val centre: FloatArray?, val folder: String?)
        val ps = points.mapNotNull { t ->
            val abs = t.tags.abstract.mapNotNull { a -> vectorOf(a)?.let { a to it } }
            if (abs.isEmpty()) return@mapNotNull null
            val con = t.tags.concrete.mapNotNull { vectorOf(it) }
            P(t, abs, con, centre(abs.map { it.second }), folderOf(t.point.source))
        }
        if (ps.size < 2) return emptyList()

        fun apart(x: P, y: P): Boolean =
            x.t.point.source != y.t.point.source && (x.folder == null || y.folder == null || x.folder != y.folder) &&
                !kin(x.t.point.source, y.t.point.source)

        // Quick first look: closeness of the abstract tags on average.
        val pairs = HashSet<Long>()
        for (i in ps.indices) {
            val near = ArrayList<Pair<Int, Float>>()
            for (j in ps.indices) {
                if (i == j || !apart(ps[i], ps[j])) continue
                near += j to dot(ps[i].centre!!, ps[j].centre!!)
            }
            near.sortByDescending { it.second }
            for ((j, _) in near.take(CANDIDATES)) pairs += if (i < j) i.toLong() shl 32 or j.toLong() else j.toLong() shl 32 or i.toLong()
        }

        val scored = ArrayList<Link>()
        for (code in pairs) {
            val x = ps[(code ushr 32).toInt()]
            val y = ps[(code and 0xffffffffL).toInt()]
            var best = -1f
            var bestA = ""
            var bestB = ""
            for ((ta, va) in x.abs) for ((tb, vb) in y.abs) {
                val d = dot(va, vb)
                if (d > best) { best = d; bestA = ta; bestB = tb }
            }
            if (best < MIN_BEST) continue
            val abstract = (soft(x.abs.map { it.second }, y.abs.map { it.second }) + soft(y.abs.map { it.second }, x.abs.map { it.second })) / 2f
            val concrete = if (x.con.isEmpty() || y.con.isEmpty()) 0f else (soft(x.con, y.con) + soft(y.con, x.con)) / 2f
            val score = (abstract + best) / 2f - CONCRETE_WEIGHT * concrete
            if (score < MIN_SCORE) continue
            scored += Link(x.t.point, y.t.point, bestA, bestB, score + MINE * listOf(x, y).count { it.t.point.mine })
        }
        return scored.sortedByDescending { it.score }
    }

    /**
     * The pairs worth sending to the checker: best scores first, each pair of items once (a few times for
     * highlights, so one weak line doesn't hide the others), and no point or item in too many, so one busy item
     * can't use up the checker's time.
     */
    fun toJudge(scored: List<Link>): List<Link> =
        limit(scored, TO_JUDGE, JUDGE_PER_POINT, JUDGE_PER_ITEM, JUDGE_MINE_PER_PAIR)

    /** The links to show, from those the checker passed: each point once, each item in at most [PER_ITEM]. */
    fun pick(passed: List<Link>): List<Link> = limit(passed, MAX_LINKS, PER_POINT, PER_ITEM)

    private fun limit(links: List<Link>, most: Int, perPoint: Int, perItem: Int, minePerPair: Int = 1): List<Link> {
        val uses = HashMap<String, Int>()
        val items = HashMap<String, Int>()
        val itemPairs = HashMap<String, Int>()
        val out = ArrayList<Link>()
        for (l in links.sortedByDescending { it.score }) {
            if (out.size >= most) break
            val ip = listOf(l.a.source, l.b.source).sorted().joinToString("~")
            if ((itemPairs[ip] ?: 0) >= (if (l.a.mine || l.b.mine) minePerPair else 1)) continue
            if ((uses[l.a.key] ?: 0) >= perPoint || (uses[l.b.key] ?: 0) >= perPoint) continue
            if ((items[l.a.source] ?: 0) >= perItem || (items[l.b.source] ?: 0) >= perItem) continue
            itemPairs[ip] = (itemPairs[ip] ?: 0) + 1
            for (k in listOf(l.a.key, l.b.key)) uses[k] = (uses[k] ?: 0) + 1
            for (k in listOf(l.a.source, l.b.source)) items[k] = (items[k] ?: 0) + 1
            out += l
        }
        return out
    }

    // ------------------------------------------------------------------ the writer

    const val WRITER_SYSTEM =
        "You find the idea two passages from different subjects have in common, and explain it in plain words " +
            "to someone who knows neither. You only use what the two passages say. You don't force a link that isn't there."

    fun writerPrompt(a: Point, b: Point): String = buildString {
        append("Idea A: ").append(a.text.trim()).append('\n')
        append("Their words: \"").append(a.quote.replace('\n', ' ').trim().take(300)).append("\"\n\n")
        append("Idea B: ").append(b.text.trim()).append('\n')
        append("Their words: \"").append(b.quote.replace('\n', ' ').trim().take(300)).append("\"\n\n")
        append("If A and B share a specific idea underneath, answer in exactly two lines:\n")
        append("Shared: the shared idea in 3 to 12 plain words\n")
        append("Why: two or three short sentences on how A shows it and how B shows it, using their words.\n\n")
        append("If they only share a vague theme, a word, or nothing, answer only: NONE")
    }

    /** What the writer made of a pair: the shared idea and how each side shows it, or that they don't connect. */
    sealed class Written {
        data class Link(val shared: String, val why: String) : Written()
        object None : Written()
    }

    private val SHARED_LINE = Regex("""^shared\s*\**\s*[:\-]\s*\**\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val WHY_LINE = Regex("""^why\s*\**\s*[:\-]\s*\**\s*(.*)$""", RegexOption.IGNORE_CASE)

    /** Reads the writer's answer; null when it can't be read (asked again next time). */
    fun parseWriter(reply: String): Written? {
        if (Regex("""^\s*\**\s*NONE\b""", RegexOption.IGNORE_CASE).containsMatchIn(reply.trim())) return Written.None
        var shared = ""
        val why = StringBuilder()
        var inWhy = false
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*').trim()
            val sh = SHARED_LINE.find(line)
            val w = WHY_LINE.find(line)
            when {
                sh != null -> { shared = sh.groupValues[1].trim().trim('"', '*', '“', '”', '.').trim(); inWhy = false }
                w != null -> { why.append(w.groupValues[1].trim()); inWhy = true }
                inWhy && line.isNotEmpty() -> why.append(' ').append(line)
            }
        }
        if (shared.isBlank() || why.isBlank()) return null
        return Written.Link(shared, why.toString().trim())
    }

    // ------------------------------------------------------------------ the checker

    const val JUDGE_SYSTEM =
        "You decide whether two ideas from different subjects share a real, specific idea underneath that would help " +
            "someone think about one by way of the other. You are strict: most pairs you see should fail."

    /** Lowest checker score (1 to 5) a pair needs to be shown. */
    const val JUDGE_PASS = 4

    /** A link the person kept or dismissed, shown to the checker as an example of their taste. */
    data class Example(val shared: String, val a: String, val b: String, val kept: Boolean)

    fun judgePrompt(a: Point, b: Point, examples: List<Example> = emptyList()): String = buildString {
        if (examples.isNotEmpty()) {
            append("This person has judged links before. Let their choices guide what counts as worth their time.\n")
            for (e in examples) {
                append(if (e.kept) "Kept: " else "Dismissed: ")
                append(e.shared.trim()).append(" (").append(e.a.trim().take(120)).append(" / ").append(e.b.trim().take(120)).append(")\n")
            }
            append('\n')
        }
        append("Idea A: ").append(a.text.trim()).append('\n')
        append("Backed by: \"").append(a.quote.replace('\n', ' ').trim().take(300)).append("\"\n\n")
        append("Idea B: ").append(b.text.trim()).append('\n')
        append("Backed by: \"").append(b.quote.replace('\n', ' ').trim().take(300)).append("\"\n\n")
        append("Score the pair from 1 to 5:\n")
        append("5: both are real ideas, each is backed by its words, and they share a specific, surprising mechanism.\n")
        append("4: both are real ideas, each is backed, and they share a clear, specific mechanism.\n")
        append("3: a loose or obvious overlap.\n")
        append("2: they only share a vague theme (like \"context matters\", \"people have feelings\", \"things change\").\n")
        append("1: no real link, or either side is not a real idea: a description of a scene, small talk, play, ")
        append("a story's events, a passing like, a question, or words that don't back the idea. ")
        append("Also 1 when they only share a word that means different things.\n\n")
        append("Answer in one line: the score, a bar, then the shared idea in plain words, 3 to 12 words, ")
        append("that would fit both. For example:\n4 | small steady inputs beat rare big ones")
    }

    /** The checker's score and the shared idea it named, or null if the reply can't be read. */
    fun parseJudge(reply: String): Pair<Int, String>? {
        for (raw in reply.lines()) {
            val m = Regex("""^\s*\**\s*(?:score\s*[:=]?\s*)?([1-5])\s*(?:/\s*5)?\s*\**\s*[|:\-]\s*(.*)$""", RegexOption.IGNORE_CASE)
                .find(raw) ?: continue
            val idea = m.groupValues[2].trim().trim('"', '*', '“', '”', '.').trim()
            return m.groupValues[1].toInt() to idea
        }
        // A bare score on its own line, with the idea left out.
        val bare = reply.lines().firstNotNullOfOrNull { Regex("""^\s*\**\s*([1-5])\s*\**\s*$""").find(it) } ?: return null
        return bare.groupValues[1].toInt() to ""
    }

    /** For each vector in [a], how close the nearest one in [b] is, on average. */
    fun soft(a: List<FloatArray>, b: List<FloatArray>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var sum = 0f
        for (x in a) {
            var best = -1f
            for (y in b) best = maxOf(best, dot(x, y))
            sum += best
        }
        return sum / a.size
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until min(a.size, b.size)) s += a[i] * b[i]
        return s
    }

    private fun centre(vs: List<FloatArray>): FloatArray? {
        if (vs.isEmpty()) return null
        val c = FloatArray(vs[0].size)
        for (v in vs) for (i in c.indices) c[i] += v[i]
        var n = 0.0
        for (x in c) n += x * x
        if (n <= 0.0) return c
        val inv = (1.0 / kotlin.math.sqrt(n)).toFloat()
        for (i in c.indices) c[i] *= inv
        return c
    }

    // ------------------------------------------------------------------ helpers

    fun wordCount(t: String): Int = t.split(Regex("""\s+""")).count { it.isNotBlank() }

    /** Lower case letters and digits only, single spaces: for checking that a quote is in a text. */
    fun squash(t: String): String = t.lowercase()
        .replace('’', '\'').replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
}
