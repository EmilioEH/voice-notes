package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTest {
    private fun heads(s: String) = s.map { it == 'H' }

    @Test fun aChapterEndsAtTheNextHeading() {
        val book = heads("HH...H...H..")
        assertEquals(5, SleepRules.chapterEnd(book, 0)) // "Chapter 1" and its title are one start
        assertEquals(5, SleepRules.chapterEnd(book, 3))
        assertEquals(9, SleepRules.chapterEnd(book, 5))
        assertEquals("the last one ends with the book", 12, SleepRules.chapterEnd(book, 10))
        assertEquals("no headings", 4, SleepRules.chapterEnd(heads("...."), 1))
        assertEquals("nothing there", 0, SleepRules.chapterEnd(emptyList(), 0))
    }

    @Test fun minutesFadeToNothing() {
        assertEquals(1f, SleepRules.volume(15, 10 * 60_000L), 0f)
        assertEquals(1f, SleepRules.volume(15, SleepRules.FADE_MS), 0f)
        assertEquals(0f, SleepRules.volume(15, 0), 0f)
        val steps = (30 downTo 0).map { SleepRules.volume(15, it * 1000L) }
        assertTrue("only ever softer", steps.zipWithNext().all { (a, b) -> b < a })
    }

    @Test fun aChapterStaysLoudEnoughToHearItsEnd() {
        assertEquals(1f, SleepRules.volume(null, 60_000), 0f)
        assertTrue(SleepRules.volume(null, 0) in 0.2f..0.5f)
    }
}
