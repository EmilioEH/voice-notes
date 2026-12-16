package com.emilioeh.voicenotes.data

/** Passage vectors of one item, row by row, each of unit length. */
class Vectors(val rows: Int, val dim: Int, val v: FloatArray) {
    init { require(v.size == rows * dim) { "Expected ${rows * dim} values, got ${v.size}" } }

    /** Up to [n] rows spread evenly through the item, so a long book is judged by more than its opening. */
    fun spread(n: Int): Vectors {
        if (rows <= n) return this
        val out = FloatArray(n * dim)
        for (i in 0 until n) {
            val r = (i.toLong() * rows / n).toInt()
            System.arraycopy(v, r * dim, out, i * dim, dim)
        }
        return Vectors(n, dim, out)
    }

    companion object {
        fun of(rows: List<FloatArray>): Vectors? {
            val dim = rows.firstOrNull()?.size ?: return null
            val out = FloatArray(rows.size * dim)
            rows.forEachIndexed { i, r -> r.copyInto(out, i * dim) }
            return Vectors(rows.size, dim, out)
        }
    }
}

/** One folder as the matcher sees it: the items directly in it and the meaning of its name. */
class FolderSide(val id: String, val members: List<Vectors>, val name: FloatArray?)

/**
 * Picks the folder a new item fits. No Android parts, so it runs in plain unit tests.
 *
 * For each item already in a folder: how much of the new item finds a close passage in it (for every
 * sampled passage of the new item, the best match in that item, averaged). A folder scores as its
 * closest item. A folder with nothing in it yet is judged by its name.
 * Cut-offs come from .github/bench/folder_eval.py (Wikipedia articles sorted by subject, Dec 16):
 * the right folder came out on top for every item whose folder had something in it (30 of 30); items
 * that fit no folder scored at most 0.56 and none cleared both the cut and the margin (29 of 34 right ones did).
 */
object FolderMatch {
    /** Passages of a new item that are compared. */
    const val SAMPLE = 8
    /** Passages of each item in a folder that are compared (a whole book would be slow). */
    const val MEMBER_SAMPLE = 64

    /** A folder needs at least this score to be suggested. */
    const val CUT = 0.50f
    /** And must beat the next folder by this much, so a near tie suggests nothing. */
    const val MARGIN = 0.02f
    /** Name scores are lower than item scores; this puts an empty folder's name on the same scale. */
    const val NAME_LIFT = 0.33f
    /** Folders shown first when picking a folder by hand. */
    const val BEST_FITS = 0.48f
    /**
     * With only one folder to choose from there's no runner-up to beat, so the bar is higher. Round 2 of
     * the folder check: against a lone folder, 20 of 30 items that belong are shown at 0.57 and 3 of 370
     * that don't (0.50 let 13 through).
     */
    const val CUT_ALONE = 0.58f
    /**
     * An empty folder's name must match at least this well on its own. Items about travel scored 0.26 to
     * 0.34 against "Travel", every other item at most 0.234; vague names like "Test" reach 0.31, so they
     * are never matched by name at all (see [vagueName]). [NAME_LIFT] maps this onto [CUT_ALONE].
     */
    const val NAME_MIN = 0.25f
    /**
     * Two items on Home this alike (both ways) can share a new folder. In the check, 5 of 2,868 pairs of
     * articles on different subjects reached it, and 31 of 188 pairs on the same subject.
     */
    const val GROUP_CUT = 0.54f
    /** Largest group offered as one new folder. */
    const val GROUP_MAX = 12

    /** Folder names that say nothing about a subject, so an empty one is never matched by its name. */
    private val VAGUE = setOf(
        "test", "tests", "testing", "misc", "miscellaneous", "stuff", "things", "new folder", "folder", "other",
        "others", "inbox", "random", "temp", "tmp", "untitled", "general", "notes", "unsorted", "to sort", "sort",
        "later", "new", "todo", "to do", "archive", "old", "saved", "my folder", "folder 1", "a", "x",
    )

    fun vagueName(name: String): Boolean {
        val n = name.trim().lowercase().trimEnd('.', '!')
        return n.isEmpty() || n in VAGUE || n.removeSuffix("s") in VAGUE || n.any { it.isDigit() } && n.filter { it.isLetter() } in VAGUE
    }

    fun memberScore(c: Vectors, m: Vectors): Float {
        if (c.dim != m.dim || c.rows == 0 || m.rows == 0) return 0f
        val d = c.dim
        var sum = 0f
        for (i in 0 until c.rows) {
            var best = -1f
            val ci = i * d
            for (j in 0 until m.rows) {
                var dot = 0f
                val mj = j * d
                for (k in 0 until d) dot += c.v[ci + k] * m.v[mj + k]
                if (dot > best) best = dot
            }
            sum += best
        }
        return sum / c.rows
    }

    /** The mean of the three passages of [c] closest to the folder's name. */
    fun nameScore(c: Vectors, name: FloatArray): Float {
        if (c.dim != name.size || c.rows == 0) return 0f
        val dots = FloatArray(c.rows) { i ->
            var dot = 0f
            for (k in 0 until c.dim) dot += c.v[i * c.dim + k] * name[k]
            dot
        }
        dots.sortDescending()
        val n = minOf(3, dots.size)
        return dots.take(n).sum() / n
    }

