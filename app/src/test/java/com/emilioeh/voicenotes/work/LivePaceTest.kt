package com.emilioeh.voicenotes.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePaceTest {
    @Test fun keepingUpIsFine() {
        val p = LivePace()
        for (i in 0 until 600) p.step(100, 40, 0, i * 100L)
        assertFalse(p.slow)
        assertEquals(0.4f, p.busyShare, 0.01f)
    }

    @Test fun busyMoreThanTheSoundIsSlow() {
        val p = LivePace()
        for (i in 0 until 300) p.step(100, 95, 0, i * 100L)
        assertTrue(p.slow)
    }

    @Test fun aShortHiccupIsNotSlow() {
        val p = LivePace()
        for (i in 0 until 600) p.step(100, if (i in 100..120) 300 else 30, if (i in 100..140) 4_000 else 0, i * 100L)
        assertFalse(p.slow)
    }

    @Test fun fallingBehindForTenSecondsIsSlow() {
        val p = LivePace()
        for (i in 0 until 200) p.step(100, 30, 5_000, i * 100L)
        assertTrue(p.slow)
    }

    @Test fun lagsGiveAMedian() {
        val p = LivePace()
        listOf(300L, 400L, 500L, 2_000L).forEach { p.shown(it) }
        assertEquals(500L, p.medianLagMs())
        assertTrue(p.line("fast").contains("0.5 s"))
    }
}
