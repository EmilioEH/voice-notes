package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * A recording's shape: one petal for each person heard, in that person's color. While the app works
 * on the recording the shape jumps the way Cudo's sparkle does, and each new voice winds up, hits
 * and pops out as a petal. Before anyone is known it's an empty ring. There are five colors, so past
 * five people the flower keeps five petals and gets a dot in the middle for the rest.
 *
 * Places are on a square of [BOX] units with the middle at 0; 40 units are about 15 dp in a list.
 */
internal class PetalMotion(people: List<Int>) {
    private class Lobe(var person: Int) {
        val dist = Swing(0f, 350f, 0.4f)
        val angle = Swing(-90f, 271f, 0.61f)
        val size = Swing(0f, 271f, 0.32f)
        val pull = Momentum()
        /** The color it had before, fading into its own. */
        var was = person
        var mix = 1f
        val gone get() = size.to == 0f && size.x < 0.6f && abs(size.v) < 6f
    }

    private val lobes = ArrayList<Lobe>()
    private val hit = Swing(0f, 647f, 0.32f)
    private val squeeze = Swing(0f, 1366f, 0.7f)
    private val turn = Swing(0f, 181f, 0.45f)
    /** 1 for the empty ring, 0 once a voice fills it. */
    private val hole = Swing(0f, 350f, 0.4f)
    /** The dot in the middle, for more people than there are petals. */
    private val more = Swing(0f, 271f, 0.32f)
    /** The color a flying Record button lands with, fading into the ring's own. */
    private var landing: Color? = null
    private var landed = 1f

    private var target: List<Int> = shown(people)
    private var crowd = people.size > MOST
    private var count = target.size
    private var wait = 0f
    private var winding = -1f

    /** The jump: its place in the pose tables, 2 to a jump, then on to [END] as it settles. */
    private var beat = END
    private var laps = 0
    private var working = false

    init { still(target) }

    /** Puts the shape straight at rest for [people]. */
    private fun still(people: List<Int>) {
        target = people
        count = people.size
        lobes.clear()
        val n = max(1, count)
        for (i in 0 until n) lobes += Lobe(people.getOrElse(i) { 0 }).apply {
            dist.snap(DIST[n]); size.snap(if (count == 0) RING else SIZE[n]); angle.snap(-90f + 360f * i / n)
        }
        turn.snap(REST[n])
        hole.snap(if (count == 0) 1f else 0f)
        more.snap(if (crowd) DOT else 0f)
        listOf(hit, squeeze).forEach { it.snap(0f) }
        winding = -1f
        wait = 0f
        landed = 1f
        beat = END
    }

    /** Who has been heard now. New voices pop out one by one, unless [animate] is off. */
    fun show(people: List<Int>, animate: Boolean) {
        val next = shown(people)
        val same = crowd == people.size > MOST
        crowd = people.size > MOST
        if (next == target && same && (animate || resting)) return
        if (!animate) { still(next); return }
        target = next
        // The people already there may have changed color (a second look at who's who).
        for (i in 0 until min(count, next.size)) recolor(lobes[i], next[i])
        if (next.size < count) shrink(next.size)
    }

    /** While [on] it jumps, once a second; when it ends, the jump it's in runs on to a landing. */
    fun work(on: Boolean, animate: Boolean) {
        if (on && !working && animate) { beat = 0f; laps = 0 }
        working = on && animate
        if (!animate) beat = END
    }

    /** The Record button has landed here and becomes this shape. */
    fun land(color: Color) {
        landing = color
        landed = 0f
        hit.v += 4.6f
        if (count == 0) { hole.snap(0f); hole.to = 1f; lobes[0].size.x = SIZE[1] }
    }

    private fun recolor(l: Lobe, person: Int) {
        if (l.person == person) return
        l.was = l.person
        l.person = person
        l.mix = 0f
    }

    private fun shrink(to: Int) {
        for (i in max(1, to) until lobes.size) { lobes[i].size.to = 0f; lobes[i].dist.to = 0f }
        count = to
        hit.v += 2f
        arrange()
    }

