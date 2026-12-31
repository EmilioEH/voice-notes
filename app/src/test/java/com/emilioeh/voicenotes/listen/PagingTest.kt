package com.emilioeh.voicenotes.listen

import com.emilioeh.voicenotes.listen.Paging.Para
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Text cut into pages: every line once, in order, none cut off, and no line or title left on its own. */
class PagingTest {
    private fun para(block: Int, lines: Int, high: Float = 10f, title: Boolean = false, before: Float = 0f, after: Float = 4f) =
        Para(block, FloatArray(lines + 1) { it * high }, before, after, title)

    @Test fun everyLineOnceAndWhole() {
        val r = Random(7)
        repeat(400) { round ->
            val high = 80f + r.nextInt(300)
            val paras = List(1 + r.nextInt(60)) { b ->
                if (b % 2 == 0 && r.nextInt(3) == 0) para(b, 1 + r.nextInt(2), 14f, title = true, before = 12f) else para(b, 1 + r.nextInt(20))
            }
            val taken = if (r.nextBoolean()) 0f else r.nextInt(50).toFloat()
            val pages = Paging.cut(paras, high, taken)
            val lines = pages.flatten().flatMap { p -> (p.from until p.to).map { p.block to it } }
            assertEquals("round $round", paras.flatMap { p -> (0 until p.lines).map { p.block to it } }, lines)
            pages.forEachIndexed { n, page ->
                var y = if (n == 0) taken else 0f
                for (p in page) {
                    assertTrue("round $round page $n overlaps", p.y >= y - 0.01f)
                    y = p.y + p.height
                }
                assertTrue("round $round page $n runs over: $y of $high", y <= high + 0.6f)
                if (n > 0) assertEquals("round $round page $n starts at the top", 0f, page.first().y)
                // Only the first can be empty, when what's above the text fills it.
                assertTrue("round $round page $n is empty", page.isNotEmpty() || n == 0 && taken > 0f)
                val last = page.lastOrNull() ?: return@forEachIndexed
                if (n < pages.size - 1) assertTrue("round $round: a title ends page $n", !paras[last.block].title || last.block == paras.size - 1)
            }
            for (p in paras.filter { !it.title && it.lines >= 4 }) {
                val parts = pages.flatten().filter { it.block == p.block }
                assertTrue("round $round: one line alone of ${p.lines}: $parts", parts.size == 1 || parts.all { it.to - it.from >= 2 })
            }
        }
    }

    @Test fun aTitleGoesWithItsText() {
        val pages = Paging.cut(listOf(para(0, 8), para(1, 1, title = true, before = 6f), para(2, 5)), 110f)
        assertEquals(listOf(listOf(0), listOf(1, 2)), pages.map { p -> p.map { it.block } })
        assertEquals("no room above it at the top of a page", 0f, pages[1][0].y)
    }

    @Test fun aLongFirstPart() {
        // What's above the text fills the first page: the text starts on the next.
        assertEquals(listOf(0, 1), Paging.cut(listOf(para(0, 4)), 100f, 95f).map { it.size })
        assertEquals(1, Paging.cut(emptyList(), 100f).size)
        // A line taller than the page still shows.
        assertEquals(2, Paging.cut(listOf(para(0, 2, 150f)), 100f).size)
    }
}
