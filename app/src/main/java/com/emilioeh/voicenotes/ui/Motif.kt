package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/*
 * The app's pattern tiles and the winding line from its icon, drawn in code: folder tiles, the big
 * tile on Today and the strip on a brand-new home. Every pattern is drawn on an 80 by 80 square.
 */

enum class Hue { VIOLET, CORAL, MINT, SKY, PINK, SUN }

/** The colors the home pages use, beyond Material's scheme: one set for each look. */
@Immutable
data class HomeInk(
    val dark: Boolean,
    val panel: Color,
    val soft: Color,
    val hair: Color,
    val accent: Color,
    val line: Color,
    val ground: Color,
    val dock: Color,
    val onDock: Color,
    val dockMute: Color,
    val selected: Color,
    val onSelected: Color,
    val record: Color,
    val onRecord: Color,
    val hero: Color,
    val onHero: Color,
    val listen: Color,
    val onListen: Color,
    val listenMute: Color,
    val todo: Color,
    val onTodo: Color,
) {
    fun of(h: Hue): Color = if (dark) when (h) {
        Hue.VIOLET -> NightGlow.Lavender
        Hue.CORAL, Hue.SUN -> NightGlow.Peach
        Hue.MINT -> NightGlow.Mint
        Hue.SKY -> NightGlow.Sky
        Hue.PINK -> NightGlow.Rose
    } else when (h) {
        Hue.VIOLET -> Confetti.Violet
        Hue.CORAL -> Confetti.Coral
        Hue.SUN -> Confetti.Sunshine
        Hue.MINT -> Confetti.Mint
        Hue.SKY -> Confetti.Sky
        Hue.PINK -> Confetti.Bubblegum
    }
}

private val LightInk = HomeInk(
    dark = false,
    panel = Confetti.Panel, soft = Color(0xFFEFE7E1), hair = Confetti.Ink.copy(alpha = 0.16f), accent = Color(0xFF5A2BEA),
    line = Confetti.Ink, ground = Color(0xFFFFFDF9),
    dock = Confetti.Ink, onDock = Confetti.Cream, dockMute = Color(0xFFBDB4D2), selected = Confetti.Violet, onSelected = Color.White,
    record = Confetti.Coral, onRecord = Confetti.Ink,
    hero = Confetti.Violet, onHero = Color.White,
    listen = Confetti.Ink, onListen = Confetti.Cream, listenMute = Color(0xFFC3BAD8),
    todo = Confetti.Sunshine, onTodo = Confetti.Ink,
)

private val DarkInk = HomeInk(
    dark = true,
    panel = Color(0xE0242034), soft = NightGlow.Text.copy(alpha = 0.10f), hair = NightGlow.Text.copy(alpha = 0.18f), accent = Color(0xFFC6B4FF),
    line = NightGlow.Night, ground = Color(0xFF221F30),
    dock = Color(0xFF262236), onDock = NightGlow.Text, dockMute = Color(0xFFB9B3D0), selected = NightGlow.Lavender, onSelected = NightGlow.Night,
    record = NightGlow.Text, onRecord = NightGlow.Night,
    hero = Color(0xFF3F2A96), onHero = NightGlow.Text,
    listen = Color(0xEB242034), onListen = NightGlow.Text, listenMute = Color(0xFFB9B3D0),
    todo = NightGlow.Peach, onTodo = NightGlow.Night,
)

val homeInk: HomeInk
    @Composable get() = if (LocalLook.current.dark) DarkInk else LightInk

// ------------------------------------------------------------------ the patterns

/** One pattern on an 80 by 80 square, with its colors. */
sealed class Motif {
    data class Arcs(val radii: List<Float>, val hues: List<Hue>, val turn: Float = 0f) : Motif()
    data class Rings(val radii: List<Float>, val hues: List<Hue>) : Motif()
    data class Petals(val hues: List<Hue>) : Motif()
    data class Bars(val hues: List<Hue>) : Motif()
    data class Nodes(val hues: List<Hue>) : Motif()
}

private fun parse(d: String): Path = PathParser().parsePathString(d).toPath()

private val quarter: Path = parse("M0 0L1 0A1 1 0 0 1 0 1Z")
private val petal: Path = parse("M0 0A40 40 0 0 1 40 40A40 40 0 0 1 0 0Z")
private val branches: Path = parse("M14 60V46a12 12 0 0 1 12 -12h28a12 12 0 0 1 12 12v14M40 34V14")

private fun DrawScope.outlined(p: Path, fill: Color, line: Color, width: Float) {
    drawPath(p, fill)
    drawPath(p, line, style = Stroke(width))
}

