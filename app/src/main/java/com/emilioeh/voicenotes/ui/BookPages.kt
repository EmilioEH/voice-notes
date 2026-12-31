package com.emilioeh.voicenotes.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.Kept
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.listen.Paging
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Span
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The text as an open book: two pages side by side on an open phone, turned by a swipe, a finger that drags the
 * page, or a tap on an edge. Lines are the same lines as in the scrolling text, cut into pages (see Paging).
 */

/** Room beside the text on the outside, where a tap turns the page; from the text to the fold; and under it. */
private val EDGE = 46.dp
private val SPINE = 28.dp
private val UNDER = 58.dp
private val OVER = 8.dp

/** Whether two pages fit: a column holds about eight words, and enough lines to be worth turning. */
@Composable
internal fun roomForTwo(width: Dp, height: Dp, size: Int): Boolean {
    val column = (width / 2) - EDGE - SPINE
    val letter = with(LocalDensity.current) { size.dp * fontScale }
    return column >= 230.dp && column >= letter * 9.5f && height >= 300.dp
}

/** Two facing pages: number [at] of part [part] of the piece. */
internal data class Spread(val part: Int, val at: Int)

/**
 * The piece laid out at one size: its parts, each cut into pages when it's first needed. In a book a part is a
 * chapter, which starts on the left page; anything else is one part.
 */
private class Book(
    val read: Read, val p: ListenState, val firsts: IntArray, val wide: Int, val high: Float, val above: Float,
    val body: TextStyle, val title: TextStyle, val gap: Float, val titleGap: Float,
    val isTitle: (Int) -> Boolean, private val measurer: () -> TextMeasurer,
) {
    class Part(val pages: List<List<Paging.Piece>>) { val spreads: Int get() = (pages.size + 1) / 2 }

    private val parts: List<IntRange> = run {
        val n = read.blocks.size
        val at = mutableListOf(0)
        var words = 0
        for (b in 0 until n) {
            val starts = read.contents != null && firsts[b + 1] > firsts[b] && p.starts.getOrElse(firsts[b]) { false }
            // A page with only a few words on it (a dedication, "Part one") runs on into what follows.
            if (starts && b > at.last() && words >= 120) { at += b; words = 0 }
            words += read.blocks[b].text.length / 6
        }
        at.mapIndexed { i, a -> a until (at.getOrNull(i + 1) ?: n) }
    }
    private val laid = java.util.concurrent.ConcurrentHashMap<Int, Part>()
    private val one = Mutex()
    private val mine by lazy { measurer() }
    private val near = object : LinkedHashMap<Int, TextLayoutResult>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, TextLayoutResult>) = size > 90
    }

    private fun measure(m: TextMeasurer, b: Int) = m.measure(read.blocks[b].text, if (isTitle(b)) title else body, constraints = Constraints(maxWidth = wide))

    /** Paragraph [b] laid out. Only the ones near the open pages are kept. */
    fun layout(b: Int): TextLayoutResult = near.getOrPut(b) { measure(mine, b) }

    fun partOf(block: Int) = parts.indexOfLast { block >= it.first }.coerceAtLeast(0)
    fun part(i: Int): Part? = laid[i]

    /** Lays part [i] out, away from the screen's own work: a long chapter takes a moment. */
    suspend fun need(i: Int): Part? {
        if (i !in parts.indices) return null
        laid[i]?.let { return it }
        return one.withLock {
            laid[i] ?: withContext(Dispatchers.Default) {
                val t0 = System.currentTimeMillis()
                val all = parts[i].filter { read.blocks[it].text.isNotBlank() }
                // A few at once: a chapter of a hundred paragraphs is laid out before its first page can be shown.
                val paras = all.chunked(maxOf(8, (all.size + 3) / 4)).map { some ->
                    async {
                        val m = measurer()
                        some.map { b ->
                            val l = measure(m, b)
                            Paging.Para(b, FloatArray(l.lineCount + 1) { k -> if (k < l.lineCount) l.getLineTop(k) else l.getLineBottom(k - 1) }, if (isTitle(b)) titleGap else 0f, gap, isTitle(b))
                        }
                    }
                }.awaitAll().flatten()
                android.util.Log.i("VoiceNotesE2E", "pages: part $i, ${all.size} paragraphs in ${System.currentTimeMillis() - t0} ms")
                Part(Paging.cut(paras, high, if (i == 0) above.coerceAtMost(high) else 0f))
            }.also { laid[i] = it }
        }
    }

    /** The pages before or after [s]; null at either end, or when that part isn't laid out yet. */
    fun beside(s: Spread, by: Int): Spread? {
        val here = laid[s.part] ?: return null
        if (s.at + by in 0 until here.spreads) return Spread(s.part, s.at + by)
        val there = laid[s.part + by] ?: return null
        return Spread(s.part + by, if (by > 0) 0 else there.spreads - 1)
    }
    fun ends(s: Spread, by: Int): Boolean = s.part + by !in parts.indices && laid[s.part]?.let { s.at + by !in 0 until it.spreads } == true

    fun page(s: Spread, right: Boolean): List<Paging.Piece> = laid[s.part]?.pages?.getOrNull(s.at * 2 + if (right) 1 else 0).orEmpty()

    /** The pages that hold [letter] of paragraph [b]. */
    suspend fun holding(b: Int, letter: Int): Spread {
        val i = partOf(b)
        val part = need(i) ?: return Spread(0, 0)
        val l = layout(b)
        val line = if (letter < l.layoutInput.text.length) l.getLineForOffset(letter) else 0
        val at = part.pages.indexOfFirst { page -> page.any { it.block == b && line in it.from until it.to } }
            .let { if (it >= 0) it else part.pages.indexOfFirst { page -> page.any { it.block >= b } }.coerceAtLeast(0) }
        return Spread(i, at / 2)
    }
}

