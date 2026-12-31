package com.emilioeh.voicenotes.listen

/**
 * Cuts text into pages of whole lines, the way a printed book does: a title keeps at least two lines of what it's
 * about with it, and a paragraph that runs on to the next page leaves two lines on each side where it can. No
 * Android parts, so it runs in plain unit tests.
 */
object Paging {
    /** A paragraph as it was laid out: how far down each line starts, and at the end where the last one stops. */
    class Para(val block: Int, val tops: FloatArray, val before: Float = 0f, val after: Float = 0f, val title: Boolean = false) {
        val lines: Int get() = tops.size - 1
        val height: Float get() = tops.last() - tops.first()
    }

    /** Lines [from] up to (not including) [to] of paragraph [block], [y] down the page. */
    data class Piece(val block: Int, val from: Int, val to: Int, val y: Float, val height: Float)

    /** The pages [paras] fill, each [height] tall. The first [taken] of the first one is used by something else. */
    fun cut(paras: List<Para>, height: Float, taken: Float = 0f): List<List<Piece>> {
        val pages = mutableListOf(mutableListOf<Piece>())
        var y = taken
        fun top() = pages.last().isEmpty() && (pages.size > 1 || taken == 0f)
        fun turn() { pages += mutableListOf<Piece>(); y = 0f }

        /** The room paragraph [i] wants before it's worth starting: two lines, or a title with what follows it. */
        fun wants(i: Int): Float {
            var sum = 0f
            var k = i
            while (true) {
                val p = paras[k]
                val next = paras.getOrNull(k + 1)
                if (!p.title || next == null) return sum + p.tops[minOf(if (p.lines == 3) 3 else 2, p.lines)] - p.tops[0]
                sum += p.height + p.after + next.before
                k++
            }
        }
        paras.forEachIndexed { i, p ->
            if (p.lines <= 0) return@forEachIndexed
            var from = 0
            if (!top() && y + p.before + wants(i) > height && wants(i) <= height) turn()
            while (from < p.lines) {
                val lead = if (from == 0 && !top()) p.before else 0f
                val room = height - y - lead + 0.5f
                var take = 0
                while (from + take < p.lines && p.tops[from + take + 1] - p.tops[from] <= room) take++
                // One line alone on the next page takes another with it.
                if (from + take == p.lines - 1 && take > 1 && (from > 0 || take > 2)) take--
                if (take == 0) {
                    if (!top()) { turn(); continue }
                    // Taller than a whole page: it goes there as it is.
                    take = 1
                }
                val high = p.tops[from + take] - p.tops[from]
                pages.last() += Piece(p.block, from, from + take, y + lead, high)
                y += lead + high
                from += take
                if (from < p.lines) turn()
            }
            y += p.after
        }
        return pages
    }
}