private fun DrawScope.arcs(ink: HomeInk, radii: List<Float>, hues: List<Hue>) = radii.forEachIndexed { i, r ->
    withTransform({ scale(r, r, Offset.Zero) }) { outlined(quarter, ink.of(hues[i]), ink.line, 3f / r) }
}

private fun DrawScope.rings(ink: HomeInk, radii: List<Float>, hues: List<Hue>, at: Offset = Offset(40f, 40f), width: Float = 3f) =
    radii.forEachIndexed { i, r ->
        drawCircle(ink.of(hues[i]), r, at)
        drawCircle(ink.line, r, at, style = Stroke(width))
    }

/** Draws [m] in the 80 by 80 square at the current origin. */
fun DrawScope.motif(m: Motif, ink: HomeInk) {
    when (m) {
        is Motif.Arcs -> rotate(m.turn, Offset(40f, 40f)) { arcs(ink, m.radii, m.hues) }
        is Motif.Rings -> rings(ink, m.radii, m.hues)
        is Motif.Petals -> for (q in 0..3) rotate(q * 90f, Offset(40f, 40f)) { outlined(petal, ink.of(m.hues[q % m.hues.size]), ink.line, 3f) }
        is Motif.Bars -> listOf(8f to 26f, 22f to 52f, 36f to 34f, 50f to 66f, 64f to 42f).forEachIndexed { i, (x, h) ->
            val at = Offset(x, 40f - h / 2)
            drawRoundRect(ink.of(m.hues[i % m.hues.size]), at, Size(9f, h), CornerRadius(4.5f))
            drawRoundRect(ink.line, at, Size(9f, h), CornerRadius(4.5f), style = Stroke(2.5f))
        }
        is Motif.Nodes -> {
            drawPath(branches, ink.line, style = Stroke(4f))
            listOf(Offset(14f, 62f), Offset(40f, 12f), Offset(66f, 62f), Offset(40f, 36f)).forEachIndexed { i, at ->
                drawCircle(ink.of(m.hues[i % m.hues.size]), 8f, at)
                drawCircle(ink.line, 8f, at, style = Stroke(3f))
            }
        }
    }
}

@Composable
fun MotifArt(m: Motif, size: Dp, modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier.size(size)) {
        val s = this.size.width / 80f
        withTransform({ scale(s, s, Offset.Zero) }) { motif(m, ink) }
    }
}

/** Pattern tiles side by side in [columns], with a line between them. */
@Composable
fun MotifCloth(tiles: List<Motif>, columns: Int, modifier: Modifier = Modifier) {
    val ink = homeInk
    val rows = tiles.size / columns
    Canvas(modifier.fillMaxWidth().aspectRatio(columns.toFloat() / rows).background(ink.ground)) {
        val s = size.width / (columns * 80f)
        withTransform({ scale(s, s, Offset.Zero) }) {
            tiles.forEachIndexed { i, m ->
                withTransform({ translate((i % columns) * 80f, (i / columns) * 80f) }) {
                    clipRect(0f, 0f, 80f, 80f) { motif(m, ink) }
                }
            }
            for (c in 1 until columns) drawLine(ink.line, Offset(c * 80f, 0f), Offset(c * 80f, rows * 80f), 3f)
            for (r in 1..rows) {
                val y = r * 80f - if (r == rows) 1.5f else 0f
                drawLine(ink.line, Offset(0f, y), Offset(columns * 80f, y), 3f)
            }
        }
    }
}

/** The strip of patterns on a brand-new home and on a quiet day. */
val cloth: List<Motif> = listOf(
    Motif.Petals(listOf(Hue.MINT, Hue.SUN, Hue.SKY, Hue.PINK)),
    Motif.Bars(listOf(Hue.VIOLET, Hue.CORAL, Hue.MINT, Hue.SKY, Hue.PINK)),
    Motif.Arcs(listOf(80f, 60f, 40f, 20f), listOf(Hue.CORAL, Hue.SUN, Hue.VIOLET, Hue.PINK), 90f),
    Motif.Rings(listOf(38f, 27f, 16f), listOf(Hue.SKY, Hue.VIOLET, Hue.SUN)),
    Motif.Arcs(listOf(80f, 56f, 30f), listOf(Hue.MINT, Hue.VIOLET, Hue.SUN), 180f),
    Motif.Nodes(listOf(Hue.CORAL, Hue.SUN, Hue.VIOLET, Hue.SKY)),
    Motif.Arcs(listOf(80f, 60f, 40f, 20f), listOf(Hue.SKY, Hue.PINK, Hue.SUN, Hue.CORAL), 0f),
    Motif.Petals(listOf(Hue.CORAL, Hue.VIOLET, Hue.SUN, Hue.MINT)),
)

// ------------------------------------------------------------------ the winding line

