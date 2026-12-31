package com.emilioeh.voicenotes.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.emilioeh.voicenotes.data.ReadFont
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.data.TimeLeft
import com.emilioeh.voicenotes.listen.ListenState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/*
 * How the text to read looks, in the text and in the player: its size and its font, from the Aa button.
 * And the small comforts around it: how long is left, and a screen that stays on.
 */

/** The size (sp) and font the text to read is set in. */
internal data class ReadingType(val size: Int, val font: ReadFont) {
    constructor(s: Settings.Values) : this(s.readSize, s.readFont)

    /** Lines sit further apart as the letters grow. */
    val line: Int get() = (size * 1.62f).roundToInt()
    /** The room between two paragraphs. */
    val gap: Dp get() = (14f * size / Settings.READ_SIZE).dp

    @Composable fun body(): TextStyle = MaterialTheme.typography.bodyLarge.let { t ->
        t.copy(fontSize = size.sp, lineHeight = line.sp, fontFamily = font.family() ?: t.fontFamily)
    }

    /** Headings keep the look's own font and grow with the text. */
    @Composable fun heading(): TextStyle = MaterialTheme.typography.titleLarge.let { t ->
        val by = size.toFloat() / Settings.READ_SIZE
        t.copy(fontSize = t.fontSize * by, lineHeight = t.lineHeight * by)
    }
}

internal fun ReadFont.family() = when (this) {
    ReadFont.USUAL -> null
    ReadFont.LITERATA -> Literata
    ReadFont.EASY -> AtkinsonNext
}

// ------------------------------------------------------------------ the Aa button and what it opens

/** Headphones at top right of the text: listen from the place it's at. */
@Composable
internal fun ListenPill(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.squish(source).padding(end = 6.dp).testTag("listen").semantics { contentDescription = "Listen from here" },
    ) { IconRes(com.emilioeh.voicenotes.R.drawable.ic_headphones, null, Modifier.padding(horizontal = 11.dp, vertical = 8.dp).size(20.dp)) }
}

/** Aa at top right: text size and font. */
@Composable
internal fun TypePill(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val look = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.squish(source).padding(end = 6.dp).testTag("type").semantics { contentDescription = "Text size and font" },
    ) {
        Text(
            buildAnnotatedString { withStyle(SpanStyle(fontSize = 19.sp)) { append("A") }; withStyle(SpanStyle(fontSize = 14.sp)) { append("a") } },
            style = look, maxLines = 1, softWrap = false,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
        )
    }
}

/**
 * The choices behind Aa. They sit at the bottom of a folded phone and under the button on an open one, and
 * the text behind them changes as you choose. [two] is whether an open phone shows two pages; null where that's
 * no choice. Put it inside the page's content, which the open one hangs from.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TypeChoices(settings: Settings, type: ReadingType, two: Boolean? = null, onDismiss: () -> Unit) {
    val set = { t: ReadingType -> settings.update { copy(readSize = t.size, readFont = t.font) } }
    if (LocalConfiguration.current.screenWidthDp >= 600) {
        val by = with(LocalDensity.current) { 16.dp.roundToPx() }
        Popup(Alignment.TopEnd, IntOffset(-by, 0), onDismiss, PopupProperties(focusable = true)) {
            Surface(
                shape = RoundedCornerShape(32.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shadowElevation = 10.dp,
                modifier = Modifier.padding(bottom = 16.dp).width(440.dp),
            ) { Choices(type, set, two, { t -> settings.update { copy(twoPages = t) } }, Modifier.padding(20.dp)) }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            scrimColor = Color.Transparent,
            // Without a scrim, OLED's black sheet needs an edge of its own; the others get a shadow's worth of one.
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.testTag("type-sheet"),
        ) { Choices(type, set, null, {}, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 22.dp)) }
    }
}

@Composable
private fun Choices(type: ReadingType, set: (ReadingType) -> Unit, two: Boolean?, setTwo: (Boolean) -> Unit, modifier: Modifier) {
    val sizes = Settings.READ_SIZES
    val at = sizes.indexOf(type.size).coerceAtLeast(0)
    val look = LocalLook.current
    Column(modifier.fillMaxWidth().testTag("type-choices"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SizeButton("Smaller", 15, at > 0, "type-smaller") { set(type.copy(size = sizes[at - 1])) }
            Row(Modifier.weight(1f).semantics { contentDescription = "Text size"; stateDescription = "${at + 1} of ${sizes.size}" }.testTag("type-size")) {
                sizes.forEachIndexed { i, s ->
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(CircleShape).clickable(onClickLabel = "Size ${i + 1}") { set(type.copy(size = s)) }.testTag("type-size-$s"),
                        contentAlignment = Alignment.Center,
                    ) {
                        val on = i == at
                        Box(Modifier.size(if (on) 18.dp else 9.dp).background(if (on) look.action else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape))
                    }
                }
            }
            SizeButton("Bigger", 24, at < sizes.size - 1, "type-bigger") { set(type.copy(size = sizes[at + 1])) }
        }
        // Each font is as tall as it wants; the cards and their names still line up.
        Row(Modifier.height(IntrinsicSize.Max).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReadFont.entries.forEach { f ->
                val on = f == type.font
                val shape = RoundedCornerShape(20.dp)
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .border(if (on) 3.dp else 0.dp, if (on) look.action else Color.Transparent, shape)
                        .selectable(on, role = Role.RadioButton) { set(type.copy(font = f)) }
                        .padding(horizontal = 4.dp, vertical = 12.dp).testTag("type-font-${f.key}"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    val body = MaterialTheme.typography.bodyLarge
                    Text("Ag", style = body.copy(fontSize = 30.sp, lineHeight = 36.sp, fontFamily = f.family() ?: body.fontFamily))
                    Text(f.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                }
            }
        }
        if (two != null) Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((t, label) in listOf(true to "Two pages", false to "One, scrolling")) {
                val on = t == two
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape).background(if (on) look.action else MaterialTheme.colorScheme.surfaceContainerHighest)
                        .selectable(on, role = Role.RadioButton) { setTwo(t) }.padding(horizontal = 12.dp, vertical = 8.dp).testTag(if (t) "type-two" else "type-one"),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) look.onAction else MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false) }
            }
        }
    }
}

@Composable
private fun SizeButton(label: String, letter: Int, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 62.dp).testTag(tag).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("A", style = MaterialTheme.typography.titleMedium.copy(fontSize = letter.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold))
        }
    }
}

// ------------------------------------------------------------------ how long is left

/** Words read in a minute by eye, about the middle for grown-ups. Listening is slower. */
internal const val READ_PACE = 240

