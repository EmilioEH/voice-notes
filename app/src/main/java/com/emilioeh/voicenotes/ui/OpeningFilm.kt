package com.emilioeh.voicenotes.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The opening: the app makes its own icon with its own tools. The Record button pops up and is
 * pressed, five voices spring out of it and talk, and one brush line of ink whips through them, so
 * each bar jumps to its height as the line passes and the ink leaves its three dots behind. It ends
 * exactly on the icon (res/drawable/ic_launcher_foreground.xml), whose units it uses: 108 to a side.
 *
 * Every frame is worked out from the time alone, so any moment can be drawn by itself.
 */
internal class OpeningFilm(
    private val dot: Float,
    private val press: Float,
    private val burst: Float,
    /** When each word starts, and how loud. Empty for the short one. */
    private val words: List<Pair<Float, Float>>,
    private val ink0: Float,
    private val ink1: Float,
    val end: Float,
    /** How long before the line sets off its first dot of ink shows. */
    private val lead: Float = 0.12f,
) {
    private class Bar(val x: Float, top: Float, bottom: Float, val color: Color) {
        val mid = (top + bottom) / 2f
        val tall = bottom - top
    }

    /** Where the front of the line is at [t], as a part of its length: a breath at the middle dot. */
    private val front = (ink1 - ink0).let { d ->
        Curve(floatArrayOf(0f, 0.10f, 0.24f, 0.40f, 0.53f, 0.66f, 0.82f, 0.94f, 1f).map { ink0 + it * d }.toFloatArray(), floatArrayOf(0f, 0.015f, 0.13f, 0.40f, 0.52f, 0.63f, 0.88f, 0.985f, 1f))
    }
    /** When the line gets to each point of the track, and how fast it was going there (1 is the fastest). */
    private val passed = FloatArray(N + 1)
    private val pace = FloatArray(N + 1)

    init {
        for (i in 0..N) {
            val x = i / N.toFloat()
            var a = ink0
            var b = ink1
            repeat(24) { val m = (a + b) / 2f; if (front(m) < x) a = m else b = m }
            passed[i] = b
        }
        val fastest = 2.6f / (ink1 - ink0)
        for (i in 0..N) pace[i] = cl((front(passed[i] + 0.004f) - front(passed[i] - 0.004f)) / 0.008f / fastest)
    }

    private fun passes(x: Float): Float {
        // The bars stand at even steps along the line's length, near enough.
        val i = track.indexOfFirst { it.x >= x - 0.01f }.coerceAtLeast(0)
        return passed[i]
    }

    /** Draws the moment [t] seconds in, with the icon's middle at the middle of the canvas and [unit] pixels to a unit. */
    fun DrawScope.draw(t: Float, unit: Float, ground: Color, ink: Color) {
        val calm = 1f - up(t, end - 0.16f, end - 0.02f)
        val hit = knock(t - ink1, 9f, 3.4f) * calm
        withTransform({
            translate(center.x, center.y)
            scale(unit * (1f + 0.05f * hit), unit * (1f - 0.04f * hit), Offset.Zero)
            translate(-54f + 0.9f * hit, -54f)
        }) {
            voices(t, calm)
            line(t, calm, ground, ink)
        }
    }

    private fun DrawScope.voices(t: Float, calm: Float) {
        // The Record button: pops up, is pressed, and bursts.
        val born = 1f - letGo(t - dot, 10f, 3f)
        val out = up(t, burst, burst + 0.07f)
        val pressed = up(t, press, press + 0.07f) * (1f - up(t, burst - 0.02f, burst + 0.03f))
        val button = 8.6f * (if (t < dot) 0f else max(0f, born)) * (1f - 0.24f * pressed) * (1f - out)
        for ((i, b) in bars.withIndex().sortedByDescending { kotlin.math.abs(it.index - 2) }) {
            val start = burst + kotlin.math.abs(i - 2) * 0.022f
            if (t < start) continue
            val swing = letGo(t - start, 11f, 2.5f).let { if (t - start > 0.45f) it * calm else it }
            val x = 54f + (b.x - 54f) * (1f - swing)
            // Stretched along the way out by how fast it goes.
            val before = letGo(t - start - 0.008f, 11f, 2.5f)
            val speed = kotlin.math.abs((before - swing) * (b.x - 54f)) / 0.008f
            val k = min(0.42f, speed * 0.0011f)
            val small = WIDE * (0.55f + 0.45f * cl((t - start) / 0.12f))
            // Talking: each word lifts every bar by its own amount.
            var voice = 0f
            words.forEachIndexed { n, (at, loud) ->
                val p = (t - at - i * 0.018f) / 0.27f
                if (p > 0f && p < 1f) voice += loud * SAYS[n % SAYS.size][i] * sin(PI.toFloat() * p).let { it * it }
            }
            val low = small + (b.tall - WIDE) * voice
            val at = passes(b.x)
            val grown = if (t < at) 0f else 1f - letGo(t - at, 9f, 3.1f) * (if (t - at > 0.3f) calm else 1f)
            val tall = max(3f, lerpF(low, b.tall, grown))
            val mid = lerpF(54.1f, b.mid, cl(grown))
            // Tall and thin while it shoots up, wide when it drops back.
            val thin = if (t < at) 0f else 0.16f * knock(t - at, 10f, 3.1f) * calm
            val w = small * exp(k) * (1f - thin)
            val h = tall * exp(-k)
            val r = min(w, h) / 2f
            drawRoundRect(b.color, Offset(x - w / 2f, mid - h / 2f), Size(w, h), CornerRadius(r))
        }
        if (button > 0.2f) withTransform({ translate(54f, 54.1f); val wob = 0.1f * knock(t - dot - 0.08f, 12f, 4f); scale(1f + wob, 1f - wob, Offset.Zero) }) {
            drawCircle(CORAL, button, Offset.Zero)
        }
    }

    private fun DrawScope.line(t: Float, calm: Float, ground: Color, ink: Color) {
        val first = ink0 - lead
        if (t < first) return
        val at = front(t)
        // The ink runs on past its end and comes back.
        val beyond = if (t < ink1) 0f else 3.4f * knock(t - ink1, 11f, 3.4f) * calm
        val pts = ArrayList<Offset>()
        val wide = ArrayList<Float>()
        val whole = at * N
        fun point(i: Int, f: Float) {
            val a = track[i]
            val b = track[min(N, i + 1)]
            val since = t - lerpF(passed[i], passed[min(N, i + 1)], f)
            val v = lerpF(pace[i], pace[min(N, i + 1)], f)
            val y0 = lerpF(a.y, b.y, f)
            // Thrown outward where it was quick, and pulled back.
            val y = 54.12f + (y0 - 54.12f) * (1f + 0.75f * v * (if (since > 0.35f) calm else 1f) * letGo(since, 13f, 3.4f))
            pts += Offset(lerpF(a.x, b.x, f) + beyond * (i / N.toFloat()).let { it * it * it }, y)
            wide += LINE * (1f - (1f - lerpF(0.6f, 0.16f, v)) * letGo(since, 12f, 2.7f) * (if (since > 0.35f) calm else 1f))
        }
        val last = whole.toInt().coerceAtMost(N)
        for (i in 0..last) point(i, 0f)
        if (last < N && whole - last > 0.01f) point(last, whole - last)

        // The drop of ink that leads, and the dots it leaves.
        class Dot(val p: Offset, val r: Float, val k: Float = 0f, val a: Float = 0f)
        val dots = ArrayList<Dot>()
        fun size(since: Float) = NODE * (1f - 0.9f * letGo(since, 11f, 3.2f) * (if (since > 0.35f) calm else 1f))
        val head = pts.last()
        if (t < ink0) dots += Dot(track[0], NODE * 1.2f * max(0f, 1f - letGo(t - first, 16f, 3f)))
        else {
            val p0 = pts.first()
            dots += Dot(p0, NODE * (1f - 0.35f * letGo(t - ink0 - 0.05f, 12f, 3.2f) * up(t, ink0, ink0 + 0.05f) * (if (t > ink0 + 0.4f) calm else 1f)))
            val mid = passes(53.98f)
            if (t > mid) dots += Dot(pts[min(pts.size - 1, track.indexOfFirst { it.x >= 53.97f })], max(0f, size(t - mid)))
            val i = min(N, last)
            val v = if (t < ink1) pace[i] else 0f
            val prev = pts[max(0, pts.size - 3)]
            val done = if (t < ink1) 1.12f else 1f + 0.28f * letGo(t - ink1, 11f, 3.4f) * (if (t > ink1 + 0.35f) calm else 1f) * 0.43f
            dots += Dot(head, NODE * done, 0.34f * v, atan2(head.y - prev.y, head.x - prev.x) * 180f / PI.toFloat())
        }
        // First the gap in the ground's color, which cuts the bars, then the ink itself.
        for (pass in 0..1) {
            val color = if (pass == 0) ground else ink
            if (t >= ink0 && pts.size > 1) {
                val w = FloatArray(wide.size) { if (pass == 0) max(wide[it], 0.3f) + LINE_GAP - LINE else max(0.25f, wide[it]) }
                drawPath(brush(pts, w), color)
                drawCircle(color, w[0] / 2f, pts[0])
                drawCircle(color, w[w.size - 1] / 2f, pts.last())
            }
            for (d in dots) {
                if (d.r <= 0.05f) continue
                val r = if (pass == 0) d.r + NODE_GAP - NODE else d.r
                withTransform({ translate(d.p.x, d.p.y); rotate(d.a, Offset.Zero); scale(exp(d.k), exp(-d.k), Offset.Zero) }) { drawCircle(color, r, Offset.Zero) }
            }
        }
    }

    companion object {
        /** Plays the first time after installing or updating. */
        val LONG = OpeningFilm(dot = 0.12f, press = 0.50f, burst = 0.62f, words = listOf(0.86f to 0.75f, 1.08f to 1f, 1.34f to 0.62f), ink0 = 1.62f, ink1 = 2.20f, end = 2.9f)
        /** Plays on later starts. */
        val SHORT = OpeningFilm(dot = 0.03f, press = 0.17f, burst = 0.25f, words = emptyList(), ink0 = 0.46f, ink1 = 0.90f, end = 1.55f, lead = 0.07f)

        private const val WIDE = 7.94f
        private const val LINE = 2.64f
        private const val LINE_GAP = 5.39f
        private const val NODE = 3.565f
        private const val NODE_GAP = 4.94f
        private val CORAL = Color(0xFFFF6B4A)
        private val bars = listOf(
            Bar(29.59f, 40.70f, 67.26f, CORAL),
            Bar(41.78f, 31.17f, 76.78f, Color(0xFFFFC83D)),
            Bar(53.98f, 35.67f, 72.29f, Color(0xFF6B3BFF)),
            Bar(66.18f, 28.47f, 79.49f, Color(0xFF12C99A)),
            Bar(78.36f, 38.33f, 69.63f, Color(0xFF2E9BFF)),
        )
        private val SAYS = listOf(floatArrayOf(0.35f, 0.8f, 0.45f, 0.9f, 0.3f), floatArrayOf(0.9f, 0.5f, 0.95f, 0.55f, 0.8f), floatArrayOf(0.45f, 0.95f, 0.6f, 0.8f, 0.5f))

        private const val N = 144
        /** The icon's winding line, in even steps along its length. */
        private val track: List<Offset> = run {
            val c = floatArrayOf(
                31.36f, 51.74f, 32.51f, 49.76f, 35.69f, 49.76f, 38.87f, 49.76f, 40.02f, 51.74f, 41.79f, 54.12f,
                43.55f, 56.51f, 44.71f, 58.49f, 47.88f, 58.49f, 51.06f, 58.49f, 52.21f, 56.51f, 53.98f, 54.12f,
                55.75f, 51.74f, 56.9f, 49.76f, 60.08f, 49.76f, 63.25f, 49.76f, 64.41f, 51.74f, 66.17f, 54.12f,
                67.94f, 56.51f, 69.09f, 58.49f, 72.27f, 58.49f, 75.44f, 58.49f, 76.6f, 56.51f, 78.36f, 54.12f,
            )
            val fine = ArrayList<Offset>()
            var p = Offset(29.59f, 54.12f)
            fine += p
            for (s in 0 until c.size / 6) {
                val o = s * 6
                for (k in 1..60) {
                    val t = k / 60f
                    val a = 1f - t
                    fine += Offset(
                        a * a * a * p.x + 3 * a * a * t * c[o] + 3 * a * t * t * c[o + 2] + t * t * t * c[o + 4],
                        a * a * a * p.y + 3 * a * a * t * c[o + 1] + 3 * a * t * t * c[o + 3] + t * t * t * c[o + 5],
                    )
                }
                p = Offset(c[o + 4], c[o + 5])
            }
            val len = FloatArray(fine.size)
            for (i in 1 until fine.size) len[i] = len[i - 1] + hypot(fine[i].x - fine[i - 1].x, fine[i].y - fine[i - 1].y)
            var j = 1
            List(N + 1) { i ->
                val want = len.last() * i / N
                while (j < fine.size - 1 && len[j] < want) j++
                val f = cl((want - len[j - 1]) / (len[j] - len[j - 1]))
                Offset(lerpF(fine[j - 1].x, fine[j].x, f), lerpF(fine[j - 1].y, fine[j].y, f))
            }
        }
    }
}
