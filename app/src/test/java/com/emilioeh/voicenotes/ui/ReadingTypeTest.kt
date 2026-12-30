package com.emilioeh.voicenotes.ui

import com.emilioeh.voicenotes.data.ReadFont
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.data.TimeLeft
import com.emilioeh.voicenotes.listen.ListenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingTypeTest {
    /** [chapters] sentences of [words] words each, a chapter starting at each number. */
    private fun piece(n: Int, words: Int, vararg chapters: Int): Pair<ListenState, IntArray> =
        ListenState(sentences = List(n) { "word" }, starts = List(n) { it in chapters }) to IntArray(n + 1) { it * words }

    @Test fun timeToTheNextChapter() {
        val (p, cum) = piece(100, 24, 10, 50)
        fun at(s: Int, w: TimeLeft = TimeLeft.CHAPTER, book: Boolean = true) = timeLeft(p, cum, s, w, book)
        assertEquals("4 min left in chapter", at(10))
        assertEquals("1 min left in chapter", at(42))
        assertEquals("Under 1 min left in chapter", at(49))
        assertEquals("5 min left in chapter", at(50))
        assertEquals("the front pages count to the first chapter", "1 min left in chapter", at(0))
        assertEquals("9 min left in book", at(10, TimeLeft.WHOLE))
        assertEquals("9 min left", at(10, TimeLeft.WHOLE, book = false))
        assertNull(at(10, TimeLeft.HIDDEN))
        assertEquals("a place past the end", "Under 1 min left in chapter", at(400))
    }

    @Test fun longOnesInHours() {
        val (p, cum) = piece(1000, 24, 0)
        assertEquals("1 h 40 min left in chapter", timeLeft(p, cum, 0, TimeLeft.CHAPTER, true))
    }

    @Test fun withoutChapters() {
        val (p, cum) = piece(100, 24)
        assertEquals("10 min left", timeLeft(p, cum, 0, TimeLeft.CHAPTER, false))
        assertEquals(TimeLeft.HIDDEN, TimeLeft.CHAPTER.next(chapters = false))
        assertEquals(listOf(TimeLeft.WHOLE, TimeLeft.HIDDEN, TimeLeft.CHAPTER), listOf(TimeLeft.CHAPTER, TimeLeft.WHOLE, TimeLeft.HIDDEN).map { it.next(chapters = true) })
    }

    @Test fun nothingWhileTheWordsAreCounted() = assertNull(timeLeft(piece(5, 9).first, IntArray(3), 0, TimeLeft.WHOLE, true))

    /** What everyone has now is what they had before there was a choice. */
    @Test fun theUsualSizeIsAsBefore() {
        val t = ReadingType(Settings.READ_SIZE, ReadFont.USUAL)
        assertEquals(19, t.size)
        assertEquals(31, t.line)
        assertEquals(14f, t.gap.value)
        assertEquals(listOf(24, 28, 31, 36, 41, 47), Settings.READ_SIZES.map { t.copy(size = it).line })
    }

    /** A way back after a real jump, always to where it started, and none for a small step or once they're back. */
    @Test fun theWayBack() {
        val cum = IntArray(1001) { it * 10 }
        assertEquals(100, wayBackTo(null, 100, 400, cum))
        assertEquals("backwards too", 400, wayBackTo(null, 400, 100, cum))
        assertNull("a few lines on", wayBackTo(null, 100, 106, cum))
        assertEquals("one jump after another", 100, wayBackTo(100, 400, 700, cum))
        assertNull("moved back by hand", wayBackTo(100, 400, 103, cum))
        assertNull("nothing open", wayBackTo(null, 0, 5, IntArray(0)))
    }
}
