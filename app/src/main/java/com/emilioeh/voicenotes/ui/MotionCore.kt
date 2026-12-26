package com.emilioeh.voicenotes.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The engine behind the app's moves, taken from Cudo (ArcMotion.kt, CornerMark.kt and the motion
 * guide): springs, stretch from real speed, and the brush line. The numbers are Cudo's own, so
 * don't soften them. Nothing here needs Android, only Compose's geometry.
 */

/** Panels, cards and menus: there in a quarter second, 1.5% too far, still by 0.4 s. */
internal const val PANEL_STIFFNESS = 271f
internal const val PANEL_DAMPING = 0.8f
/** The highlight that slides between tabs: 9% too far. */
internal const val HIGHLIGHT_DAMPING = 0.61f

internal fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t
internal fun cl(x: Float, a: Float = 0f, b: Float = 1f) = min(b, max(a, x))
internal fun smooth(t: Float): Float { val x = cl(t); return x * x * (3f - 2f * x) }
/** 0 to 1 between [a] and [b], with a soft start and stop. */
internal fun up(t: Float, a: Float, b: Float) = smooth((t - a) / (b - a))
internal fun easeOut(p: Float) = 1f - (1f - cl(p)).pow(3)
internal fun easeIn(p: Float) = cl(p).pow(3)
/** Wind up a little (9% backward for the first 38%), then rush in faster and faster. */
internal fun rush(p: Float) = if (p < 0.38f) -0.09f * sin(PI.toFloat() * p / 0.38f) else ((cl(p) - 0.38f) / 0.62f).pow(2.1f)
/** Let go at [x] = 0: from 1, past 0, and settling there. [z] is how fast it calms, [f] how fast it swings. */
internal fun letGo(x: Float, z: Float, f: Float) = if (x <= 0f) 1f else exp(-z * x) * cos(2f * PI.toFloat() * f * x)
/** A knock at [x] = 0: from 0, out, and settling back to 0. */
internal fun knock(x: Float, z: Float, f: Float) = if (x <= 0f) 0f else exp(-z * x) * sin(2f * PI.toFloat() * f * x)

/** A value on a spring. A new goal or a push keeps the speed it had, so a change of mind never jumps. */
internal class Swing(var x: Float, private val stiffness: Float, private val damping: Float) {
    var v = 0f
    var to = x

    fun snap(value: Float) { x = value; to = value; v = 0f }

    fun step(dt: Float) {
        val w = sqrt(stiffness)
        val h = dt / 6f
        repeat(6) {
            v += (-stiffness * (x - to) - 2f * damping * w * v) * h
            x += v * h
        }
    }

    fun still(size: Float) = abs(x - to) < size && abs(v) < size * 12f
}

/**
 * Stretch from how fast something really moves: fed its place every frame, [k] above 0 means long
 * along [angle] and thin across, below 0 squashed. Drawn with scale(e^k, e^-k) turned to [angle].
 * [gain] fits a thing about 30 dp wide with places in dp.
 */
internal class Momentum(private val gain: Float = 0.0011f, private val most: Float = 0.215f, private val squash: Float = 1.4f, private val damping: Float = 0.34f) {
    var k = 0f
        private set
    /** Direction of travel, in radians. */
    var angle = 0f
        private set
    private var v = 0f
    private var x = Float.NaN
    private var y = 0f

    fun forget() { x = Float.NaN; k = 0f; v = 0f }

    fun step(nx: Float, ny: Float, dt: Float) {
        if (dt <= 0f) return
        if (!x.isNaN()) {
            val vx = (nx - x) / dt
            val vy = (ny - y) / dt
            val speed = hypot(vx, vy)
            if (speed > 14f) angle = atan2(vy, vx)
            val goal = min(most, gain * speed) * squash
            val w = 2f * PI.toFloat() / 0.17f
            val h = dt / 6f
            repeat(6) {
                v += (w * w * (goal - k) - 2f * damping * w * v) * h
                k += v * h
            }
            k = cl(k, -0.5f, 0.75f)
        }
        x = nx
        y = ny
    }

    val still get() = abs(k) < 0.002f && abs(v) < 0.03f
}

/** A smooth curve through measured points, flat where it turns round. */
internal class Curve(private val xs: FloatArray, private val ys: FloatArray) {
    private val d = FloatArray(xs.size)

    init {
        val n = xs.size
        for (i in 0 until n) d[i] = when (i) {
            0 -> (ys[1] - ys[0]) / (xs[1] - xs[0])
            n - 1 -> (ys[i] - ys[i - 1]) / (xs[i] - xs[i - 1])
            else -> (ys[i + 1] - ys[i - 1]) / (xs[i + 1] - xs[i - 1])
        }
        for (i in 1 until n - 1) if ((ys[i + 1] - ys[i]) * (ys[i] - ys[i - 1]) <= 0f) d[i] = 0f
    }

    operator fun invoke(at: Float): Float {
        val n = xs.size
        val x = cl(at, xs[0], xs[n - 1])
        var i = 1
        while (i < n - 1 && x > xs[i]) i++
        val h = xs[i] - xs[i - 1]
        val t = (x - xs[i - 1]) / h
        val a = 1f - t
        return a * a * (1 + 2 * t) * ys[i - 1] + t * t * (3 - 2 * t) * ys[i] + h * t * a * (a * d[i - 1] - t * d[i])
    }
}

/**
 * The brush line: points from one end to the other, each with its own width, as one filled shape.
 * The round ends are drawn as dots on top (see [brushEnds]).
 */
internal fun brush(points: List<Offset>, width: FloatArray): Path {
    val n = points.size
    val right = ArrayList<Offset>(n)
    val path = Path()
    for (i in 0 until n) {
        val a = points[max(0, i - 1)]
        val b = points[min(n - 1, i + 1)]
        val len = hypot(b.x - a.x, b.y - a.y).takeIf { it > 0f } ?: 1f
        val nx = -(b.y - a.y) / len
        val ny = (b.x - a.x) / len
        val h = max(0.05f, width[i]) / 2f
        val p = points[i]
        if (i == 0) path.moveTo(p.x + nx * h, p.y + ny * h) else path.lineTo(p.x + nx * h, p.y + ny * h)
        right += Offset(p.x - nx * h, p.y - ny * h)
    }
    for (i in n - 1 downTo 0) path.lineTo(right[i].x, right[i].y)
    path.close()
    return path
}
