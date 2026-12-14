package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class NemotronTest {
    @Test fun turnsCloseShortGapsAndDropBlips() {
        val frames = 300 // 3 s at 10 ms
        val p = FloatArray(frames * Nemotron.N_SPK)
        fun on(s: Int, a: Int, b: Int) { for (t in a until b) p[t * Nemotron.N_SPK + s] = 0.9f }
        on(0, 0, 100)
        on(0, 110, 150)  // 100 ms gap: joined
        on(1, 160, 290)
        on(2, 200, 210)  // 100 ms blip: dropped
        val t = Nemotron.turns(p, frames)
        assertEquals(listOf(Triple(0L, 1500L, 0), Triple(1600L, 2900L, 1)), t)
    }

    @Test fun sigmoidIsCentered() {
        assertEquals(0.5f, Nemotron.sigmoid(0f), 1e-6f)
    }
}