private val milk = Color(0xFFFFF8F0)
private val joinTall = parse("M146 34C96 36 66 62 92 84S136 116 120 150")
private val joinWide = parse("M56 56C96 14 118 30 132 66S172 124 192 96 208 70 222 72")

private fun DrawScope.rope(p: Path, ink: HomeInk, outer: Float, inner: Float, ends: List<Offset>, knot: Float) {
    drawPath(p, ink.line, style = Stroke(outer, cap = StrokeCap.Round))
    drawPath(p, milk, style = Stroke(inner, cap = StrokeCap.Round))
    ends.forEach {
        drawCircle(milk, knot, it)
        drawCircle(ink.line, knot, it, style = Stroke(3f))
    }
}

/** Two subjects joined by the winding line: the picture on a link's big tile, against the right edge. */
@Composable
fun JoinedArt(modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier) {
        // On a tile made taller by big text the picture stops growing, so it stays off the words.
        val s = min(size.height / 172f, 1.15f * density)
        withTransform({ translate(size.width - 176f * s, 0f); scale(s, s, Offset.Zero) }) {
            withTransform({ translate(182f, -6f); scale(-1f, 1f, Offset.Zero) }) {
                arcs(ink, listOf(92f, 68f, 44f, 22f), listOf(Hue.PINK, Hue.SUN, Hue.CORAL, Hue.PINK))
            }
            rings(ink, listOf(42f, 29f, 15f), listOf(Hue.MINT, Hue.SKY, Hue.SUN), Offset(120f, 150f))
            rope(joinTall, ink, 12f, 5.5f, listOf(Offset(146f, 34f), Offset(120f, 150f)), 9.5f)
        }
    }
}

/** The same picture lying across the top of the tile, for the unfolded phone. */
@Composable
fun JoinedArtWide(modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier) {
        val s = max(size.width / 278f, size.height / 150f)
        withTransform({ translate((size.width - 278f * s) / 2, 0f); scale(s, s, Offset.Zero) }) {
            withTransform({ translate(-6f, -10f) }) {
                arcs(ink, listOf(118f, 86f, 56f, 28f), listOf(Hue.PINK, Hue.SUN, Hue.CORAL, Hue.PINK))
            }
            rings(ink, listOf(54f, 38f, 20f), listOf(Hue.MINT, Hue.SKY, Hue.SUN), Offset(222f, 72f))
            rope(joinWide, ink, 13f, 6f, listOf(Offset(56f, 56f), Offset(222f, 72f)), 11f)
        }
    }
}

/** A quarter rainbow over petals, against the right edge: the big tile on a quiet day. */
@Composable
fun QuietArt(modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier) {
        val s = 1.375f * density
        listOf(
            Motif.Arcs(listOf(80f, 60f, 40f, 20f), listOf(Hue.PINK, Hue.SUN, Hue.CORAL, Hue.PINK), 90f),
            Motif.Petals(listOf(Hue.MINT, Hue.SUN, Hue.SKY, Hue.PINK)),
        ).forEachIndexed { i, m ->
            withTransform({ translate(size.width - 80f * s, i * 80f * s); scale(s, s, Offset.Zero) }) { motif(m, ink) }
        }
    }
}

private val winding = parse("M4 12C14 0 22 0 30 12S48 24 56 12 74 0 82 12 100 24 108 12")

/** How far along a piece is, as the winding line filling up. */
@Composable
fun WindingProgress(fraction: Float, modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier) {
        val s = min(size.width / 112f, size.height / 24f)
        withTransform({ translate(0f, (size.height - 24f * s) / 2); scale(s, s, Offset.Zero) }) {
            drawPath(winding, ink.listenMute.copy(alpha = 0.4f), style = Stroke(5f, cap = StrokeCap.Round))
            val measure = PathMeasure().apply { setPath(winding, false) }
            val done = Path()
            measure.getSegment(0f, measure.length * fraction.coerceIn(0.02f, 1f), done, true)
            drawPath(done, ink.of(Hue.CORAL), style = Stroke(5f, cap = StrokeCap.Round))
        }
    }
}

private val ripple = parse("M2 7C6 0 10 0 13 7S20 14 24 7 31 0 35 7 40 12 42 8")

@Composable
fun Ripple(modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier.size(44.dp, 14.dp)) {
        val s = size.width / 44f
        withTransform({ scale(s, s, Offset.Zero) }) { drawPath(ripple, ink.accent, style = Stroke(3.5f, cap = StrokeCap.Round)) }
    }
}

private val logoGap = parse("M14 40C22 28 32 28 40 46S46 40 52 40C60 28 70 28 76 46S84 42 90 40")
private val logoLine = parse("M14 40C22 28 30 28 36 40S46 50 52 40 66 28 74 40 84 48 90 40")

