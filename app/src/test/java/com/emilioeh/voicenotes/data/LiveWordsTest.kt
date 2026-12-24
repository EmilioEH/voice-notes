package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveWordsTest {
    private fun words(text: String, start: Long = 0, step: Long = 300) =
        text.split(' ').mapIndexed { i, w -> (start + i * step) to w }

    @Test fun flagsWordsTheDraftHeardDifferently() {
        val final = words("Send the Hartley invoice to Dana by Friday.")
        val draft = words("send the hardly invoice to dana by friday")
        val u = LiveWords.unsure(final, draft)
        assertEquals(listOf("Hartley"), u.map { it.word })
        assertEquals(600L, u.single().atMs)
    }

    @Test fun smallWordsAndNumbersInWordsAreFine() {
        val final = words("We need 4 of them, a few at a time.")
        val draft = words("we need four of them the few at a time")
        assertTrue(LiveWords.unsure(final, draft).isEmpty())
    }

    @Test fun everydayWordsAreNeverUnderlined() {
        val final = words("And I really want to show you while it's running okay")
        val draft = words("an I realy wanna show ya well its running ok")
        assertTrue(LiveWords.unsure(final, draft).isEmpty())
    }

    @Test fun namesAndNumbersAreUnderlined() {
        val final = words("Then we call Dana at 4.")
        val draft = words("then we call donna at for")
        assertEquals(listOf("Dana", "4."), LiveWords.unsure(final, draft).map { it.word })
    }

    @Test fun noDraftMeansNothingToFlag() {
        assertTrue(LiveWords.unsure(words("Hello there everyone"), emptyList()).isEmpty())
    }

    @Test fun aLostDraftDoesNotUnderlineEverything() {
        val final = words("The quarterly numbers look strong across every region we track")
        val draft = words("uh huh yeah okay so")
        assertTrue(LiveWords.unsure(final, draft).isEmpty())
    }

    @Test fun rangesFindTheRightCopyOfAWord() {
        val seg = Segment(10_000, 14_000, "Dana said Dana would call back.")
        val r = LiveWords.ranges(seg, listOf(LiveWords.Unsure(11_700, "Dana")))
        assertEquals(listOf(10..13), r)
        assertEquals("Dana", seg.text.substring(r.single().first, r.single().last + 1))
    }

    @Test fun rangesLeavePunctuationOut() {
        val seg = Segment(0, 2_000, "Call Hartley.")
        val r = LiveWords.ranges(seg, listOf(LiveWords.Unsure(1_000, "Hartley.")))
        assertEquals("Hartley", seg.text.substring(r.single().first, r.single().last + 1))
    }
}
