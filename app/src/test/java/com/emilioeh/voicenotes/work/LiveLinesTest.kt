package com.emilioeh.voicenotes.work

import com.emilioeh.voicenotes.data.LiveTags
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveLinesTest {
    private fun bit(a: Long, b: Long, t: String, sp: Int = -1, draft: Boolean = false) = LiveLines.Bit(a, b, t, sp, draft = draft)

    @Test fun shortPausesDoNotCutTheText() {
        val lines = LiveLines.group(listOf(
            bit(0, 3_000, "This interface doesn't make a ton of sense here"),
            bit(3_600, 4_200, "and I'll show you"),
            bit(5_000, 5_400, "yeah"),
        ))
        assertEquals(1, lines.size)
        assertEquals("This interface doesn't make a ton of sense here and I'll show you yeah", lines.single().text)
    }

    @Test fun aRealPauseOrANewSpeakerStartsAParagraph() {
        val lines = LiveLines.group(listOf(
            bit(0, 2_000, "First thought.", 0),
            bit(6_000, 8_000, "After a long pause.", 0),
            bit(8_200, 9_000, "Someone else.", 1),
        ))
        assertEquals(listOf("First thought.", "After a long pause.", "Someone else."), lines.map { it.text })
        assertEquals(listOf(0, 0, 1), lines.map { it.speaker })
    }

    @Test fun finishedWordsReplaceTheDraftInPlace() {
        val draft = LiveLines.group(listOf(bit(0, 2_000, "can we check the", draft = true), bit(2_300, 4_000, "budget for catering", draft = true)))
        val done = LiveLines.group(listOf(bit(0, 4_000, "Can we check the budget for catering?", 0)))
        assertEquals(draft.size, done.size)
        assertEquals(draft.first().startMs, done.first().startMs)
    }

    @Test fun underlinesMoveWithTheText() {
        val lines = LiveLines.group(listOf(
            LiveLines.Bit(0, 1_000, "Call Hartley.", 0, listOf(5..11)),
            LiveLines.Bit(1_500, 2_500, "Then Dana.", 0, listOf(5..8)),
        ))
        val l = lines.single()
        assertEquals(listOf("Hartley", "Dana"), l.unsure.map { l.text.substring(it.first, it.last + 1) })
    }

    @Test fun aDecisionWinsTheTag() {
        val l = LiveLines.group(listOf(bit(0, 1_000, "I'll send it."), bit(1_200, 2_000, "Let's go with the Austin venue."))).single()
        assertEquals(LiveTags.Tag.DECISION, l.tag)
    }

    @Test fun halfHeardLastWordWaits() {
        val words = listOf(0L to "the", 300L to "Capt")
        val (shown, tail, keep) = LiveLines.settled(words, null)
        assertEquals(listOf(0L to "the"), shown)
        assertEquals("", tail)
        val again = LiveLines.settled(words, keep)
        assertEquals("Capt", again.second)
        // Once shown it stays shown while it grows, so it never vanishes and comes back.
        val grown = LiveLines.settled(listOf(0L to "the", 300L to "Captain"), again.third)
        assertEquals("Captain", grown.second)
        // A brand-new word still waits one update.
        val next = LiveLines.settled(listOf(0L to "the", 300L to "Captain", 900L to "Mar"), grown.third)
        assertEquals("", next.second)
    }
}
