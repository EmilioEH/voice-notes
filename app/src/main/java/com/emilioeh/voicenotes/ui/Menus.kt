package com.emilioeh.voicenotes.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/*
 * Cudo's menu (Motion.kt): the box grows out of the button on the panel spring and its lines fade in
 * 30 ms apart; closing, the lines go first, then the box shrinks back into the button.
 */

/** The clock and size of an opening box. */
internal class Reveal {
    val grow = Animatable(0f)
    val clock = Animatable(0f)
    var closing by mutableStateOf(false)

    /** Line [i] fades in over 150 ms, from 80 ms in and 30 ms after the line before. */
    fun row(i: Int): Float = if (!closing) easeOut((clock.value - 80f - 30f * minOf(i, 6)) / 150f) else 1f - cl(clock.value / 100f)

    /** The box shows over the first 50 ms, so it doesn't cover the button it grows from. */
    fun box(): Float = if (!closing) cl(clock.value / 50f) else 1f - cl((clock.value - 200f) / 50f)
}

@Composable
private fun rememberReveal(open: Boolean, onGone: () -> Unit): Reveal {
    val r = remember { Reveal() }
    val still = animationsOff()
    LaunchedEffect(open) {
        if (open) {
            // Opened again on its way out: go on from where it is.
            val at = if (r.closing) 0f else r.clock.value
            r.closing = false
            if (still) { r.grow.snapTo(1f); r.clock.snapTo(1000f) } else {
                r.clock.snapTo(if (r.grow.value > 0f) maxOf(50f, at) else 0f)
                coroutineScope {
                    launch { r.grow.animateTo(1f, spring(PANEL_DAMPING, PANEL_STIFFNESS, 0.0005f)) }
                    r.clock.animateTo(500f, tween((500 - r.clock.value).toInt(), easing = LinearEasing))
                }
            }
        } else {
            if (r.grow.value > 0f) {
                r.closing = true
                r.clock.snapTo(0f)
                if (still) r.grow.snapTo(0f) else coroutineScope {
                    launch { r.clock.animateTo(260f, tween(260, easing = LinearEasing)) }
                    r.grow.animateTo(0f, tween(200, delayMillis = 50, easing = FastOutSlowInEasing))
                }
            }
            onGone()
        }
    }
    return r
}

/** A rounded box inside the layer, from the small box at the button to the whole layer. */
private class RevealShape(val l: Float, val t: Float, val r: Float, val b: Float, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(l, t, r, b, CornerRadius(radius)))
}

private fun Modifier.reveal(r: Reveal, originX: () -> Float, originY: () -> Float, corner: Dp, small: Dp = 40.dp): Modifier = graphicsLayer {
    val g = r.grow.value
    val w = size.width
    val h = size.height
    val s = small.toPx()
    val ox = (originX() * w).coerceIn(s / 2, (w - s / 2).coerceAtLeast(s / 2))
    val oy = (originY() * h).coerceIn(s / 2, (h - s / 2).coerceAtLeast(s / 2))
    val left = (ox - s / 2) * (1f - g)
    val top = (oy - s / 2) * (1f - g)
    val right = lerpF(ox + s / 2, w, g)
    val bottom = lerpF(oy + s / 2, h, g)
    shape = RevealShape(left, top, right, bottom, minOf(corner.toPx(), (bottom - top) / 2f, (right - left) / 2f).coerceAtLeast(0f))
    clip = true
    alpha = r.box()
    shadowElevation = MenuDefaults.ShadowElevation.toPx() * r.box()
}

/** Its children top to bottom, all as wide as the widest, each fading in by its place in line. */
@Composable
private fun RevealColumn(r: Reveal, modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { parts, c ->
        val least = 112.dp.roundToPx()
        val most = maxOf(least, minOf(280.dp.roundToPx(), c.maxWidth))
        val w = (parts.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0).coerceIn(least, most)
        val placed = parts.map { it.measure(Constraints(minWidth = w, maxWidth = w)) }
        layout(w, placed.sumOf { it.height }) {
            var y = 0
            placed.forEachIndexed { i, p ->
                p.placeWithLayer(0, y) { alpha = r.row(i) }
                y += p.height
            }
        }
    }
}

/** Under its button (or above it near the bottom), and notes where in the menu the button sits. */
private class UnderButton(val origin: FloatArray, val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val w = popupContentSize.width
        val h = popupContentSize.height
        var x = anchorBounds.left
        if (x + w > windowSize.width) x = (anchorBounds.right - w).coerceAtLeast(0)
        var y = anchorBounds.bottom
        if (y + h > windowSize.height - gap) y = (anchorBounds.top - h).coerceAtLeast(gap)
        if (w > 0) origin[0] = ((anchorBounds.center.x - x).toFloat() / w).coerceIn(0f, 1f)
        if (h > 0) origin[1] = ((anchorBounds.center.y - y).toFloat() / h).coerceIn(0f, 1f)
        return IntOffset(x, y)
    }
}

/** Used like Material's DropdownMenu, with the same place, size and lines. */
@Composable
internal fun GrowMenu(expanded: Boolean, onDismissRequest: () -> Unit, corner: Dp, color: Color, content: @Composable () -> Unit) {
    var lingering by remember { mutableStateOf(false) }
    val r = rememberReveal(expanded) { lingering = false }
    LaunchedEffect(expanded) { if (expanded) lingering = true }
    if (!expanded && !lingering) return
    val origin = remember { floatArrayOf(0f, 0f) }
    val gap = with(LocalDensity.current) { 48.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(gap) { UnderButton(origin, gap) },
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = expanded),
    ) {
        Surface(Modifier.reveal(r, { origin[0] }, { origin[1] }, corner), color = color, tonalElevation = MenuDefaults.TonalElevation) {
            RevealColumn(r, Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp), content)
        }
    }
}
