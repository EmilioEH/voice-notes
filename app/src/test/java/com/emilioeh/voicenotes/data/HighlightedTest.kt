package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Highlights as key points, without any model: what's sent, what comes back, and that they go in first. */
class HighlightedTest {
    private val blocks = listOf(
        Block("The baker's rule", heading = true),
        Block("Ines never hurried the dough. She let it rise overnight, because heat makes it fast but takes the flavor. Her neighbors thought she was slow."),
        Block("They came back every morning all the same."),
    )

    private fun mark(id: String, block: Int, words: String, note: String? = null, recording: String? = null): Moment {
        val at = blocks[block].text.indexOf(words)
        return Moment(id, 0, words, 1L, recording, Span(block, at, block, at + words.length), note)
    }

    private fun read(vararg m: Moment) = Read("r", "", "Bread", "", 1L, blocks, moments = m.toList())
    private val rise = "She let it rise overnight, because heat makes it fast but takes the flavor."

    @Test fun aHighlightGoesInWithWhatsAroundItAndTheNote() {
        val l = Highlighted.of(read(mark("a", 1, rise, "Same with hiring", "rec1"))) { if (it == "rec1") "Waiting is part of the work." else null }.single()
        assertEquals(1, l.block)
        assertEquals("Ines never hurried the dough.", l.before)
        assertEquals("Her neighbors thought she was slow.", l.after)
        assertEquals("Same with hiring Waiting is part of the work.", l.note)
        val p = Highlighted.prompt(listOf(l))
        for (t in listOf(l.text, l.before, l.after, l.note)) assertTrue(t, t in p)
        // A whole paragraph has the ones next to it around it.
        val whole = Highlighted.of(read(mark("b", 2, blocks[2].text))) { null }.single()
        assertTrue(whole.before.endsWith("thought she was slow."))
        assertEquals("", whole.after)
    }

    @Test fun onlyAChangeMakesItNew() {
        fun id(m: Moment) = Highlighted.of(read(m)) { null }.single().id
        val a = id(mark("a", 1, rise))
        assertEquals(a, id(mark("other", 1, rise)))
        assertNotEquals(a, id(mark("a", 1, rise, "a thought")))
        assertNotEquals(a, id(mark("a", 1, "$rise Her neighbors")))
    }

    @Test fun aWordOrTwoCountsOnlyWithANote() {
        assertTrue(Highlighted.of(read(mark("a", 1, "Ines never"))) { null }.isEmpty())
        assertEquals(1, Highlighted.of(read(mark("a", 1, "Ines never", "Good name"))) { null }.size)
    }

    @Test fun readsTheAnswer() {
        val lines = Highlighted.of(read(mark("a", 1, "Ines never hurried the dough."), mark("b", 1, rise), mark("c", 2, blocks[2].text))) { null }
        val got = Highlighted.parse("Here you go:\n**1** | NONE\n2. Dough that rises slowly keeps the flavor that heat takes away\n2 | A second answer that isn't used.", lines)
        assertEquals(listOf(lines[0].text, "Dough that rises slowly keeps the flavor that heat takes away.", blocks[2].text), got)
        // Nothing that can be read: their own words stay, so nothing is lost and nothing is asked forever.
        assertEquals(lines.map { it.text }, Highlighted.parse("", lines))
    }

    @Test fun knowsWhatIsStillHighlighted() {
        val l = Highlighted.of(read(mark("a", 1, rise))) { null }.single()
        val p = Highlighted.point("read:r", l, "Slow dough tastes better.")
        assertTrue(p.mine)
        assertTrue(Highlighted.holds(listOf(rise), p))
        assertTrue("made longer", Highlighted.holds(listOf(blocks[1].text), p))
        assertTrue("made shorter", Highlighted.holds(listOf("She let it rise overnight"), p))
        assertFalse("taken away", Highlighted.holds(listOf(blocks[2].text), p))
        // What the model found by itself counts as highlighted only when all of it is.
        assertTrue(Highlighted.holds(listOf(rise), Links.Point("read:r", "x", "heat makes it fast")))
        assertFalse(Highlighted.holds(listOf("heat makes it"), Links.Point("read:r", "x", "because heat makes it fast")))
    }

    // ---- first in line

    private fun link(a: String, b: String, score: Float, mine: Boolean = false, n: Int = 0) =
        Links.Link(Links.Point("read:$a", "idea $n of $a", mine = mine), Links.Point("rec:$b", "idea $n of $b"), "s", "", score)

    @Test fun aHighlightGoesAheadUnlessTheOtherFitsClearlyBetter() {
        val v = mapOf("x" to floatArrayOf(1f, 0f, 0f), "y" to floatArrayOf(0.5f, 0.866f, 0f), "z" to floatArrayOf(0.45f, 0.893f, 0f))
        fun t(src: String, tag: String, mine: Boolean = false) = Links.Tagged(Links.Point(src, "$tag in $src", mine = mine), Links.Tags(emptyList(), listOf(tag)))
        fun best(mine: String, other: String) =
            Links.match(listOf(t("rec:1", "x"), t("read:1", mine, true), t("read:1", other)), { v[it] }, { null }).first().let { listOf(it.a, it.b).first { p -> p.source == "read:1" } }
        assertTrue("about as good", best(mine = "z", other = "y").mine)
        assertFalse("much better", best(mine = "z", other = "x").mine)
    }

    @Test fun aRecordingAboutAHighlightIsNotAnInsight() {
        val same = { _: String -> floatArrayOf(1f, 0f) }
        val points = listOf("read:1", "rec:about it", "rec:other").map { Links.Tagged(Links.Point(it, "p of $it", mine = it == "read:1"), Links.Tags(emptyList(), listOf(it))) }
        val got = Links.match(points, same, { null }, { a, b -> setOf(a, b) == setOf("read:1", "rec:about it") })
        assertEquals(2, got.size)
        assertTrue(got.none { setOf(it.a.source, it.b.source) == setOf("read:1", "rec:about it") })
    }

    @Test fun oneWeakHighlightDoesntHideTheOthers() {
        val sent = Links.toJudge((0 until 5).map { link("book", "talk", 0.9f - it / 10f, mine = true, n = it) })
        assertEquals(Links.JUDGE_MINE_PER_PAIR, sent.size)
        assertEquals(1, Links.toJudge((0 until 5).map { link("book", "talk", 0.9f - it / 10f, n = it) }).size)
        // Shown is still one for the two items.
        assertEquals(1, Links.pick(sent).size)
    }
}
