package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class LiveGainTest {
    private fun tone(amp: Float, n: Int = 1600) = FloatArray(n) { (amp * sin(it * 0.3)).toFloat() }

    @Test fun raisesQuietSpeech() {
        val g = LiveGain()
        repeat(30) { g.apply(tone(0.02f)) }
        assertTrue("gain ${g.gain}", g.gain > 3f)
        val out = g.apply(tone(0.02f))
        assertTrue(out.maxOrNull()!! > 0.05f)
    }

    @Test fun leavesLoudSpeechAlone() {
        val g = LiveGain()
        repeat(30) { g.apply(tone(0.4f)) }
        assertEquals(1f, g.gain, 0.001f)
    }

    @Test fun pausesDoNotPumpTheLevel() {
        val g = LiveGain()
        repeat(30) { g.apply(tone(0.2f)) }
        val before = g.gain
        repeat(50) { g.apply(tone(0.001f)) }
        assertEquals(before, g.gain, 0.001f)
    }

    @Test fun neverRaisesTooFar() {
        val g = LiveGain()
        repeat(60) { g.apply(tone(0.008f)) }
        assertEquals(LiveGain.MAX_GAIN, g.gain, 0.001f)
    }
}
