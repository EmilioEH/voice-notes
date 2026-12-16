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
    const val NAME_LIFT = 0.20f
    /** Folders shown first when picking a folder by hand. */
    const val BEST_FITS = 0.48f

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
        f.name != null -> nameScore(c, f.name) + NAME_LIFT
        else -> null
    }

    /** Every folder with its score, best first. */
    fun rank(c: Vectors, folders: List<FolderSide>): List<Pair<String, Float>> =
        folders.mapNotNull { f -> folderScore(c, f)?.let { f.id to it } }.sortedByDescending { it.second }

    /** The folder to suggest from a [rank]ing, or null when none is a clear fit. */
    fun pick(ranked: List<Pair<String, Float>>, skip: Set<String> = emptySet()): Pair<String, Float>? {
        val top = ranked.firstOrNull() ?: return null
        if (top.first in skip || top.second < CUT) return null
        val second = ranked.getOrNull(1)?.second ?: -1f
        return if (top.second - second >= MARGIN) top else null
    }
}