    private fun arrange() {
        val n = max(1, count)
        for (i in 0 until n) {
            val l = lobes[i]
            l.angle.to = -90f + 360f * i / n
            l.dist.to = DIST[n]
            l.size.to = if (count == 0) RING else SIZE[n]
        }
        hole.to = if (count == 0) 1f else 0f
        // Always on round the same way, to the next place where this many petals rest.
        var to = REST[n]
        while (to > turn.x - 40f) to -= 360f
        while (to < turn.x - 400f) to += 360f
        turn.to = to
    }

    private fun pop() {
        val i = count
        count++
        squeeze.to = 0f
        hit.v += 4.6f
        if (i == 0) recolor(lobes[0], target[0]) else {
            // A petal that was leaving comes back; otherwise a new one starts in the middle.
            val l = lobes.getOrNull(i) ?: Lobe(target[i]).also { lobes += it }
            recolor(l, target[i])
            l.mix = 1f
            if (l.size.x < 6f) {
                l.angle.snap(-90f + 360f * (i - 0.55f) / count)
                l.dist.snap(0f)
                l.size.snap(6f)
                l.pull.forget()
            }
            l.size.v = 60f
        }
        arrange()
        if (i == 0) lobes[0].size.v += 60f
    }

    /** One frame, [ms] after the last. */
    fun step(ms: Float) {
        val dt = min(50f, ms) / 1000f
        if (winding >= 0f) {
            winding += dt * 1000f
            if (winding >= 170f) {
                winding = -1f
                // The voice it wound up for may have gone again.
                if (count < target.size) { wait = 240f; pop() } else squeeze.to = 0f
            }
        } else if (wait > 0f) wait -= dt * 1000f
        else if (count == target.size && more.to != (if (crowd) DOT else 0f)) {
            more.to = if (crowd) DOT else 0f
            hit.v += 3f
        }
        else if (count < target.size) {
            // Lean back before the hit.
            winding = 0f
            squeeze.to = 0.3f
            turn.v += 60f
            hit.v -= 1.8f
        }
        listOf(hit, squeeze, turn, hole, more).forEach { it.step(dt) }
        landed = min(1f, landed + dt / 0.25f)
        for (l in lobes) {
            l.dist.step(dt); l.angle.step(dt); l.size.step(dt)
            l.mix = min(1f, l.mix + dt / 0.15f)
            val a = (l.angle.x + turn.x) * RAD
            val d = l.dist.x * (1f - squeeze.x)
            // The demo's gain: speeds as they'd be on a shape 30 dp wide.
            l.pull.step(cos(a) * d * 0.48f, sin(a) * d * 0.48f, dt)
        }
        while (lobes.size > max(1, count) && lobes.last().gone) lobes.removeAt(lobes.size - 1)
        if (beat < END) {
            var n = beat + dt * 2f
            if (working && n >= LAP) { n -= LAP; laps++ }
            beat = min(END, n)
        }
        if (resting) still(target)
    }

    /** Nothing moves and nothing is about to. */
    val resting: Boolean
        get() = !working && beat >= END && winding < 0f && count == target.size && landed >= 1f &&
            hit.still(0.002f) && squeeze.still(0.004f) && turn.still(0.15f) && hole.still(0.01f) && more.still(0.08f) && more.to == (if (crowd) DOT else 0f) &&
            lobes.size == max(1, count) && lobes.all { it.dist.still(0.08f) && it.angle.still(0.15f) && it.size.still(0.08f) && it.mix >= 1f && it.pull.still }

