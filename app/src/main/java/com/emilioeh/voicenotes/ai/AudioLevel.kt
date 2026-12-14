package com.emilioeh.voicenotes.ai

import kotlin.math.sqrt

/**
 * Brings quiet speech up to a steady level before the models hear it. Parakeet and the speaker
 * models do worse on quiet audio (a phone in a pocket, a far-away speaker), so each piece is
 * boosted until its louder parts sit near [TARGET]. It never turns audio down, never boosts more
 * than [MAX_GAIN], and never pushes a peak past [PEAK].
 */
object AudioLevel {
    const val TARGET = 0.1f      // about -20 dBFS for speech
    const val MAX_GAIN = 10f     // +20 dB at most, so near-silence isn't blown up into hiss
    const val PEAK = 0.95f
    private const val FRAME = 1600 // 100 ms at 16 kHz

    /** The boost for [samples]: 1 when it's already loud enough. */
    fun gainFor(samples: FloatArray): Float {
        if (samples.isEmpty()) return 1f
        val frames = (samples.size + FRAME - 1) / FRAME
        val rms = FloatArray(frames)
        var peak = 0f
        for (f in 0 until frames) {
            val from = f * FRAME
            val to = minOf(samples.size, from + FRAME)
            var acc = 0.0
            for (i in from until to) {
                val v = samples[i]
                acc += v * v
                val a = if (v < 0) -v else v
                if (a > peak) peak = a
            }
            rms[f] = sqrt(acc / (to - from)).toFloat()
        }
        rms.sort()
        // The louder parts: speech, not the pauses between it.
        val speech = rms[((frames - 1) * 0.9f).toInt()]
        if (speech <= 1e-5f || peak <= 0f) return 1f
        return (TARGET / speech).coerceAtMost(MAX_GAIN).coerceAtMost(PEAK / peak).coerceAtLeast(1f)
    }

    /** Boosts [samples] in place and returns the gain used. */
    fun even(samples: FloatArray): Float {
        val g = gainFor(samples)
        if (g > 1.01f) for (i in samples.indices) samples[i] *= g
        return g
    }
}
