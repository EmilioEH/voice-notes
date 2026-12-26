package com.emilioeh.voicenotes.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlin.math.min

/** The opening for this start of the app: which one plays, and whether it's still going. */
@Stable
class Opening internal constructor(internal val film: OpeningFilm) {
    internal var over by mutableStateOf(false)

    companion object {
        private const val PREFS = "opening"
        private const val SEEN = "seen_version"

        /** Set once this process has decided, so coming back to the app while it runs plays nothing. */
        @Volatile private var decided = false

        /** The screen checks turn it off, and on again for the opening's own. */
        internal var allowed = android.os.Build.FINGERPRINT != "robolectric"

        /**
         * The long one the first time after installing or updating, the short one on later cold starts.
         * None when the app was opened for something ([fromIcon] is false), so nothing waits on it, or
         * when the phone's animations are off.
         */
        fun choose(context: Context, fromIcon: Boolean): Opening? {
            if (decided || !allowed) return null
            decided = true
            if (!fromIcon) return null
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(0L)
            val first = prefs.getLong(SEEN, -1L) != version
            if (first) prefs.edit().putLong(SEEN, version).apply()
            if (Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) return null
            return Opening(if (first) OpeningFilm.LONG else OpeningFilm.SHORT)
        }
    }
}

/** Plays [o] over the app while the first page loads behind it. A tap skips it. */
@Composable
internal fun OpeningLayer(o: Opening) {
    if (o.over) return
    val look = LocalLook.current
    var t by remember { mutableFloatStateOf(0f) }
    var fade by remember { mutableFloatStateOf(1f) }
    var skip by remember { mutableStateOf(false) }
    LaunchedEffect(o) {
        var last = 0L
        var out = -1f
        while (fade > 0.001f) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else min(0.05f, (now - last) / 1e9f)
                last = now
                if (out < 0f) {
                    t += dt
                    // The finished icon rests a moment before it fades.
                    if (skip || t >= o.film.end + 0.25f) out = 0f
                } else {
                    out += dt
                    fade = 1f - smooth(out / if (skip) 0.18f else 0.35f)
                }
            }
        }
        o.over = true
    }
    // The icon on the ground it was drawn for: ink on cream, and cream on night.
    val ink = if (look.dark) Confetti.Cream else Confetti.Ink
    Canvas(
        Modifier.fillMaxSize().clearAndSetSemantics { }
            .graphicsLayer { alpha = fade }
            .pointerInput(Unit) { detectTapGestures(onPress = { skip = true }) },
    ) {
        drawRect(look.canvas)
        with(o.film) { draw(t, min(2.7f * density, size.minDimension / 100f), look.canvas, ink) }
    }
}
