package com.emilioeh.voicenotes.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

/*
 * How one page becomes the next, with Cudo's numbers. A card that's tapped grows into its page and
 * the page shrinks back into the same card; between the pages on the bar the old lines fade out and
 * the new ones fade in one after another. Everything else changes at once, as it always did.
 */

// ------------------------------------------------------------------ the cards

/** Where the things that move between pages are on screen: cards that grow into a page, and the shape a recording lands on. */
class Spots {
    private val places = HashMap<String, Array<LayoutCoordinates?>>()
    private var tapped: String? = null

    internal fun put(key: String, at: Array<LayoutCoordinates?>) { places[key] = at }
    internal fun drop(key: String, at: Array<LayoutCoordinates?>) { if (places[key] === at) places.remove(key) }

    /** The card [key] was tapped: the page that opens next grows out of it. */
    fun tap(key: String) { tapped = key }
    internal fun take(): String? = tapped.also { tapped = null }

    /** Where [key] is now, or null if it isn't on screen. */
    internal fun rect(key: String?): Rect? {
        val c = places[key]?.get(0)?.takeIf { it.isAttached } ?: return null
        return Rect(c.localToRoot(Offset.Zero), c.localToRoot(Offset(c.size.width.toFloat(), c.size.height.toFloat())))
    }
}

val LocalSpots = staticCompositionLocalOf { Spots() }

/** Says where this is on screen under the name [key] (see [Spots]). */
@Composable
fun Modifier.spot(key: String): Modifier {
    val spots = LocalSpots.current
    val at = remember(key) { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(key, spots) {
        spots.put(key, at)
        onDispose { spots.drop(key, at) }
    }
    return this.onGloballyPositioned { at[0] = it }
}

// ------------------------------------------------------------------ the pages

/** The clock of a page's lines fading in after the old ones have gone (the guide's section switch). */
@androidx.compose.runtime.Stable
internal class Arrive {
    val clock = Animatable(0f)
    /** Line [i]: 150 ms each, 30 apart, the first once the highlight is most of the way over. */
    fun line(i: Int): Float = easeOut((clock.value - 112f - 30f * minOf(i, 6)) / 150f)
    val done get() = clock.value >= LENGTH

    companion object { const val LENGTH = 450f }
}

/** Set around a page whose lines are fading in. */
internal val LocalArrive = compositionLocalOf<Arrive?> { null }

internal class Page(val key: String, val screen: Screen, val card: String?, start: Float, val arrive: Arrive? = null, val veil: Boolean = false) {
    /** 0 is the card, 1 the whole page. */
    val grow = Animatable(start)
    val out = Animatable(1f)
    // State, so the page's own box hears of it even when nothing else about it changed.
    var leaving by mutableStateOf(false)
    var fading by mutableStateOf(false)
    /** Where the page's own area is, and where its card was last seen. */
    var place: LayoutCoordinates? = null
    var from: Rect? = null
}

/** The pages on screen, lowest first: usually one, two while one becomes the other. */
@androidx.compose.runtime.Stable
internal class Pages(private val spots: Spots) {
    var all: List<Page> by mutableStateOf(emptyList())
        private set
    private var last: List<Screen> = emptyList()
    /** Goes up when a move ends and a page can go. */
    var ended by mutableIntStateOf(0)
        private set

    /** Brings the pages in line with [stack]. Called while composing, before the pages are read. */
    fun follow(stack: List<Screen>, still: Boolean) {
        Trail.add("follow $stack last $last same ${stack == last} all ${all.map { it.key }}")
        if (stack == last) return
        val old = last
        last = stack
        val card = spots.take()
        val key = keyOf(stack, stack.lastIndex)
        val top = all.lastOrNull { !it.leaving && !it.fading }
        val back = all.firstOrNull { it.key == key }
        val screen = stack.last()
        if (still || top == null) { all = listOf(Page(key, screen, card, 1f)); return }
        val pushed = stack.size == old.size + 1 && stack.dropLast(1) == old
        val popped = old.size == stack.size + 1 && old.dropLast(1) == stack
        all = when {
            // Still on screen underneath (or on its way out): the move turns round where it is.
            back != null -> {
                back.leaving = false
                back.fading = false
                val above = all.drop(all.indexOf(back) + 1).filter { it.card != null }
                above.forEach { it.leaving = true }
                all.take(all.indexOf(back)) + back + above
            }
            // A page of the bar can't sit on top of one that covers it.
            pushed && card != null && (!screen.hasBar || top.screen.hasBar) -> all.filter { !it.leaving && !it.fading } + Page(key, screen, card, 0f)
            popped && top.card != null && (!top.screen.hasBar || screen.hasBar) -> {
                top.leaving = true
                listOf(Page(key, screen, null, 1f), top)
            }
            screen is Screen.Detail && top.screen == Screen.Recorder -> listOf(top, Page(key, screen, null, 0f, veil = true))
            screen.hasBar && top.screen.hasBar -> {
                top.fading = true
                listOf(top, Page(key, screen, null, 1f, Arrive()))
            }
            else -> listOf(Page(key, screen, null, 1f))
        }
    }

    /** [p] covers everything now: what's under it can go. */
    fun covers(p: Page) {
        val i = all.indexOf(p)
        if (i <= 0 || p.leaving) return
        all = all.drop(i)
        ended++
    }

    fun gone(p: Page) {
        if (p !in all || !(p.leaving || p.fading)) return
        all = all - p
        ended++
    }

    companion object {
        fun keyOf(stack: List<Screen>, i: Int) = "$i ${stack[i]}"
    }
}

/** A page with its move. [backdrop] is drawn behind it while it's smaller than the screen. */
@Composable
internal fun PageBox(p: Page, pages: Pages, content: @Composable () -> Unit) {
    val spots = LocalSpots.current
    val look = LocalLook.current
    val drift = LocalDrift.current
    pages.ended // read, so a page that's covered or gone is let go
    val leaving = p.leaving
    val fading = p.fading
    LaunchedEffect(p, leaving, fading) {
        when {
            leaving -> { p.grow.animateTo(0f, tween(250, easing = FastOutSlowInEasing)); pages.gone(p) }
            fading -> { p.out.animateTo(0f, tween(90, easing = { easeIn(it) })); pages.gone(p) }
            else -> {
                if (p.out.value < 1f) p.out.snapTo(1f)
                if (p.grow.value < 1f) {
                    if (p.veil) p.grow.animateTo(1f, tween(240, easing = LinearEasing))
                    else p.grow.animateTo(1f, spring(PANEL_DAMPING, PANEL_STIFFNESS, 0.0005f)) { if (value >= 0.999f) pages.covers(p) }
                    pages.covers(p)
                }
                p.arrive?.let { if (!it.done) it.clock.animateTo(Arrive.LENGTH, tween((Arrive.LENGTH - it.clock.value).toInt(), easing = LinearEasing)) }
            }
        }
    }
    val alone = pages.all.first() === p
    // The page underneath stays still and goes darker.
    if (!alone && !p.veil && p.card != null) Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = (p.grow.value * 0.4f).coerceIn(0f, 0.4f) }.background(Color.Black)
            .then(if (leaving) Modifier else Modifier.eatTouches()),
    )
    Box(
        Modifier.fillMaxSize().onGloballyPositioned { p.place = it }
            .graphicsLayer {
                alpha = p.out.value
                val g = p.grow.value
                if (g >= 0.999f && g < 1.0001f || p.arrive != null) return@graphicsLayer
                if (p.veil) { alpha = g; return@graphicsLayer }
                val w = size.width
                val h = size.height
                val o = p.place?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
                val card = (spots.rect(p.card)?.translate(-o) ?: p.from ?: Rect(w * 0.1f, h * 0.35f, w * 0.9f, h * 0.55f)).also { p.from = it }
                val s0 = (card.width / w).coerceIn(0.05f, 1f)
                val s = lerpF(s0, 1f, g)
                val tall = lerpF((card.height / s0).coerceAtMost(h), h, g)
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = s
                scaleY = s
                translationX = card.left * (1f - g)
                translationY = card.top * (1f - g)
                shape = Band(tall, CARD_CORNER.toPx() / s * (1f - g).coerceIn(0f, 1f))
                clip = g < 1f
                alpha = ((g - 0.05f) / 0.35f).coerceIn(0f, 1f)
            }
            .drawBehind {
                if (alone || p.arrive != null) return@drawBehind
                // The same canvas and orbs as behind everything, so nothing changes when the page takes over.
                drawRect(look.canvas)
                val at = p.place?.takeIf { it.isAttached } ?: return@drawBehind
                val o = at.positionInRoot()
                translate(-o.x, -o.y) { drawOrbs(look.orbs, drift.value, 0f, at.findRootCoordinates().size.toSize()) }
            },
    ) {
        CompositionLocalProvider(LocalArrive provides p.arrive, content = content)
        if (leaving || fading) Box(Modifier.fillMaxSize().eatTouches())
    }
}

