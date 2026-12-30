package com.emilioeh.voicenotes.listen

/**
 * The sleep timer: after [minutes], or at the end of the chapter when that's null. [leftMs] is how much
 * listening is left; it stands still while paused.
 */
data class Sleep(val minutes: Int?, val leftMs: Long)

/** How the sleep timer counts, fades and stops. */
internal object SleepRules {
    /** A set time ends in this long a fade, down to nothing. */
    const val FADE_MS = 30_000L
    /** The end of a chapter only gets softer, so its last lines can still be heard. */
    const val CHAPTER_FADE_MS = 15_000L
    private const val CHAPTER_SOFT = 0.3f
    const val MINUTE_MS = 60_000L
    /** "5 more minutes", and what's left when someone presses play in the middle of the fade: they're awake. */
    const val MORE_MINUTES = 5

    /** Loudness with [leftMs] to go, 0 to 1. */
    fun volume(minutes: Int?, leftMs: Long): Float =
        if (minutes != null) (leftMs.toFloat() / FADE_MS).coerceIn(0f, 1f).let { it * it }
        else CHAPTER_SOFT + (1f - CHAPTER_SOFT) * (leftMs.toFloat() / CHAPTER_FADE_MS).coerceIn(0f, 1f)

    /**
     * The sentence the next chapter starts with, coming from sentence [at], or how many there are when this
     * is the last one. [headings] says of each sentence whether a chapter starts at it. A heading straight after another ("Chapter 2", then its title) starts nothing new.
     */
    fun chapterEnd(headings: List<Boolean>, at: Int): Int {
        var i = at.coerceAtLeast(0)
        while (i < headings.size && headings[i]) i++
        while (i < headings.size && !headings[i]) i++
        return i
    }
}