/** Which kinds of time left a piece has: one without chapters only has the whole. */
internal fun TimeLeft.next(chapters: Boolean): TimeLeft = when (this) {
    TimeLeft.CHAPTER -> if (chapters) TimeLeft.WHOLE else TimeLeft.HIDDEN
    TimeLeft.WHOLE -> TimeLeft.HIDDEN
    TimeLeft.HIDDEN -> TimeLeft.CHAPTER
}

/**
 * "2 min left in chapter" from [sentence] on, read by eye; null when it's hidden. [cum] counts the words
 * before each sentence, and [book] says whether the whole is a book.
 */
internal fun timeLeft(p: ListenState, cum: IntArray, sentence: Int, what: TimeLeft, book: Boolean): String? {
    val n = p.sentences.size
    if (what == TimeLeft.HIDDEN || n == 0 || cum.size != n + 1) return null
    val at = sentence.coerceIn(0, n - 1)
    val chapter = what == TimeLeft.CHAPTER && p.starts.any { it }
    val end = if (chapter) (at + 1 until n).firstOrNull { p.starts[it] } ?: n else n
    val min = (cum[end] - cum[at]).toFloat() / READ_PACE
    val m = min.roundToInt()
    val time = when {
        m < 1 -> "Under 1 min"
        m < 60 -> "$m min"
        else -> "${m / 60} h ${m % 60} min"
    }
    return "$time left" + if (chapter) " in chapter" else if (book) " in book" else ""
}

// ------------------------------------------------------------------ the screen stays on

/** How long the text keeps the screen on without a touch: after that the phone may sleep as usual. */
internal var AWAKE_MS = 10 * 60_000L

private val awake = java.util.WeakHashMap<View, Int>()

/**
 * Keeps the screen on while it's shown and [on]. Two pages can both ask for it (one opening as the other
 * leaves), so they're counted, and the last to let go ends it.
 */
@Composable
internal fun KeepScreenOn(on: Boolean = true) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        fun hold(by: Int) { val n = (awake[view] ?: 0) + by; awake[view] = n; view.keepScreenOn = n > 0 }
        if (on) hold(1)
        onDispose { if (on) hold(-1) }
    }
}

/** Keeps the screen on for reading, until nothing was touched for [AWAKE_MS]. Goes on what holds the page. */
@Composable
internal fun Modifier.awakeWhileRead(): Modifier {
    var touches by remember { mutableIntStateOf(0) }
    var on by remember { mutableStateOf(true) }
    LaunchedEffect(touches) { on = true; delay(AWAKE_MS); on = false }
    KeepScreenOn(on)
    return pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); touches++ } }
}

// ------------------------------------------------------------------ the way back after a jump

/** Sentence [sentence] of [readId]: where the reading or listening was before it jumped. */
internal data class WayBack(val readId: String, val sentence: Int)

/** A jump shorter than this many words (about half a minute of listening) needs no way back. */
internal const val NEAR_WORDS = 75

/** How long to listen on at the new place before the way back goes. */
internal var WAY_BACK_MS = 60_000L

/**
 * The sentence to offer a way back to after going from [from] to [to]: where it all started, also after one
 * jump on top of another ([now]), or none when that's close by. [cum] counts the words before each sentence.
 */
internal fun wayBackTo(now: Int?, from: Int, to: Int, cum: IntArray): Int? {
    if (cum.isEmpty()) return null
    val start = now ?: from
    fun at(i: Int) = cum[i.coerceIn(0, cum.size - 1)]
    return start.takeIf { kotlin.math.abs(at(to) - at(it)) >= NEAR_WORDS }
}

// ------------------------------------------------------------------ the title in the top bar

/** The top bar's height: a little more for large letters. */
@Composable
internal fun barHeight(): Dp = 64.dp * LocalDensity.current.fontScale.let { if (it > 1.3f) it / 1.3f else 1f }

/** The piece's title in the bar: at its usual size when it fits there on one line, and otherwise smaller, on two. */
@Composable
internal fun BarTitle(title: String, modifier: Modifier = Modifier, usual: TextStyle = MaterialTheme.typography.titleLarge) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val fits = remember(title, usual, constraints.maxWidth) {
            !measurer.measure(title, usual, maxLines = 1, softWrap = false).let { it.size.width > constraints.maxWidth }
        }
        Text(
            title, style = if (fits) usual else usual.copy(fontSize = usual.fontSize * SMALL_TITLE, lineHeight = usual.fontSize * SMALL_TITLE * 1.15f),
            maxLines = if (fits) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("bar-title"),
        )
    }
}

private const val SMALL_TITLE = 0.76f