    /** Draws it in the middle of the canvas. [colors] are the speakers' colors, [ring] the empty ring's. */
    fun DrawScope.draw(colors: List<Color>, ring: Color, trail: Boolean = false) {
        val s = min(size.width, size.height) / BOX
        val t = beat
        val moving = t < END
        val wide = if (moving) WIDE(t) else 1f
        val tall = if (moving) TALL(t) else 1f
        val g = 1f + hit.x * 0.9f
        val lift = if (moving) -FOOT(t) * 0.1266f * 7f else 0f
        if (trail) sweep(center, s, t, colors)
        withTransform({
            translate(center.x, center.y + (STAND - lift) * s)
            rotate(if (moving) LEAN(t) else 0f, Offset.Zero)
            scale(wide * g * s, tall * g * s, Offset.Zero)
            translate(0f, -STAND)
        }) {
            val n = lobes.size
            lobes.forEachIndexed { i, l -> lobe(i, l, colors, ring) }
            // Each petal lies over the one before it; so that the last isn't over the first as well,
            // the first is laid over the last again on that side.
            if (n >= 3) {
                val a = (lobes[0].angle.x + turn.x) * RAD
                val far = 200f
                val dir = Offset(cos(a), sin(a)) * far
                val side = Offset(sin(a), -cos(a)) * far
                val half = Path().apply {
                    moveTo(0f, 0f); lineTo(dir.x, dir.y); lineTo(dir.x + side.x, dir.y + side.y); lineTo(side.x, side.y); close()
                }
                clipPath(half) { lobe(0, lobes[0], colors, ring) }
            }
            if (more.x > 0.3f) drawCircle(ring, more.x, Offset.Zero)
        }
    }

    private fun DrawScope.lobe(i: Int, l: Lobe, colors: List<Color>, ring: Color) {
        val r = max(0f, l.size.x)
        if (r < 0.6f) return
        val a = (l.angle.x + turn.x) * RAD
        val d = l.dist.x * (1f - squeeze.x)
        val empty = i == 0 && (count == 0 || hole.x > 0.02f)
        var c = lerp(colors[l.was % colors.size], colors[l.person % colors.size], l.mix)
        if (i == 0) {
            if (hole.to > 0f) c = ring else if (hole.x > 0.02f) c = lerp(c, ring, cl(hole.x))
            landing?.let { if (landed < 1f) c = lerp(it, c, landed) }
        }
        withTransform({
            translate(cos(a) * d, sin(a) * d)
            rotate(l.pull.angle / RAD, Offset.Zero)
            scale(exp(l.pull.k), exp(-l.pull.k), Offset.Zero)
        }) {
            if (empty) {
                val inner = (r * HOLE * cl(hole.x, 0f, 1.2f)).let { if (it < 2f) 0f else it }
                drawCircle(c, (r + inner) / 2f, Offset.Zero, style = Stroke(r - inner))
            } else drawCircle(c, r, Offset.Zero)
        }
    }

    /** The brush ring that sweeps round once a jump, thick at the front and a hair at the tail. */
    private fun DrawScope.sweep(center: Offset, s: Float, t: Float, colors: List<Color>) {
        val head = HEAD(t)
        val tail = TAIL(t)
        val len = head - tail
        if (t >= LAP || len <= 0.6f) return
        val n = max(6, (len / 5f).toInt() + 1)
        val big = 9f * min(1f, (len / 75f).pow(0.7f))
        val radius = 66f
        val pts = ArrayList<Offset>(n + 1)
        val w = FloatArray(n + 1)
        for (i in 0..n) {
            val q = i / n.toFloat()
            val a = lerpF(head, tail, q) * RAD
            pts += Offset(center.x - radius * s * sin(a), center.y - radius * s * cos(a))
            w[i] = s * big * lerpF(1f, 0.06f, q.pow(1.15f)) * (if (q < 0.06f) lerpF(0.7f, 1f, q / 0.06f) else 1f)
        }
        val ink = Brush.linearGradient(
            listOf(colors[3 % colors.size], colors[0]),
            center + Offset(-radius, -radius * 0.8f) * s, center + Offset(radius, radius * 0.9f) * s,
        )
        drawPath(brush(pts, w), ink)
        drawCircle(ink, w[0] / 2f, pts[0])
        drawCircle(ink, w[n] / 2f, pts[n])
    }

