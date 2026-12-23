package com.emilioeh.voicenotes.ai

import kotlin.math.sqrt

/**
 * Where a recording is cut into pieces for Parakeet: every 20 to 30 seconds, at the quietest
 * 100 ms in that window, so words stay whole. The whole-file pass and the pass that runs while
 * recording both cut here, so they read the same pieces and write the same words.
 */
object PieceCuts {
    const val RATE = 16000
    const val FRAME = RATE / 10 // 100 ms
    const val MIN_CHUNK = 20L * RATE
    const val MAX_CHUNK = 30L * RATE

    /** All cuts for a recording [total] samples long, from its frame loudness [energy]; includes 0 and the end. */
    fun all(energy: FloatArray, total: Long): List<Long> {
        val cuts = mutableListOf(0L)
        var pos = 0L
        while (total - pos > MAX_CHUNK) {
            pos = next(energy, energy.size, pos)
            cuts += pos
        }
        cuts += total
        return cuts
    }

    /** The cut after [pos], looking at the first [frames] frames of [energy]. */
    fun next(energy: FloatArray, frames: Int, pos: Long): Long {
        val lo = ((pos + MIN_CHUNK) / FRAME).toInt()
        val hi = ((pos + MAX_CHUNK) / FRAME).toInt().coerceAtMost(frames - 1)
        var best = lo
        for (k in lo..hi) if (energy[k] < energy[best]) best = k
        return best.toLong() * FRAME + FRAME / 2
    }

    /**
     * While recording: the next cut after [pos], once enough audio is in to know it for sure (the
     * whole window is in and more is still coming), or null to wait. [done] is how many whole
     * frames [energy] holds.
     */
    fun nextLive(energy: FloatArray, done: Int, pos: Long): Long? {
        val hi = ((pos + MAX_CHUNK) / FRAME).toInt()
        if (done <= hi + 1) return null
        return next(energy, done, pos)
    }

    /** Loudness of 100 ms frames, worked out as audio arrives, the same way the whole-file pass does. */
    class Energy {
        var frames = FloatArray(4096); private set
        var done = 0; private set
        private var acc = 0.0
        private var inFrame = 0

        fun add(samples: FloatArray, n: Int = samples.size) {
            for (i in 0 until n) {
                val v = samples[i]
                acc += v * v
                if (++inFrame == FRAME) {
                    if (done == frames.size) frames = frames.copyOf(frames.size * 2)
                    frames[done++] = sqrt(acc / FRAME).toFloat()
                    acc = 0.0; inFrame = 0
                }
            }
        }

        /** Every frame, with a last part-frame counted as the whole-file pass counts it. */
        fun all(): FloatArray {
            val out = frames.copyOf(done + if (inFrame > 0) 1 else 0)
            if (inFrame > 0) out[done] = sqrt(acc / inFrame).toFloat()
            return out
        }
    }
}
