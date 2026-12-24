package com.emilioeh.voicenotes.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepWordsTest {
    private val ms = 1_000_000L

    @Test fun aNewWordWipesInGrayThenFillsOnceSettled() {
        val s = SweepWords()
        s.update(listOf("test"), 0, animate = true)
        s.frame(0)
        val w = s.words[0]
        val (r1, p1) = s.progress(w, 60 * ms)
        assertTrue(r1 in 0.1f..0.95f); assertEquals(0f, p1, 0f)
        assertTrue(s.frame(400 * ms) == false) // wiped in, waiting to settle: nothing moves
        s.update(listOf("test", "to"), 1, animate = true)
        s.frame(600 * ms)
        val (r2, p2) = s.progress(w, 700 * ms)
        assertEquals(1f, r2, 0f); assertTrue(p2 in 0.1f..0.95f)
        s.frame(2_000 * ms)
        assertTrue(w.done)
    }

    @Test fun updatesDoNotRestartAWordAlreadyMoving() {
        val s = SweepWords()
        s.update(listOf("furniture"), 0, animate = true)
        s.frame(0)
        val before = s.progress(s.words[0], 100 * ms).first
        s.update(listOf("furniture", "by"), 1, animate = true)
        s.frame(100 * ms)
        assertEquals(before, s.progress(s.words[0], 100 * ms).first, 0.001f)
    }

    @Test fun aGrowingWordKeepsWhatIsShown() {
        val s = SweepWords()
        s.update(listOf("finish"), 0, animate = true)
        s.frame(0); s.frame(1_000 * ms)
        assertTrue(s.words[0].done)
        s.update(listOf("finished"), 0, animate = true)
        s.frame(1_100 * ms)
        val r = s.progress(s.words[0], 1_100 * ms).first
        assertEquals(0.75f, r, 0.01f) // never drops below what was there
        s.frame(1_400 * ms)
        assertEquals(1f, s.progress(s.words[0], 1_400 * ms).first, 0f)
    }

    @Test fun wordsArrivingTogetherGoLeftToRight() {
        val s = SweepWords()
        s.update(listOf("big", "box"), 2, animate = true)
        s.frame(0)
        assertTrue(s.words[1].appear > s.words[0].appear)
    }

    @Test fun withoutAnimationEverythingIsThereAtOnce() {
        val s = SweepWords()
        s.update(listOf("a", "b"), 1, animate = false)
        assertFalse(s.frame(0))
        assertTrue(s.words.all { it.done })
    }

    @Test fun spans() {
        assertEquals(listOf(0..3, 5..6), wordSpans("Okay so"))
    }
}
