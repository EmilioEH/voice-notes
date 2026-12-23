package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigModelTest {
    @Test fun onlyOneEngineHoldsALargeModelAtATime() {
        assertTrue(BigModel.acquire("jobs", { false }, {}))
        var waited = false
        // The second engine waits, and stops waiting when told to.
        assertFalse(BigModel.acquire("listening", { true }, { waited = true }))
        assertTrue(waited)
        assertEquals("jobs", BigModel.holder)
        // Only the holder can give it back.
        BigModel.release("listening")
        assertEquals("jobs", BigModel.holder)
        BigModel.release("jobs")
        assertTrue(BigModel.acquire("listening", { false }, {}))
        BigModel.release("listening")
        assertEquals(null, BigModel.holder)
    }

    @Test fun aWaitingEngineGetsTheModelOnceTheOtherFreesIt() {
        assertTrue(BigModel.acquire("jobs", { false }, {}))
        val t = Thread { Thread.sleep(300); BigModel.release("jobs") }.apply { start() }
        assertTrue(BigModel.acquire("listening", { false }, {}))
        assertEquals("listening", BigModel.holder)
        t.join()
        BigModel.release("listening")
    }
}
