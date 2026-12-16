package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Block
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkerTest {
    private fun words(n: Int, w: String = "word") = List(n) { w }.joinToString(" ")

    @Test fun shortTranscriptIsOnePassageWithNames() {
        val segs = listOf(
            Segment(0, 4000, "Okay, let's talk about the launch.", 0),
            Segment(4000, 9000, "I think we can ship the beta on Friday.", 1),
            Segment(9000, 12000, "Great.", 0),
        )
        val c = Chunker.transcript(segs, mapOf(0 to "Ana"))
        assertEquals(1, c.size)
        assertEquals("Ana: Okay, let's talk about the launch.\nSpeaker 2: I think we can ship the beta on Friday.\nAna: Great.", c[0].text)
        assertEquals(0L, c[0].startMs)
    }

    @Test fun noSpeakerLabelsWhenNoneWereFound() {
        val c = Chunker.transcript(listOf(Segment(0, 1000, "Hello there."), Segment(1000, 2000, "General Kenobi.")), emptyMap())
        assertEquals("Hello there. General Kenobi.", c.single().text)
    }

    @Test fun longTranscriptSplitsAtTurnsAndCarriesShortTurns() {
        val segs = (0 until 30).map { i -> Segment(i * 10_000L, i * 10_000L + 9_000, words(20, "w$i"), i % 2) }
        val c = Chunker.transcript(segs, emptyMap())
        assertTrue(c.size in 4..6)
        c.forEach { assertTrue(Chunker.words(it.text) <= Chunker.MAX_WORDS + 4) }
        // Each passage starts where its first turn starts, and the last turn of one opens the next.
        for (i in 1 until c.size) {
            val prevLast = c[i - 1].text.lines().last().substringAfter(": ")
            assertTrue(c[i].text.lines().first().endsWith(prevLast))
        }
        assertTrue(c.last().text.contains("w29"))
        assertTrue(c.zipWithNext().all { (a, b) -> a.startMs < b.startMs })
    }

    @Test fun oneVeryLongTurnIsCutBySentences() {
        val text = (1..40).joinToString(" ") { "This is sentence number $it with a few more words." }
        val c = Chunker.transcript(listOf(Segment(0, 400_000, text, 0)), emptyMap())
        assertTrue(c.size >= 2)
        c.forEach { assertTrue(Chunker.words(it.text) <= Chunker.MAX_WORDS + 4) }
        assertTrue(c.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
    }

    @Test fun notesBySectionWithoutQuotedSources() {
        val notes = mapOf(
            OutputType.SUMMARY to "## Overview\nAna planned the launch.\n\n## Key points\n- The beta ships on Friday\n  > 0:04 Speaker 2: I think we can ship the beta on Friday.",
            OutputType.TODOS to "- [ ] Send the beta build to the testers (who: Ana)\n  > 0:09 Ana: I'll send it.",
        )
        val c = Chunker.notes(notes)
        assertEquals(listOf("Overview", "Key points", "To-dos"), c.map { it.section })
        assertFalse(c.any { it.text.contains(">") || it.text.contains("0:04") })
        assertEquals("Send the beta build to the testers (who: Ana)", c[2].text)
        assertTrue(c.all { it.part == ChunkPart.NOTES })
    }

    @Test fun stampsAndEmptySectionsAreLeftOut() {
        val c = Chunker.notes(mapOf(
            OutputType.SUMMARY to "_Made with Qwen3 4B Instruct 2507_\n\nWe compared the T-Rex and the Stegosaurus.",
            OutputType.TODOS to "_Made with Qwen3 4B Instruct 2507_\n\nNo to-dos.",
            OutputType.DECISIONS to "No decisions.",
        ))
        assertEquals(listOf("We compared the T-Rex and the Stegosaurus."), c.map { it.text })
    }

    @Test fun agreementsAreSkippedWhenDecisionsExist() {
        val c = Chunker.notes(mapOf(OutputType.AGREEMENTS to "- old", OutputType.DECISIONS to "- new"))
        assertEquals(listOf("new"), c.map { it.text.removePrefix("- ") })
    }

    @Test fun readingKeepsHeadingsAndPages() {
        val blocks = listOf(
            Block("Sleep and memory", heading = true, page = 1),
            Block(words(80, "a"), page = 1),
            Block(words(80, "b"), page = 2),
            Block("Naps", heading = true, page = 3),
            Block("Short naps help.", page = 3),
        )
        val c = Chunker.reading(blocks)
        assertEquals(2, c.size)
        assertTrue(c[0].text.startsWith("Sleep and memory\n"))
        assertEquals(1, c[0].block); assertEquals(1, c[0].page)
        assertEquals("Naps\nShort naps help.", c[1].text)
        assertEquals(4, c[1].block); assertEquals(3, c[1].page)
    }
}
