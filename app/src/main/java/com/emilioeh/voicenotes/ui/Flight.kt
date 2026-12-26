package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min

/** Where a [t] from 0 to 1 is on the way from [a] to [b]: up first, then over, so it never slides straight. */
internal fun flightPath(a: Offset, b: Offset, t: Float): Offset {
    // The bend: most of the way toward the corner that's straight above where it left.
    val c = Offset(lerpF((a.x + b.x) / 2f, a.x, 0.75f), lerpF((a.y + b.y) / 2f, b.y, 0.6f))
    val u = 1f - t
    return Offset(u * u * a.x + 2 * u * t * c.x + t * t * b.x, u * u * a.y + 2 * u * t * c.y + t * t * b.y)
}

/** The circle of the Record button on its way up to become a recording's shape. Leans back, rushes, hits. */
internal class FlyingDot(private val from: Rect, private val start: Color, private val color: Color, private val mark: Color, private val dp: Float) {
    private var ms = 0f
    private val stretch = Momentum(gain = 0.00055f)
    private var at = from.center
    private var r = min(from.width, from.height) / 2f
    val landed get() = ms >= LENGTH

    fun step(dtMs: Float, to: Rect) {
        val dt = min(50f, dtMs)
        ms += dt
        val p = rush(cl(ms / LENGTH))
        at = flightPath(from.center, to.center, p)
        // A petal alone is 34 of the 52 units from the middle to the edge.
        r = lerpF(min(from.width, from.height) / 2f, min(to.width, to.height) / 2f * 34f / 52f, cl(p))
        stretch.step(at.x / dp, at.y / dp, dt / 1000f)
    }

    fun DrawScope.draw() {
        val wound = cl(ms / (LENGTH * 0.38f))
        withTransform({
            translate(at.x, at.y)
            rotate(stretch.angle * 180f / PI.toFloat(), Offset.Zero)
            scale(exp(stretch.k), exp(-stretch.k), Offset.Zero)
        }) { drawCircle(lerp(start, color, smooth(wound)), r, Offset.Zero) }
        // The button's stop mark goes as it leans back.
        val m = 1f - smooth(wound)
        if (m > 0.02f) {
            val s = r * 0.62f * m
            drawRoundRect(mark, at - Offset(s / 2f, s / 2f), Size(s, s), CornerRadius(s * 0.15f))
        }
    }

    companion object { const val LENGTH = 470f }
}

/** A recording that has just been stopped, on its way from the button to its shape. */
@Stable
class Flight {
    internal var id by mutableStateOf<String?>(null)
    internal var from: Rect? = null
    internal var start = Color.Unspecified
    internal var mark = Color.Unspecified
    /** The recording whose shape was just hit, until the shape has taken it. */
    internal var landed by mutableStateOf<String?>(null)
}

val LocalFlight = staticCompositionLocalOf { Flight() }

/** Draws the flight over everything. Nothing is drawn, and no frames run, when there's none. */
@Composable
internal fun FlightLayer(flight: Flight, spots: Spots, color: Color, density: Float) {
    val id = flight.id ?: return
    var frame by remember { mutableIntStateOf(0) }
    val dot = remember(id) { FlyingDot(flight.from ?: Rect.Zero, flight.start, color, flight.mark, density) }
    LaunchedEffect(id) {
        var last = 0L
        var lost = 0f
        while (!dot.landed && lost < 400f) {
            withFrameNanos { now ->
                val ms = if (last == 0L) 0f else (now - last) / 1e6f
                last = now
                val to = spots.rect("shape:$id")
                if (to == null) lost += ms else dot.step(ms, to)
            }
            frame++
        }
        if (dot.landed) flight.landed = id
        flight.id = null
    }
    Canvas(Modifier.fillMaxSize()) {
        @Suppress("UNUSED_EXPRESSION") frame
        with(dot) { draw() }
    }
}
