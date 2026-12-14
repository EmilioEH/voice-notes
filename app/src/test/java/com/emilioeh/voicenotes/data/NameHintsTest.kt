package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameHintsTest {
    private fun seg(speaker: Int, text: String, at: Long = 0) = Segment(at, at + 1000, text, speaker)

    @Test fun selfIntroductionNamesTheSpeaker() {
        val h = NameHints.suggest(listOf(seg(0, "Hi, this is Maria from the billing office."), seg(1, "Hello.")), emptyMap())
        assertEquals(listOf(0 to "Maria"), h.map { it.speaker to it.name })
    }

    @Test fun thanksNamesTheOtherPerson() {
        val h = NameHints.suggest(
            listOf(seg(0, "I'll send the numbers tomorrow."), seg(1, "Thanks, Anthony. That works."), seg(0, "Sure.")),
            emptyMap(),
        )
        assertEquals(listOf(0 to "Anthony"), h.map { it.speaker to it.name })
        assertTrue(h[0].quote.startsWith("Thanks, Anthony"))
    }

    @Test fun skipsNamedSpeakersDismissedAndCommonWords() {
        val segs = listOf(
            seg(0, "My name is Emilio."), seg(1, "Thanks, Emilio."), seg(1, "I'm going to check."),
            seg(0, "Thank you, Monday works."), seg(1, "This is Dana."),
        )
        assertEquals(listOf(1 to "Dana"), NameHints.suggest(segs, mapOf(0 to "Emilio")).map { it.speaker to it.name })
        assertTrue(NameHints.suggest(segs, mapOf(0 to "Emilio"), setOf("1:dana")).isEmpty())
    }

    @Test fun oneNamePerPerson() {
        val segs = listOf(seg(0, "My name is Ana."), seg(1, "Hi Ana."), seg(1, "This is Ana speaking too."))
        val h = NameHints.suggest(segs, emptyMap())
        assertEquals(listOf(0 to "Ana"), h.map { it.speaker to it.name })
    }
}