private val CARD_CORNER = 24.dp

private fun Modifier.eatTouches() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
}

/** The part of a growing page that shows: from its top, [tall] high, with round corners. */
private class Band(val tall: Float, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(0f, 0f, size.width, tall, CornerRadius(radius)))
}

// ------------------------------------------------------------------ lines that fade in one by one

/** One line of an arriving page. */
internal fun Modifier.arrives(a: Arrive?, i: Int): Modifier = if (a == null) this else graphicsLayer { alpha = a.line(i) }

/** A list whose lines fade in one after another when the page has just been switched to. */
internal class ArrivingList(private val base: LazyListScope, private val arrive: Arrive, private var next: Int) : LazyListScope by base {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        val i = next++
        base.item(key, contentType) { Box(Modifier.arrives(this@ArrivingList.arrive, i), propagateMinConstraints = true) { content() } }
    }

    override fun items(count: Int, key: ((index: Int) -> Any)?, contentType: (index: Int) -> Any?, itemContent: @Composable LazyItemScope.(index: Int) -> Unit) {
        val first = next
        next += count
        base.items(count, key, contentType) { k -> Box(Modifier.arrives(this@ArrivingList.arrive, first + k), propagateMinConstraints = true) { itemContent(k) } }
    }
}

// ------------------------------------------------------------------ what a page showed last

/**
 * Like produceState, but starts from what the page showed the last time it was open, so a page
 * that's gone back to is whole from its first frame and the card its page shrinks into is there.
 */
@Composable
internal fun <T> produceKept(vm: AppViewModel, name: String, initial: T, vararg keys: Any?, producer: suspend () -> T): State<T> {
    @Suppress("UNCHECKED_CAST")
    val start = remember(name) { if (vm.kept.containsKey(name)) vm.kept[name] as T else initial }
    return produceState(start, *keys, name) {
        val v = producer()
        vm.kept[name] = v
        value = v
    }
}

object Trail {
    val log = java.util.concurrent.ConcurrentLinkedQueue<String>()
    fun add(t: String) { log.add("${System.currentTimeMillis() % 1000000} ${Thread.currentThread().name.take(12)} $t"); while (log.size > 30) log.poll() }
}
