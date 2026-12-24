package com.emilioeh.voicenotes.ai

import kotlin.math.sqrt

/**
 * Evens out the volume the live text model hears, the way the finished transcript evens out the
 * whole file: quiet speech (a phone on the table, someone across the room) is raised so the model
 * catches more words. It follows how loud the speech has been over the last few seconds, never
 * lowers anything, and never raises by more than [MAX_GAIN]. Silence doesn't count, so pauses don't
 * pump the level up.
 */
class LiveGain {
    /** How loud the speech has been lately (root mean square), or 0 before any speech. */
    private var level = 0f
    var gain = 1f
        private set

    /** Raises [samples] in place to the evened level and returns them. */
    fun apply(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        var sum = 0.0
        for (v in samples) sum += v * v
        val rms = sqrt(sum / samples.size).toFloat()
        if (rms > SPEECH) {
            level = if (level == 0f) rms else level * 0.9f + rms * 0.1f
            gain = (TARGET / level).coerceIn(1f, MAX_GAIN)
        }
        if (gain > 1.01f) for (i in samples.indices) samples[i] = (samples[i] * gain).coerceIn(-1f, 1f)
        return samples
    }

    companion object {
        /** Quieter than this is taken as a pause, not speech. */
        const val SPEECH = 0.004f
        const val TARGET = 0.07f
        const val MAX_GAIN = 6f
    }
}
