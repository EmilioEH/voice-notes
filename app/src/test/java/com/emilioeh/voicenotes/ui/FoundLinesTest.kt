package com.emilioeh.voicenotes.ui

import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.listen.Block
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoundLinesTest {
    private val segs = listOf(
        Segment(0, 4_000, "Okay, let's talk about the launch.", 0),
        Segment(4_000, 9_000, "I think we can ship the beta on Friday.", 1),
        Segment(9_000, 15_000, "Great. I'll send the beta build to the testers tomorrow.", 0),
        Segment(15_000, 22_000, "And I'll book the room for the launch party.", 1),
    )

    @Test fun marksTheLinesThePassageCovers() {
        val jump = Jump(atMs = 4_000, text = "Speaker 2: I think we can ship the beta on Friday.\nAna: Great. I'll send the beta build to the testers tomorrow.")
        assertEquals(1..2, foundLines(segs, jump))
    }

    @Test fun startsAtTheLinePlayingThen() {
        assertEquals(2..2, foundLines(segs, Jump(atMs = 10_000, text = "something else")))
    }

    @Test fun noTimeNoMark() {
        assertNull(foundLines(segs, Jump(section = "Decisions")))
    }

    @Test fun paragraphsOfAReading() {
        val blocks = listOf(Block("Sleep and memory", heading = true), Block("During deep sleep the brain replays the day."), Block("Naps help too."), Block("Coffee cuts deep sleep."))
        val jump = Jump(block = 1, text = "Sleep and memory\nDuring deep sleep the brain replays the day. Naps help too.")
        assertEquals(1..2, foundBlocks(blocks, jump))
        assertNull(foundBlocks(blocks, Jump(block = 9)))
    }
}