/** A page in the air, between the spread it comes [from] and the one it goes to. */
private data class Leaf(val from: Spread, val to: Spread)

/** What's open: a book at its size, and where. They change together, so no page is ever drawn with another size's lines. */
private data class Open(val book: Book, val at: Spread)

@Composable
internal fun BookPages(
    vm: AppViewModel, read: Read, p: ListenState, type: ReadingType, jump: Jump?, start: Int, going: Int?, onGone: () -> Unit,
    kept: List<Kept>, pick: Pick?, width: Dp, height: Dp,
    onPlace: (Int) -> Unit, onMove: () -> Unit, onPick: (Pick) -> Unit, onStretch: (Span) -> Unit, onPull: (Boolean) -> Unit,
    held: Span?, onHold: (HeldWord, Span) -> Unit,
    /** The picked words are low on the page, where what to do with them would cover them. */
    onLow: (Boolean) -> Unit,
    /** A page was turned by hand. */
    onTurn: () -> Unit,
) {
    val firsts = remember(p) { firstSentences(read, p) }
    val starts = remember(p) { HashMap<Int, IntArray>() }
    fun startsOf(b: Int) = starts.getOrPut(b) { sentenceStarts(read, p, firsts, b) }
    val found = remember(read.id, jump) { jump?.let { foundBlocks(read.blocks, it) } }
    val body = type.body()
    val title = type.heading()
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    val direction = LocalLayoutDirection.current
    val half = with(density) { width.toPx() } / 2
    val edge = with(density) { EDGE.toPx() }
    val spine = with(density) { SPINE.toPx() }
    val over = with(density) { OVER.toPx() }
    val wide = (half - edge - spine).toInt()
    val high = with(density) { (height - OVER - UNDER).toPx() }

    // The title and what's said about the piece stand above the text on its first page, as tall as they are.
    var above by remember(read.id) { mutableIntStateOf(-1) }
    var open by remember(p) { mutableStateOf<Open?>(null) }
    val shown = open
    val placeNow by rememberUpdatedState(start)
    val pickNow by rememberUpdatedState(pick)
    var lit by remember { mutableIntStateOf(-1) }

    var leaf by remember(p) { mutableStateOf<Leaf?>(null) }
    // How far it's turned: 0 lies on the right, 1 on the left.
    val turned = remember(p) { Animatable(0f).also { it.updateBounds(0f, 1f) } }

    suspend fun spreadOf(b: Book, sentence: Int): Spread {
        val s = sentence.coerceIn(0, maxOf(0, p.sentences.size - 1))
        if (s <= 0 || p.sentences.isEmpty()) { b.need(0); return Spread(0, 0) }
        val block = p.paragraphs[s]
        return b.holding(block, startsOf(block).getOrElse(s - firsts[block]) { 0 })
    }

    // Laid out again for a new size, font, or room, open at the same words. What was there stays until it's ready.
    LaunchedEffect(p, type, body, title, wide, high, above) {
        if (above < 0 || wide <= 0 || high <= 0) return@LaunchedEffect
        // The room changes in steps while something above the pages opens or closes.
        if (open != null && open?.book?.high != high) delay(90)
        val isTitle = { b: Int -> read.blocks[b].heading || firsts[b + 1] > firsts[b] && p.headings.getOrElse(firsts[b]) { false } }
        val b = with(density) {
            // The usual head room of a title in the scrolling text, and the room after it.
            Book(read, p, firsts, wide, high, above.toFloat(), body, title, type.gap.toPx(), 12.dp.toPx(), isTitle) { TextMeasurer(fonts, density, direction, 0) }
        }
        val first = open == null
        val from = if (first) found?.let { firsts[it.first] } ?: start else placeNow
        val at = spreadOf(b, from)
        leaf = null
        open = Open(b, at)
        if (first) {
            if (found != null) onPlace(from)
            else if (from > 0) launch { lit = from; delay(SHOW_PLACE_MS); if (lit == from) lit = -1 }
        }
    }
    // The chapters next to this one, so the page that leads there turns like any other.
    LaunchedEffect(shown?.book, shown?.at?.part) {
        val o = shown ?: return@LaunchedEffect
        o.book.need(o.at.part + 1)
        o.book.need(o.at.part - 1)
    }

    /** The first sentence that starts on the open pages, or else the one that runs over them. */
    fun top(o: Open): Int {
        if (o.at == Spread(0, 0)) return 0
        val pieces = o.book.page(o.at, false) + o.book.page(o.at, true)
        for (q in pieces) {
            if (firsts[q.block + 1] == firsts[q.block]) continue
            val l = o.book.layout(q.block)
            val from = l.getLineStart(q.from)
            val to = l.getLineEnd(q.to - 1)
            startsOf(q.block).indexOfFirst { it in from until maxOf(to, from + 1) }.takeIf { it >= 0 }?.let { return firsts[q.block] + it }
        }
        val q = pieces.firstOrNull() ?: return placeNow
        val from = o.book.layout(q.block).getLineStart(q.from)
        return firsts[q.block] + startsOf(q.block).indexOfLast { it <= from }.coerceAtLeast(0)
    }

    /** Where line [line] of paragraph [b] is on the open pages: its page's text corner, less what of the paragraph is above. */
    fun corner(o: Open, b: Int, line: Int): Offset? {
        for (right in listOf(false, true)) for (q in o.book.page(o.at, right)) if (q.block == b && line in q.from until q.to)
            return Offset(if (right) half + spine else edge, over + q.y - o.book.layout(b).getLineTop(q.from))
        return null
    }

    fun edgeOf(s: Span, first: Boolean): Rect? {
        val o = open ?: return null
        val b = if (first) s.from else s.to
        val l = o.book.layout(b)
        if (l.layoutInput.text.isEmpty()) return null
        val r = endOf(l, s, first)
        return corner(o, b, l.getLineForOffset((if (first) s.start else s.end - 1).coerceIn(0, l.layoutInput.text.length - 1)))?.let { r.translate(it) }
    }

    fun touches(o: Open, s: Span): Boolean = listOf(false, true).any { right ->
        o.book.page(o.at, right).any { q ->
            val l = o.book.layout(q.block)
            s.inBlock(q.block, l.layoutInput.text.length)?.let { it.first < l.getLineEnd(q.to - 1) && it.last >= l.getLineStart(q.from) } == true
        }
    }

    /** The paragraph and letter at [pos], or the nearest ones on that page. */
    fun letterAt(pos: Offset): Pair<Int, Int>? {
        val o = open ?: return null
        val right = pos.x >= half
        val page = o.book.page(o.at, right).ifEmpty { return null }
        val y = pos.y - over
        val q = page.lastOrNull { it.y <= y } ?: page.first()
        val l = o.book.layout(q.block)
        val inside = (y - q.y).coerceIn(0f, q.height - 1f) + l.getLineTop(q.from)
        return q.block to l.getOffsetForPosition(Offset(pos.x - (if (right) half + spine else edge), inside))
    }

    // ---------------------------------------------------------------- turning
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    /** The pages open now are [to]'s: that's where they are in the book, while the page is still in the air. */
    fun arrive(to: Spread) {
        val o = open ?: return
        if (o.at == to) return
        val now = Open(o.book, to)
        open = now
        lit = -1
        onTurn()
        // Words that run on over the page stay picked.
        if (pickNow?.let { touches(now, it.span) } != true) onPlace(top(now))
    }

    fun land(on: Float, speed: Float = 0f) {
        scope.launch {
            turned.animateTo(on, spring(dampingRatio = 0.92f, stiffness = 190f, visibilityThreshold = 0.002f), speed)
            leaf = null
        }
    }

    fun turn(by: Int) {
        scope.launch {
            val o = open ?: return@launch
            o.book.need(o.at.part + by)
            val to = o.book.beside(o.at, by) ?: return@launch
            val l = leaf
            // Turned back while it's still in the air, the same page goes back from where it is.
            if (l == null || to != l.from && to != l.to || l.from != o.at && l.to != o.at) {
                turned.snapTo(if (by > 0) 0f else 1f)
                leaf = if (by > 0) Leaf(o.at, to) else Leaf(to, o.at)
            }
            arrive(to)
            land(if (by > 0) 1f else 0f)
        }
    }
    val turnNow by rememberUpdatedState { by: Int -> turn(by) }

    // The picked words while one of their ends is dragged.
    var stretched by remember { mutableStateOf<Span?>(null) }
    var pulling by remember { mutableStateOf(false) }
    LaunchedEffect(pulling) { onPull(pulling) }

    // Pages turned with words still picked kept the place where it was: once they're let go, it's here.
    LaunchedEffect(pick == null) {
        val o = open ?: return@LaunchedEffect
        if (pick == null && going == null && spreadOf(o.book, placeNow) != o.at && open == o) onPlace(top(o))
    }

    LaunchedEffect(going) {
        val g = going ?: return@LaunchedEffect
        val o = open ?: return@LaunchedEffect
        val at = spreadOf(o.book, g)
        turned.snapTo(0f)
        leaf = null
        open = Open(o.book, at)
        lit = g
        onGone()
    }
    val bar = with(density) { 112.dp.toPx() }
    val all = with(density) { height.toPx() }
    LaunchedEffect(pick?.span, shown) {
        val s = pick?.span ?: return@LaunchedEffect
        val bottom = edgeOf(s, false)?.bottom ?: all
        val top = edgeOf(s, true)?.top ?: 0f
        onLow(bottom > all - bar && top > bar)
    }

    val tap by rememberUpdatedState { pos: Offset ->
        val o = open
        val at = letterAt(pos)
        if (o != null && at != null && firsts[at.first + 1] > firsts[at.first]) {
            val now = pickNow
            if (now != null && now.span.holds(at.first, at.second)) onPlace(placeNow)
            else onPick(lineAt(read, kept, startsOf(at.first), at.first, at.second))
        }
    }
    val where = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val hold by rememberUpdatedState { pos: Offset ->
        val o = open
        val at = letterAt(pos)
        val here = where[0]?.takeIf { it.isAttached }
        if (o != null && at != null && here != null) wordHeld(read, p, firsts, startsOf(at.first), at.first, at.second)?.let { (word, before, spot, span) ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            val l = o.book.layout(at.first)
            val box = lineRects(l, span.start, span.end).firstOrNull() ?: Rect.Zero
            val from = corner(o, at.first, l.getLineForOffset(span.start)) ?: Offset.Zero
            onHold(HeldWord(word, before, spot, box.translate(from + here.positionInWindow())), span)
        }
    }

    Box(
        Modifier.fillMaxSize().testTag("reading").onGloballyPositioned { where[0] = it }
            .pointerInput(p, half) {
                val speed = VelocityTracker()
                // Where the free edge of the page is, from 1 at the right end to -1 at the left.
                var free = 0f
                var mine: Leaf? = null
                fun end(vx: Float) {
                    val l = mine ?: return
                    mine = null
                    val fast = vx / half
                    val back = open?.at == l.to
                    val left = if (abs(fast) > 0.9f) fast < 0 else if (back) free < -0.3f else free < 0.3f
                    arrive(if (left) l.to else l.from)
                    val slope = PI.toFloat() * sqrt((1 - free * free).coerceAtLeast(0.02f))
                    land(if (left) 1f else 0f, (-fast / slope).coerceIn(-9f, 9f))
                }
                detectHorizontalDragGestures(
                    onDragStart = { speed.resetTracking(); mine = null },
                    onDragEnd = { end(speed.calculateVelocity().x) },
                    onDragCancel = { end(0f) },
                ) { change, by ->
                    speed.addPointerInputChange(change)
                    val o = open ?: return@detectHorizontalDragGestures
                    if (mine == null) {
                        if (by == 0f) return@detectHorizontalDragGestures
                        val l = leaf
                        // Pulled back, the page in the air is caught. Swiped on, it lies down at once and the next one lifts.
                        val on = l != null && (if (by < 0) o.at == l.to else o.at == l.from) && o.book.beside(o.at, if (by < 0) 1 else -1) != null
                        if (l != null && !on) { mine = l; free = cos(PI.toFloat() * turned.value) }
                        else {
                            val to = o.book.beside(o.at, if (by < 0) 1 else -1) ?: return@detectHorizontalDragGestures
                            mine = if (by < 0) Leaf(o.at, to) else Leaf(to, o.at)
                            free = if (by < 0) 1f else -1f
                        }
                    }
                    change.consume()
                    free = (free + by / half).coerceIn(-1f, 1f)
                    val at = acos(free) / PI.toFloat()
                    val l = mine
                    scope.launch { turned.snapTo(at); leaf = l }
                }
            }
            .pointerInput(p) { detectTapGestures(onLongPress = { hold(it) }) { tap(it) } },
    ) {
        // Drawn once unseen, to know how much of the first page it takes.
        if (above < 0) Box(Modifier.offset(EDGE, OVER).width(with(density) { wide.toDp() }).heightIn(max = with(density) { high.toDp() }).alpha(0f).clearAndSetSemantics { }.onSizeChanged { above = it.height }) { ReadingHead(vm, read, onMove) }
        if (shown == null) {
            Text(
                "Getting the page ready…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).testTag("reading-wait"),
            )
            return@Box
        }
        val l = leaf
        val look = LocalLook.current
        val span = stretched ?: pick?.span
        val pages = if (l == null) listOf(shown.at to false, shown.at to true) else listOf(l.from to false, l.to to true, l.from to true, l.to to false)
        for ((at, right) in pages) key(at, right) {
            val role = when {
                l == null -> Face.LIES
                at == l.from && !right -> Face.LEFT_UNDER
                at == l.to && right -> Face.RIGHT_UNDER
                right -> Face.FRONT
                else -> Face.BACK
            }
            Box(
                Modifier.offset { IntOffset(if (right) half.roundToInt() else 0, 0) }.width(width / 2).fillMaxHeight()
                    .then(if (l == null) Modifier else Modifier.clearAndSetSemantics { })
                    .drawWithContent { turning(role, turned.value, look.dark) }
                    // In the air a page is a picture of itself, so turning it doesn't set its letters again every frame.
                    .graphicsLayer { compositingStrategy = if (role == Face.FRONT || role == Face.BACK) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
                    .testTag(if (right) "page-right" else "page-left"),
            ) {
                Box(Modifier.padding(start = if (right) SPINE else EDGE, top = OVER)) {
                    if (at == Spread(0, 0) && !right) Box(
                        Modifier.width(with(density) { wide.toDp() }).heightIn(max = with(density) { high.toDp() }).verticalScroll(rememberScrollState())
                            .onSizeChanged { if (l == null) above = it.height },
                    ) { ReadingHead(vm, read, onMove) }
                    for (q in shown.book.page(at, right)) key(q.block) {
                        PieceOfText(shown.book, q, read, kept, pick, span, held, if (pick == null) lit else -1, firsts, startsOf(q.block), found)
                    }
                }
            }
        }
        // The fold between the pages, only a breath of a shade.
        Spacer(
            Modifier.align(Alignment.TopCenter).width(SPINE).fillMaxHeight().drawBehind {
                val dark = Color.Black.copy(alpha = if (look.dark) 0.22f else 0.05f)
                softTop(0f, size.width) { a -> Brush.horizontalGradient(0f to Color.Transparent, 0.5f to dark.copy(alpha = dark.alpha * a), 1f to Color.Transparent) }
            },
        )
        for (by in listOf(-1, 1)) if (!shown.book.ends(shown.at, by)) TurnEdge(by) { turnNow(by) }
        if (pick != null && l == null) for (first in listOf(true, false)) key(first) {
            StretchEnd(
                first, type.line, where = { (stretched ?: pickNow?.span)?.let { edgeOf(it, first) } },
                onStart = { stretched = pickNow?.span; pulling = true },
                onMove = { at ->
                    val s = stretched
                    val to = letterAt(at)
                    if (s != null && to != null) {
                        val next = Marks.drag(read.blocks, s, first, to.first, if (first) to.second else to.second - 1)
                        if (next != s) { stretched = next; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                    }
                },
                onEnd = {
                    val s = stretched
                    pulling = false
                    if (s != null && s != pickNow?.span) onStretch(s)
                    stretched = null
                },
                onTap = { at -> tap(at) },
            )
        }
    }
}

/** Lines of one paragraph on a page, with what's highlighted, picked, held and lit behind them. */
@Composable
private fun PieceOfText(
    book: Book, q: Paging.Piece, read: Read, kept: List<Kept>, pick: Pick?, span: Span?, held: Span?, lit: Int,
    firsts: IntArray, starts: IntArray, found: IntRange?,
) {
    val l = remember(book, q) { book.layout(q.block) }
    val look = LocalLook.current
    val density = LocalDensity.current
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val pencil = painterResource(R.drawable.ic_note)
    val from = l.getLineStart(q.from)
    val to = l.getLineEnd(q.to - 1)
    fun here(s: IntRange?) = s != null && s.first < to && s.last >= from
    val words = wordsIn(q.block, read.blocks[q.block].text.length, kept, pick, span, held, lit, firsts, starts)
    val isTitle = book.isTitle(q.block)
    val bounds = Modifier.offset { IntOffset(0, q.y.roundToInt()) }.size(with(density) { book.wide.toDp() }, with(density) { q.height.toDp() })
    Spacer(
        bounds.testTag(if (here(words.picked) || here(words.lit)) "sentence-here" else if (found != null && q.block == found.first) "foundPassage" else "text-block")
            .semantics {
                text = AnnotatedString(l.layoutInput.text.text.substring(from, to))
                if (isTitle) heading()
                if (words.yellow.any { here(it.first) }) stateDescription = "Highlighted"
                if (q.from == 0 && q.to == l.lineCount) getTextLayoutResult { it.add(l) }
            }
            .drawBehind {
                val side = SPINE.toPx()
                clipRect(-side, 0f, size.width + side, size.height) {
                    translate(0f, -l.getLineTop(q.from)) {
                        if (found != null && q.block in found) drawRoundRect(look.highlight, Offset(-8.dp.toPx(), 0f), Size(size.width + 16.dp.toPx(), l.size.height.toFloat()), androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()))
                        drawWords(l, q.block, words, look, pencil, muted)
                        drawText(l, color = ink)
                    }
                }
            },
    )
}

/** The outer edge of a page: a tap turns it. */
@Composable
private fun BoxScope.TurnEdge(by: Int, onTurn: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier.align(if (by > 0) Alignment.CenterEnd else Alignment.CenterStart).width(EDGE - 6.dp).fillMaxHeight().padding(vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp)).clickable(source, null, role = Role.Button, onClick = onTurn)
            .semantics { contentDescription = if (by > 0) "Next page" else "Page before" }.testTag(if (by > 0) "page-next" else "page-before"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (by > 0) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.AutoMirrored.Filled.KeyboardArrowLeft, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(24.dp),
        )
    }
}

