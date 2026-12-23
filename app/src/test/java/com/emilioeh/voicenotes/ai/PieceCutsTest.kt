package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/**
 * The pass that runs while recording must cut the audio exactly where the whole-file pass cuts
 * it, or the words could come out different.
 */
class PieceCutsTest {
    /** Made-up audio: speech-like bursts with short pauses. */
    private fun audio(seconds: Int, seed: Int): FloatArray {
        val r = Random(seed)
        val n = seconds * PieceCuts.RATE
        val out = FloatArray(n)
        var loud = true
        var left = 0
        for (i in 0 until n) {
            if (left-- <= 0) { loud = !loud; left = r.nextInt(800, if (loud) 24_000 else 6_000) }
            out[i] = (r.nextFloat() * 2 - 1) * if (loud) 0.3f else 0.01f
        }
        return out
    }

    /** The whole-file pass's own loudness, worked out the way SherpaEngine does on the file. */
    private fun batchEnergy(a: FloatArray): FloatArray {
        val frame = PieceCuts.FRAME
        val frames = (a.size + frame - 1) / frame
        val e = FloatArray(frames)
        var f = 0
        var acc = 0.0
        var inFrame = 0
        for (v in a) {
            acc += v * v
            if (++inFrame == frame) { if (f < frames) e[f++] = kotlin.math.sqrt(acc / frame).toFloat(); acc = 0.0; inFrame = 0 }
        }
        if (inFrame > 0 && f < frames) e[f] = kotlin.math.sqrt(acc / inFrame).toFloat()
        return e
    }

    @Test fun liveCutsMatchTheWholeFileCuts() {
        for ((seconds, seed) in listOf(95 to 1, 61 to 2, 183 to 3, 30 to 4, 31 to 5, 240 to 6)) {
            val a = audio(seconds, seed) + FloatArray(seed * 37) // a part-frame at the end too
            val whole = PieceCuts.all(batchEnergy(a), a.size.toLong())

            // Fed in phone-sized buffers, cutting whenever the next cut is certain.
            val live = PieceCuts.Energy()
            val cuts = mutableListOf(0L)
            var pos = 0L
            var at = 0
            val r = Random(seed)
            while (at < a.size) {
                val n = minOf(a.size - at, r.nextInt(640, 3_200))
                live.add(a.copyOfRange(at, at + n))
                at += n
                while (true) {
                    val next = PieceCuts.nextLive(live.frames, live.done, pos) ?: break
                    cuts += next
                    pos = next
                }
            }
            // Then the rest, once recording stops.
            val all = live.all()
            assertArrayEquals(batchEnergy(a), all, 0f)
            while (a.size - pos > PieceCuts.MAX_CHUNK) {
                pos = PieceCuts.next(all, all.size, pos)
                cuts += pos
            }
            cuts += a.size.toLong()
            assertEquals("cuts for $seconds s", whole, cuts)
        }
    }

    @Test fun waitsUntilTheWholeWindowIsIn() {
        val live = PieceCuts.Energy()
        live.add(FloatArray(29 * PieceCuts.RATE) { 0.1f })
        assertNull(PieceCuts.nextLive(live.frames, live.done, 0L))
    }
}