    fun folderScore(c: Vectors, f: FolderSide): Float? = when {
        f.members.isNotEmpty() -> f.members.maxOf { memberScore(c, it) }
        f.name != null -> nameScore(c, f.name).takeIf { it >= NAME_MIN }?.plus(NAME_LIFT)
        else -> null
    }

    /** Every folder with its score, best first. */
    fun rank(c: Vectors, folders: List<FolderSide>): List<Pair<String, Float>> =
        folders.mapNotNull { f -> folderScore(c, f)?.let { f.id to it } }.sortedByDescending { it.second }

    /**
     * The folder to suggest from a [rank]ing, or null when none is a clear fit. [folders] is how many
     * folders there are to choose from; with one, there's no runner-up, so [CUT_ALONE] applies.
     */
    fun pick(ranked: List<Pair<String, Float>>, skip: Set<String> = emptySet(), folders: Int = ranked.size): Pair<String, Float>? {
        val top = ranked.firstOrNull() ?: return null
        if (top.first in skip) return null
        val second = ranked.getOrNull(1)?.second
        val cut = if (second == null || folders <= 1) CUT_ALONE else CUT
        if (top.second < cut) return null
        return if (second == null || top.second - second >= MARGIN) top else null
    }

    /** How alike two items are, both ways. */
    fun pairScore(a: Vectors, b: Vectors): Float = (memberScore(a, b) + memberScore(b, a)) / 2

    /**
     * Items on Home that belong together in a new folder. [items] are the candidates with their
     * passages and how well each fits its best existing folder (0 when none fits). Two items are linked
     * when they're at least [GROUP_CUT] alike and more alike than either is to its folder; each group
     * is a set of linked items, and a member that's only loosely tied to the rest is dropped.
     * Biggest groups first; groups of one are left out.
     */
    fun groups(items: List<Triple<String, Vectors, Float>>): List<List<String>> {
        val n = items.size
        if (n < 2) return emptyList()
        val sim = Array(n) { FloatArray(n) }
        for (i in 0 until n) for (j in i + 1 until n) {
            val s = pairScore(items[i].second, items[j].second)
            sim[i][j] = s; sim[j][i] = s
        }
        fun linked(i: Int, j: Int) = sim[i][j] >= GROUP_CUT && sim[i][j] >= items[i].third + MARGIN && sim[i][j] >= items[j].third + MARGIN
        val seen = BooleanArray(n)
        val out = mutableListOf<List<Int>>()
        for (start in 0 until n) {
            if (seen[start]) continue
            val comp = mutableListOf<Int>()
            val stack = ArrayDeque(listOf(start)); seen[start] = true
            while (stack.isNotEmpty()) {
                val i = stack.removeLast(); comp += i
                for (j in 0 until n) if (!seen[j] && linked(i, j)) { seen[j] = true; stack.addLast(j) }
            }
            // Chains can pull in items that have little to do with most of the group: drop them.
            var group = comp.toMutableList()
            while (group.size > 2) {
                val avg = group.map { i -> i to group.filter { it != i }.map { sim[i][it] }.average().toFloat() }
                val worst = avg.minBy { it.second }
                if (worst.second >= GROUP_CUT - 0.04f) break
                group = group.filter { it != worst.first }.toMutableList()
            }
            if (group.size >= 2) out += group.sortedByDescending { i -> group.sumOf { sim[i][it].toDouble() } }.take(GROUP_MAX)
        }
        return out.sortedByDescending { it.size }.map { g -> g.map { items[it].first } }
    }

    /**
     * Which row of [item] is most like the [others] (for each row, its best match in each other item,
     * averaged): the passage to show as the reason the item belongs with them.
     */
    fun closestRow(item: Vectors, others: List<Vectors>, allowed: (Int) -> Boolean = { true }): Int {
        if (item.rows == 0 || others.isEmpty()) return 0
        val d = item.dim
        var best = -1
        var bestScore = -2f
        for (r in 0 until item.rows) {
            if (!allowed(r)) continue
            var sum = 0f
            for (o in others) {
                if (o.dim != d) continue
                var m = -1f
                for (j in 0 until o.rows) {
                    var dot = 0f
                    for (k in 0 until d) dot += item.v[r * d + k] * o.v[j * d + k]
                    if (dot > m) m = dot
                }
                sum += m
            }
            if (sum > bestScore) { bestScore = sum; best = r }
        }
        return if (best < 0) 0 else best
    }

    /** Only the rows that [keep] allows, or null when none are left. */
    fun rows(v: Vectors, keep: (Int) -> Boolean): Vectors? {
        val idx = (0 until v.rows).filter(keep)
        if (idx.isEmpty()) return null
        val out = FloatArray(idx.size * v.dim)
        idx.forEachIndexed { i, r -> System.arraycopy(v.v, r * v.dim, out, i * v.dim, v.dim) }
        return Vectors(idx.size, v.dim, out)
    }
}