/** The app's mark, for the top of the rail. */
@Composable
fun VoxLogo(modifier: Modifier = Modifier) {
    val ink = homeInk
    Canvas(modifier.size(50.dp, 40.dp)) {
        val s = size.width / 100f
        withTransform({ scale(s, s, Offset.Zero) }) {
            listOf(
                Triple(8f, 26f, Confetti.Coral), Triple(27f, 56f, Confetti.Sunshine), Triple(46f, 42f, Color(0xFF8A66FF)),
                Triple(65f, 64f, Confetti.Mint), Triple(84f, 34f, Confetti.Sky),
            ).forEach { (x, h, c) -> drawRoundRect(c, Offset(x, 40f - h / 2), Size(12f, h), CornerRadius(6f)) }
            drawPath(logoGap, ink.dock, style = Stroke(10f))
            drawPath(logoLine, milk, style = Stroke(4.5f, cap = StrokeCap.Round))
            listOf(14f, 52f, 90f).forEach { drawCircle(milk, 5.5f, Offset(it, 40f)) }
        }
    }
}

// ------------------------------------------------------------------ a look for each folder

/** A folder tile's color in the light look, and its pattern. */
data class FolderLook(val hue: Hue, val motif: Motif)

object FolderLooks {
    val all: List<FolderLook> = listOf(
        FolderLook(Hue.VIOLET, Motif.Petals(listOf(Hue.MINT, Hue.SUN, Hue.PINK, Hue.SKY))),
        FolderLook(Hue.MINT, Motif.Nodes(listOf(Hue.CORAL, Hue.SUN, Hue.VIOLET, Hue.SKY))),
        FolderLook(Hue.SKY, Motif.Arcs(listOf(78f, 58f, 38f, 18f), listOf(Hue.SUN, Hue.PINK, Hue.VIOLET, Hue.SUN), 180f)),
        FolderLook(Hue.CORAL, Motif.Rings(listOf(39f, 28f, 17f, 8f), listOf(Hue.SUN, Hue.VIOLET, Hue.PINK, Hue.SUN))),
        FolderLook(Hue.SUN, Motif.Bars(listOf(Hue.VIOLET, Hue.CORAL, Hue.MINT, Hue.SKY, Hue.PINK))),
        FolderLook(Hue.PINK, Motif.Arcs(listOf(78f, 58f, 38f, 18f), listOf(Hue.VIOLET, Hue.SUN, Hue.MINT, Hue.VIOLET), 180f)),
        FolderLook(Hue.VIOLET, Motif.Rings(listOf(39f, 28f, 17f, 8f), listOf(Hue.MINT, Hue.SUN, Hue.CORAL, Hue.SKY))),
        FolderLook(Hue.MINT, Motif.Bars(listOf(Hue.SUN, Hue.VIOLET, Hue.CORAL, Hue.PINK, Hue.SKY))),
        FolderLook(Hue.SKY, Motif.Petals(listOf(Hue.SUN, Hue.CORAL, Hue.MINT, Hue.PINK))),
        FolderLook(Hue.CORAL, Motif.Nodes(listOf(Hue.SUN, Hue.SKY, Hue.MINT, Hue.VIOLET))),
        FolderLook(Hue.SUN, Motif.Petals(listOf(Hue.MINT, Hue.CORAL, Hue.PINK, Hue.VIOLET))),
        FolderLook(Hue.PINK, Motif.Rings(listOf(39f, 28f, 17f, 8f), listOf(Hue.SKY, Hue.SUN, Hue.VIOLET, Hue.MINT))),
    )

    /**
     * Which look each folder has. A folder keeps the one it got the first time it was seen, whatever
     * happens to the others; a new folder gets the look the fewest folders have, so neighbors differ.
     * [ids] are all the folders, oldest first; folders that are gone are forgotten.
     */
    fun assign(saved: Map<String, Int>, ids: List<String>, count: Int = all.size): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        ids.forEach { id -> saved[id]?.takeIf { it in 0 until count }?.let { out[id] = it } }
        val used = IntArray(count)
        out.values.forEach { used[it]++ }
        ids.filter { it !in out }.forEach { id ->
            val slot = (0 until count).minBy { used[it] }
            used[slot]++
            out[id] = slot
        }
        return out
    }

    /** [assign], remembered on the phone. */
    fun of(context: android.content.Context, ids: List<String>): Map<String, FolderLook> {
        val prefs = context.getSharedPreferences("folder_looks", android.content.Context.MODE_PRIVATE)
        val saved = prefs.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()
        val now = assign(saved, ids)
        if (now != saved) prefs.edit().clear().apply { now.forEach { (k, v) -> putInt(k, v) } }.apply()
        return now.mapValues { all[it.value] }
    }
}