    companion object {
        const val BOX = 104f
        /** One petal for each of the speakers' colors: a sixth would look like the first. */
        const val MOST = 5
        private const val DOT = 9f
        private const val RING = 30f
        private const val HOLE = 0.6f
        private const val RAD = (PI / 180.0).toFloat()
        /** Where the shape stands when it crouches, under its middle. */
        private const val STAND = 46f
        private const val LAP = 2f
        private const val END = 2.8f
        /** By number of petals: how far out they sit, how big they are, and how the whole is turned. */
        private val DIST = floatArrayOf(0f, 0f, 21f, 23f, 24f, 26.5f)
        private val SIZE = floatArrayOf(0f, 34f, 27f, 24f, 22.5f, 20.5f)
        private val REST = floatArrayOf(0f, 0f, -90f, 0f, 45f, 0f)

        fun shown(people: List<Int>): List<Int> = people.take(MOST)

        private fun seq(vararg ys: Float) = Curve(FloatArray(ys.size) { it / 10f }, ys)
        // Cudo's sparkle, measured every 50 ms: how wide, how tall, how far its foot is off the ground, how it leans.
        private val WIDE = seq(1f, 1.0661f, 1.1736f, 1.2066f, 1.2479f, 1.0992f, 0.9174f, 0.8182f, 0.7934f, 0.7851f, 0.7851f, 0.7851f, 0.7851f, 0.8347f, 0.9339f, 1.0331f, 1.0992f, 1.1488f, 1.1322f, 1.0331f, 0.9835f, 0.9504f, 0.9339f, 0.9339f, 0.9504f, 0.9669f, 0.9752f, 0.9835f, 1f)
        private val TALL = seq(1f, 0.9344f, 0.8115f, 0.7705f, 0.7541f, 0.9426f, 1.1393f, 1.2295f, 1.2705f, 1.2787f, 1.2787f, 1.2787f, 1.2705f, 1.2213f, 1.1148f, 0.9918f, 0.9016f, 0.8525f, 0.8852f, 0.9836f, 1.041f, 1.0738f, 1.082f, 1.082f, 1.0656f, 1.0492f, 1.0328f, 1.0164f, 1f)
        private val FOOT = seq(0f, -1f, -3f, -4f, -4f, -5f, -8f, -9f, -9f, -9f, -9f, -9f, -9f, -8f, -6f, -4f, -3f, -2f, -1f, -2f, -2f, -2f, -2f, -2f, -1f, -1f, -1f, -1f, 0f)
        private val LEAN = seq(0f, 0.5f, 2.5f, 3.5f, 3.7f, 0f, -3f, -5.5f, -6f, -6.2f, -6.2f, -6.2f, -6.2f, -5.5f, -2.5f, 0.5f, 2.5f, 3.7f, 3.7f, 2f, 0.5f, -1f, -1.7f, -2f, -1.5f, -1.2f, -0.8f, -0.3f, 0f)
        private val HEAD = seq(18f, 92f, 166f, 221f, 278f, 322f, 352f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f, 360f)
        private val TAIL = seq(0f, 1f, 8f, 63f, 119f, 163f, 198f, 231f, 254f, 278f, 294f, 307f, 319f, 328f, 336f, 343f, 349f, 354f, 357.5f, 359.4f, 360f)
    }
}

/**
 * The shape for [people] (their speaker numbers, in the order they first talk). It only draws frames
 * while something moves. [still] jumps every move to its end, for the phone's "Remove animations".
 */
@Composable
internal fun PetalShape(
    people: List<Int>,
    colors: List<Color>,
    ring: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    working: Boolean = false,
    still: Boolean = false,
    /** Starts as this many petals and grows to the rest, for a wait that has just begun. */
    from: Int = people.size,
    trail: Boolean = false,
    /** Set when a flying Record button has just hit here, in its color. */
    landing: Color? = null,
    onLanded: () -> Unit = {},
    motion: PetalMotion = remember { PetalMotion(if (still) people else people.take(from)) },
) {
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(motion, people, working, still, landing) {
        if (landing != null) { motion.land(landing); onLanded() }
        motion.show(people, animate = !still)
        motion.work(working, animate = !still)
        frame++
        var last = 0L
        while (!motion.resting) {
            withFrameNanos { now ->
                if (last != 0L) motion.step((now - last) / 1e6f)
                last = now
            }
            frame++
        }
    }
    Canvas(modifier.size(size)) {
        @Suppress("UNUSED_EXPRESSION") frame
        with(motion) { draw(colors, ring, trail) }
    }
}