// ------------------------------------------------------------------ the page in the air

/** What a page is while one turns: at rest, partly covered on either side, or one of the two faces of the one in the air. */
private enum class Face { LIES, LEFT_UNDER, RIGHT_UNDER, FRONT, BACK }

/** How far the eye is from the paper, in page widths. */
private const val EYE = 11f

/** How wide a page looks when it's lifted by [angle], from the fold to its free edge, in page widths. */
internal fun lifted(angle: Float): Float = cos(angle) / (1f - sin(angle) / EYE)

/** Draws the page as it is with the turn at [t]. A page under the one in the air is only drawn where that isn't, so nothing has to hide it. */
/** A shadow from top to bottom that comes in softly under the bar above, where there's no page to fall on. */
private fun DrawScope.softTop(from: Float, to: Float, brush: (Float) -> Brush) {
    if (to <= from) return
    val steps = 14
    val step = 2.5.dp.toPx()
    for (k in 0 until steps) drawRect(brush((k + 0.5f) / steps), Offset(from, k * step), Size(to - from, step))
    drawRect(brush(1f), Offset(from, steps * step), Size(to - from, (size.height - steps * step).coerceAtLeast(0f)))
}

private fun ContentDrawScope.turning(role: Face, t: Float, dark: Boolean) {
    val w = size.width
    val h = size.height
    val angle = t * PI.toFloat()
    val first = angle < PI.toFloat() / 2
    // The free edge, seen from the fold, on whichever side it is.
    val free = if (first) lifted(angle) else lifted(PI.toFloat() - angle)
    val up = sin(angle)
    val shade = Color.Black.copy(alpha = (if (dark) 0.5f else 0.2f) * up)
    when (role) {
        Face.LIES -> drawContent()
        Face.RIGHT_UNDER -> {
            val x = if (first) (free * w).coerceIn(0f, w) else 0f
            if (x < w) clipRect(x, 0f, w, h) {
                this@turning.drawContent()
                val far = x + w * 0.22f * (0.4f + up)
                softTop(x, minOf(far, w)) { a -> Brush.horizontalGradient(listOf(shade.copy(alpha = shade.alpha * a), Color.Transparent), x, far) }
            }
        }
        Face.LEFT_UNDER -> {
            val x = if (first) w else (w - free * w).coerceIn(0f, w)
            if (x > 0f) clipRect(0f, 0f, x, h) {
                this@turning.drawContent()
                if (!first) {
                    val far = x - w * 0.22f * (0.4f + up)
                    softTop(maxOf(0f, far), x) { a -> Brush.horizontalGradient(listOf(Color.Transparent, shade.copy(alpha = shade.alpha * a)), far, x) }
                }
            }
        }
        Face.FRONT, Face.BACK -> {
            if (first != (role == Face.FRONT)) return
            val c = cos(if (first) angle else PI.toFloat() - angle)
            if (c < 0.01f) return
            val s = up / (EYE * w)
            val mid = h / 2
            // Points move toward the fold by the cosine, and grow as they come nearer the eye.
            val m = Matrix()
            if (role == Face.FRONT) {
                m[0, 0] = c; m[0, 1] = -mid * s; m[0, 3] = -s
            } else {
                m[0, 0] = w * s + c; m[0, 1] = mid * s; m[0, 3] = s
                m[3, 0] = w * (1 - w * s) - w * c; m[3, 1] = -mid * w * s; m[3, 3] = 1 - w * s
            }
            withTransform({ transform(m) }) {
                this@turning.drawContent()
                // The light falls off toward the fold as it stands up, and its free edge catches a little.
                val soft = Color.Black.copy(alpha = (if (dark) 0.3f else 0.1f) * up)
                drawRect(if (role == Face.FRONT) Brush.horizontalGradient(listOf(soft, Color.Transparent)) else Brush.horizontalGradient(listOf(Color.Transparent, soft)))
                val line = 1.5.dp.toPx()
                drawRect((if (dark) Color.White else Color.Black).copy(alpha = (if (dark) 0.28f else 0.14f) * up), Offset(if (role == Face.FRONT) w - line else 0f, 0f), Size(line, h))
            }
        }
    }
}
