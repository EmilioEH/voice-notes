package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerTidyTest {
    private fun v(vararg x: Float) = x

    @Test fun sameVoiceUnderTwoLabelsBecomesOnePerson() {
        val r = SpeakerTidy.tidy(
            mapOf(0 to 300_000L, 1 to 200_000L, 2 to 120_000L),
            mapOf(0 to v(1f, 0f, 0f), 1 to v(0f, 1f, 0f), 2 to v(0.98f, 0.1f, 0f)),
        )
        assertEquals(setOf(0, 1), r.talkMs.keys)
        assertEquals(0, r.mapping[2])
        assertEquals(420_000L, r.talkMs[0])
    }

    @Test fun differentVoicesStaySeparate() {
        val r = SpeakerTidy.tidy(
            mapOf(0 to 300_000L, 1 to 200_000L),
            mapOf(0 to v(1f, 0f, 0f), 1 to v(0f, 1f, 0f)),
        )
        assertEquals(2, r.talkMs.size)
    }

    @Test fun aFewSecondsFoldIntoTheClosestVoice() {
        val r = SpeakerTidy.tidy(
            mapOf(0 to 300_000L, 1 to 200_000L, 2 to 6_000L),
            mapOf(0 to v(1f, 0f, 0f), 1 to v(0f, 1f, 0f), 2 to v(0.3f, 1f, 0.6f)),
        )
        assertEquals(1, r.mapping[2])
        assertEquals(2, r.talkMs.size)
    }

    @Test fun aBlipAlwaysFolds() {
        val r = SpeakerTidy.tidy(mapOf(0 to 300_000L, 1 to 200_000L, 2 to 1_500L), mapOf(0 to v(1f, 0f), 1 to v(0f, 1f)))
        assertEquals(2, r.talkMs.size)
        assertEquals(0, r.mapping[2])
    }

    @Test fun theCountTheUserGaveWins() {
        val r = SpeakerTidy.tidy(
            mapOf(0 to 300_000L, 1 to 200_000L, 2 to 100_000L),
            mapOf(0 to v(1f, 0f, 0f), 1 to v(0f, 1f, 0f), 2 to v(0f, 0f, 1f)),
            wanted = 2,
        )
        assertEquals(2, r.talkMs.size)
        assertTrue(r.mapping.values.toSet().size == 2)
    }
}
