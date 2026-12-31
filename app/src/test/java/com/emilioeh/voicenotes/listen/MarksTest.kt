package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {
    private val blocks = listOf(
        Block("The harbor", heading = true),
        Block("The 3 boats came in late. Nobody spoke. Then everyone spoke at once."),
        Block("“It runs slow,” she said. The lamps were lit."),
    )
    private val said = listOf("The harbor.", "The three boats came in late.", "Nobody spoke.", "Then everyone spoke at once.", "“It runs slow,” she said.", "The lamps were lit.")
    private val from = listOf(0, 1, 1, 1, 2, 2)
    private fun line(i: Int) = Marks.sentence(blocks, said, from, i)!!
    private fun words(s: Span) = Marks.text(blocks, s)
    private fun mark(id: String, s: Span, note: String? = null, rec: String? = null) = Moment(id, Marks.sentenceOf(blocks, said, from, s), words(s), 1, rec, s, note)

    @Test fun aSentenceIsTheWordsAsWritten() {
        assertEquals("The harbor", words(line(0)))
        assertEquals("The 3 boats came in late.", words(line(1)))
        assertEquals("Nobody spoke.", words(line(2)))
        assertEquals("Then everyone spoke at once.", words(line(3)))
        for (i in said.indices) assertEquals(i, Marks.sentenceOf(blocks, said, from, line(i)))
        assertNull(Marks.sentence(blocks, said, from, 9))
    }

    @Test fun draggingGoesWordByWord_andTheEndsNeverCross() {
        val s = line(2)
        val text = blocks[1].text
        assertEquals("late. Nobody spoke.", words(Marks.drag(blocks, s, true, 1, text.indexOf("late") + 2)))
        assertEquals("Nobody spoke. Then everyone", words(Marks.drag(blocks, s, false, 1, text.indexOf("everyone") + 1)))
        // Into the next paragraph.
        assertEquals("Nobody spoke. Then everyone spoke at once.\n“It runs", words(Marks.drag(blocks, s, false, 2, 5)))
        assertEquals("harbor\nThe 3 boats came in late. Nobody spoke.", words(Marks.drag(blocks, s, true, 0, 6)))
        // Past the other end, one word stays.
        assertEquals("spoke.", words(Marks.drag(blocks, s, true, 1, text.length)))
        assertEquals("Nobody", words(Marks.drag(blocks, s, false, 1, 0)))
        // On a space it takes the word ahead for the start and the one before for the end.
        assertEquals("spoke.", words(Marks.drag(blocks, s, true, 1, text.indexOf(" spoke. Then"))))
        assertEquals("Nobody", words(Marks.drag(blocks, s, false, 1, text.indexOf(" spoke. Then"))))
    }

    @Test fun highlightsThatMeetBecomeOne_withEveryNote() {
        val a = mark("a", line(1), note = "First thought", rec = "r1")
        val b = mark("b", line(3), note = "Second thought", rec = "r2")
        val (apart, _) = Marks.put(listOf(a), b, blocks)
        assertEquals(2, apart.size)
        val long = mark("c", line(1).with(line(3)).copy(start = 6, end = 45))
        val (all, one) = Marks.put(apart, long, blocks) { Marks.sentenceOf(blocks, said, from, it) }
        assertEquals(listOf(one), all)
        assertEquals("The 3 boats came in late. Nobody spoke. Then everyone spoke at once.", one.text)
        assertEquals("First thought\n\nSecond thought", one.note)
        assertEquals(listOf("r1", "r2"), one.recordings)
        assertEquals(1, one.sentence)
        // Next to each other isn't meeting.
        assertFalse(line(1).touches(line(2)))
        assertEquals(2, Marks.put(listOf(a), mark("d", line(2)), blocks).first.size)
        // Changing one doesn't merge it with itself.
        assertEquals(1, Marks.put(listOf(a), a.copy(span = line(1).with(line(2))), blocks).first.size)
    }

    @Test fun anOldMarkIsItsParagraph() {
        val old = Moment("m1", 4, blocks[2].text, 5, "rec1")
        assertEquals(Span(2, 0, 2, blocks[2].text.length), Marks.spanOf(old, blocks))
        assertEquals(listOf("rec1"), old.recordings)
        assertNull(Marks.spanOf(old.copy(text = "Not in it"), blocks))
    }

    @Test fun thePlayerShowsThemInTheWordsItSays() {
        fun shown(s: Span) = Marks.said(listOf(Kept(mark("x", s), s)), blocks, said, from).toSortedMap().map { (i, r) -> i to r.joinToString { said[i].substring(it) } }
        assertEquals(listOf(1 to "The three boats came in late."), shown(line(1)))
        assertEquals(listOf(1 to "three boats"), shown(Span(1, 4, 1, 11)))
        assertEquals(listOf(1 to "late.", 2 to "Nobody"), shown(Span(1, blocks[1].text.indexOf("late"), 1, blocks[1].text.indexOf(" spoke. Then"))))
        assertEquals(listOf(3 to "Then everyone spoke at once.", 4 to "“It runs"), shown(line(3).with(Span(2, 0, 2, 8))))
    }

    /** One written word can be several said ones. */
    @Test fun wordsThatAreSaidLonger() {
        val w = "It cost $5 in 1984, she thought."
        val s = "It cost five dollars in nineteen eighty four, she thought."
        fun of(a: String, z: String = a) = Marks.spoken(w, s, w.indexOf(a), w.indexOf(z) + z.length)!!.let { s.substring(it) }
        assertEquals("It cost", of("It", "cost"))
        assertEquals("she thought.", of("she", "thought."))
        assertEquals(s, of("It", "thought."))
        assertTrue(of("1984,").contains("eighty"))
    }
}
