package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceprintsTest {
    private val anthony = Voiceprints.Person("Anthony", floatArrayOf(1f, 0f, 0f), 1)
    private val maria = Voiceprints.Person("Maria", floatArrayOf(0f, 1f, 0f), 1)

    @Test fun closeVoiceGetsTheName() {
        assertEquals("Anthony", Voiceprints.Match.best(listOf(anthony, maria), floatArrayOf(0.95f, 0.2f, 0.1f)))
    }

    @Test fun strangerGetsNoName() {
        assertNull(Voiceprints.Match.best(listOf(anthony, maria), floatArrayOf(0f, 0f, 1f)))
    }

    @Test fun aSomewhatCloseVoiceIsAskedAboutNotNamed() {
        // About 0.4 similar: too far to name outright, close enough to ask.
        val v = floatArrayOf(0.4f, 0f, 0.92f)
        assertNull(Voiceprints.Match.best(listOf(anthony), v))
        assertEquals(mapOf(0 to "Anthony"), Voiceprints.Match.maybe(listOf(anthony), mapOf(0 to v), emptyMap()))
    }

    @Test fun eachNameGoesToOneSpeakerAndNamedOnesAreLeftAlone() {
        val voices = mapOf(0 to floatArrayOf(0.9f, 0.1f, 0f), 1 to floatArrayOf(0.95f, 0.05f, 0f), 2 to floatArrayOf(0.1f, 1f, 0f))
        assertEquals(mapOf(1 to "Anthony"), Voiceprints.Match.names(listOf(anthony, maria), voices, mapOf(2 to "Maria")))
    }

    @Test fun savedSpeakersTakeTheVoiceTheyShareMostTimeWith() {
        val final = listOf(Segment(0, 5000, "a", 1), Segment(5000, 9000, "b", 0))
        val turns = listOf(Triple(0L, 4800L, 7), Triple(4800L, 9000L, 3))
        val v7 = floatArrayOf(1f); val v3 = floatArrayOf(2f)
        val out = Voiceprints.byFinalSpeaker(final, turns, mapOf(7 to v7, 3 to v3))
        assertEquals(v7, out[1]); assertEquals(v3, out[0])
    }
}
