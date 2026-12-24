package com.emilioeh.voicenotes.work

/**
 * How well the live text model keeps up on this phone: how much of the time it's busy for each
 * second of sound (above 1 it falls further behind every second), how much sound is waiting for
 * it, and how late words show up on screen after they're said. It says when the phone can't keep
 * up, so the next recording can use the half-second model, and gives a line for the engine log.
 */
class LivePace(private val windowMs: Long = 20_000) {
    private data class Step(val audioMs: Long, val busyMs: Long)
    private val steps = ArrayDeque<Step>()
    private var windowAudio = 0L
    private var windowBusy = 0L
    private var behindSinceMs = -1L
    private val lags = ArrayList<Long>()
    var maxBacklogMs = 0L
        private set
    var totalAudioMs = 0L
        private set
    var totalBusyMs = 0L
        private set
    /** True once the phone has clearly fallen behind; it stays true for the rest of the recording. */
    var slow = false
        private set

    /** One piece of sound handled: [audioMs] long, taking [busyMs], with [backlogMs] still waiting, at [atMs] into the recording. */
    fun step(audioMs: Long, busyMs: Long, backlogMs: Long, atMs: Long) {
        steps.addLast(Step(audioMs, busyMs))
        windowAudio += audioMs
        windowBusy += busyMs
        totalAudioMs += audioMs
        totalBusyMs += busyMs
        while (windowAudio - steps.first().audioMs >= windowMs) {
            val s = steps.removeFirst()
            windowAudio -= s.audioMs
            windowBusy -= s.busyMs
        }
        maxBacklogMs = maxOf(maxBacklogMs, backlogMs)
        if (backlogMs > BEHIND_MS) {
            if (behindSinceMs < 0) behindSinceMs = atMs
        } else behindSinceMs = -1
        val busyShare = if (windowAudio > 0) windowBusy.toFloat() / windowAudio else 0f
        if (windowAudio >= windowMs && busyShare > SLOW_SHARE) slow = true
        if (behindSinceMs >= 0 && atMs - behindSinceMs > 10_000) slow = true
    }

    /** A word showed up [lagMs] after it was said. */
    fun shown(lagMs: Long) { if (lagMs in 0..60_000) lags += lagMs }

    /** The share of time busy per second of sound over the last stretch (1.0 = only just keeping up). */
    val busyShare: Float get() = if (windowAudio > 0) windowBusy.toFloat() / windowAudio else 0f

    fun medianLagMs(): Long? = lags.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2] }
    fun p90LagMs(): Long? = lags.takeIf { it.isNotEmpty() }?.sorted()?.let { it[(it.size * 9 / 10).coerceAtMost(it.size - 1)] }

    /** One line for the engine log. */
    fun line(model: String): String {
        val share = if (totalAudioMs > 0) totalBusyMs.toFloat() / totalAudioMs else 0f
        return "live text $model: busy ${"%.2f".format(busyShare)} now, ${"%.2f".format(share)} overall per second of sound; " +
            "words show ${medianLagMs()?.let { "%.1f".format(it / 1000f) } ?: "?"} s after they're said " +
            "(slowest tenth ${p90LagMs()?.let { "%.1f".format(it / 1000f) } ?: "?"} s); most waiting ${"%.1f".format(maxBacklogMs / 1000f)} s" +
            if (slow) "; can't keep up" else ""
    }

    companion object {
        /** Busy this share of each second of sound, over the window, counts as not keeping up. */
        const val SLOW_SHARE = 0.9f
        /** This much sound waiting, for ten seconds straight, counts as not keeping up too. */
        const val BEHIND_MS = 3_000L
    }
}
