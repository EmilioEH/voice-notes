package com.emilioeh.voicenotes.data

import kotlin.math.ceil
import kotlin.math.min

/**
 * Connections: key points from different recordings and readings that share an idea underneath
 * while being about different things on the surface.
 *
 * The steps (plain Kotlin here, so it can be tested off the phone):
 * 1. Key points per item: a recording's notes already list them, each with the moment it was said.
 *    A reading's are pulled out by the language model, each with a quote checked against the text.
 * 2. Tags per point, from the language model: concrete ones (what it's about) and abstract ones (the
 *    pattern underneath, in words that could fit another field).
 * 3. Matching in code: two points link when their abstract tags mean the same thing while their
 *    concrete tags don't.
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
    ) {
        val key: String get() = source + "|" + text
    }

    data class Tags(val concrete: List<String>, val abstract: List<String>) {
        val all: List<String> get() = concrete + abstract
        val isEmpty: Boolean get() = abstract.isEmpty()
    }

    data class Tagged(val point: Point, val tags: Tags)

    /** Two points that share an idea. [shared] is the abstract tag that matched best, from [a]. */
    data class Link(val a: Point, val b: Point, val shared: String, val sharedB: String, val score: Float)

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
        append("The idea is one plain sentence of 25 words or fewer that makes sense on its own. ")
        append("The quote is a short phrase of 5 to 20 words copied word for word from the passage that backs the idea. ")
        append("If the passage has no real idea (a list of links, thanks, a table of contents, references), write NONE.")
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
        append("Abstract tags name the general pattern, principle or tension underneath, in plain words that could just as ")
        append("well describe something in a completely different field, 2 to 5 words each ")
        append("(like \"small habits add up\", \"feedback comes too late\", \"trust is built slowly\"). ")
        append("Never repeat a concrete word in an abstract tag.\n")
        append("Give 2 concrete and 3 abstract tags per idea.\n\nIdeas:\n")
        points.forEachIndexed { i, p -> append(i + 1).append(". ").append(p.replace('\n', ' ').trim()).append('\n') }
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
            out[n - 1] = Tags(concrete.take(4), abstract.filterNot { it in concrete }.take(5))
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

    /**
     * Pairs of points from different items (and different folders, when both are filed) whose abstract
     * tags match while their concrete tags differ, best first.
     *
     * [vectorOf] gives a length-1 meaning vector for a tag (or null). [folderOf] gives an item's folder.
     */
    fun match(
        points: List<Tagged>,
        vectorOf: (String) -> FloatArray?,
        folderOf: (String) -> String?,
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
            x.t.point.source != y.t.point.source && (x.folder == null || y.folder == null || x.folder != y.folder)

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
            scored += Link(x.t.point, y.t.point, bestA, bestB, score)
        }
        return pick(scored)
    }

    /**
     * The best links: the top 30% (at least a few, at most [MAX_LINKS]), each point in at most [PER_POINT]
     * links and each pair of items linked once.
     */
    fun pick(scored: List<Link>): List<Link> {
        if (scored.isEmpty()) return emptyList()
        val sorted = scored.sortedByDescending { it.score }
        val want = min(MAX_LINKS, maxOf(min(sorted.size, 5), ceil(sorted.size * 0.3).toInt()))
        val uses = HashMap<String, Int>()
        val itemPairs = HashSet<String>()
        val out = ArrayList<Link>()
        for (l in sorted) {
            if (out.size >= want) break
            val ip = listOf(l.a.source, l.b.source).sorted().joinToString("~")
            if (ip in itemPairs) continue
            if ((uses[l.a.key] ?: 0) >= PER_POINT || (uses[l.b.key] ?: 0) >= PER_POINT) continue
            itemPairs += ip
            uses[l.a.key] = (uses[l.a.key] ?: 0) + 1
            uses[l.b.key] = (uses[l.b.key] ?: 0) + 1
            out += l
        }
        return out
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
