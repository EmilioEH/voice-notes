package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptMergeTest {

    private fun seg(s: Long, e: Long, t: String, k: Int = -1) = Segment(s, e, t, k)

    @Test fun namesFollowTheVoiceWhenNumbersSwap() {
        val old = listOf(seg(0, 5000, "hi", 0), seg(5000, 9000, "hello", 1), seg(9000, 15000, "so", 0))
        // The new run numbers the voices the other way round and cuts lines differently.
        val new = listOf(seg(0, 4000, "hi", 1), seg(4000, 6000, "there", 1), seg(6000, 9500, "hello", 0), seg(9500, 15000, "so", 1))
        val names = TranscriptMerge.carryNames(old, mapOf(0 to "Ana", 1 to "Ben"), new)
        assertEquals(mapOf(1 to "Ana", 0 to "Ben"), names)
    }

    @Test fun twoOldSpeakersNeverShareOneName() {
        val old = listOf(seg(0, 5000, "a", 0), seg(5000, 10000, "b", 1))
        val new = listOf(seg(0, 10000, "ab", 0))
        val names = TranscriptMerge.carryNames(old, mapOf(0 to "Ana", 1 to "Ben"), new)
        assertEquals(1, names.size)
    }

    @Test fun noSpeakersInTheNewRunDropsNames() {
        val old = listOf(seg(0, 5000, "a", 0))
        assertTrue(TranscriptMerge.carryNames(old, mapOf(0 to "Ana"), listOf(seg(0, 5000, "a"))).isEmpty())
    }

    @Test fun noEditsGivesTheFreshRun() {
        val orig = listOf(seg(0, 1000, "a"), seg(1000, 2000, "b"))
        val fresh = listOf(seg(0, 2000, "a b"))
        assertEquals(fresh, TranscriptMerge.keepEdits(orig, orig, fresh))
    }

    @Test fun fixedLinesWinAndTheRestIsNew() {
        val orig = listOf(seg(0, 3000, "the cat"), seg(3000, 6000, "sat on mat"), seg(6000, 9000, "end"))
        val edited = listOf(seg(0, 3000, "the cat"), seg(3000, 6000, "sat on the mat"), seg(6000, 9000, "end"))
        val fresh = listOf(seg(0, 2900, "the CAT"), seg(2900, 6100, "sad on mat"), seg(6100, 9000, "the end"))
        val out = TranscriptMerge.keepEdits(orig, edited, fresh)
        assertEquals(listOf("the CAT", "sat on the mat", "the end"), out.map { it.text })
    }

    @Test fun removedLinesStayRemoved() {
        val orig = listOf(seg(0, 3000, "keep"), seg(3000, 6000, "um uh"), seg(6000, 9000, "keep too"))
        val edited = listOf(orig[0], orig[2])
        val fresh = listOf(seg(0, 3000, "keep"), seg(3000, 6000, "um"), seg(6000, 9000, "keep too"))
        assertEquals(listOf("keep", "keep too"), TranscriptMerge.keepEdits(orig, edited, fresh).map { it.text })
    }

    @Test fun keptLinesMoveToTheNewSpeakerNumbers() {
        val orig = listOf(seg(0, 4000, "one", 0), seg(4000, 8000, "two", 1), seg(8000, 12000, "three", 0))
        val edited = listOf(seg(0, 4000, "one", 0), seg(4000, 8000, "two!", 1), seg(8000, 12000, "three", 0))
        val fresh = listOf(seg(0, 4000, "one", 1), seg(4000, 8000, "two", 0), seg(8000, 12000, "three", 1))
        val out = TranscriptMerge.keepEdits(orig, edited, fresh)
        assertEquals(seg(4000, 8000, "two!", 0), out[1])
    }

    @Test fun aSpeakerTheUserAddedGetsItsOwnNumber() {
        val orig = listOf(seg(0, 4000, "one", 0), seg(4000, 8000, "two", 0))
        val edited = listOf(seg(0, 4000, "one", 0), seg(4000, 8000, "two", 1))
        val fresh = listOf(seg(0, 4000, "one", 0), seg(4000, 8000, "two", 0))
        val out = TranscriptMerge.keepEdits(orig, edited, fresh)
        assertEquals(listOf(0, 1), out.map { it.speaker })
    }

    @Test fun relabelNumbersEditedAndOriginalAlike() {
        val turns = listOf(Triple(0L, 5000L, 7), Triple(5000L, 10000L, 3))
        val edited = listOf(seg(5000, 10000, "second only", 0))
        val original = listOf(seg(0, 5000, "first", 0), seg(5000, 10000, "second", 1))
        val (e, o) = TranscriptMerge.relabel(edited, original, turns)
        assertEquals(listOf(0, 1), o!!.map { it.speaker })
        assertEquals(listOf(1), e.map { it.speaker })
    }
}
