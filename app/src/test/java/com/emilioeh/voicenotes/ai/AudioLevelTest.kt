package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AudioLevelTest {
    private fun tone(amp: Float, n: Int = 16000 * 5) = FloatArray(n) { (amp * sin(2 * PI * 200 * it / 16000.0)).toFloat() }

    @Test fun quietSpeechIsBoosted() {
        val s = tone(0.02f)
        val g = AudioLevel.even(s)
        assertTrue("gain $g", g > 4f)
        assertTrue(s.maxOf { it } <= AudioLevel.PEAK + 1e-4f)
    }

    @Test fun loudAudioIsLeftAlone() {
        val s = tone(0.5f)
        assertEquals(1f, AudioLevel.even(s), 0f)
        assertEquals(0.5f, s.maxOf { it }, 1e-3f)
    }

    @Test fun boostIsCapped() {
        val s = tone(0.001f)
        assertEquals(AudioLevel.MAX_GAIN, AudioLevel.gainFor(s), 1e-3f)
    }

    @Test fun aLoudClickDoesNotClip() {
        val s = tone(0.02f).also { it[100] = 0.5f }
        AudioLevel.even(s)
        assertTrue(s.maxOf { it } <= AudioLevel.PEAK + 1e-4f)
    }

    @Test fun silenceStaysSilent() {
        assertEquals(1f, AudioLevel.gainFor(FloatArray(16000)), 0f)
    }
}
