package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.emilioeh.voicenotes.listen.Words
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A word that was held on the page: as it's written, the word [before] it in its sentence, its place, and its [box] in the window. */
data class HeldWord(val word: String, val before: String?, val at: WordAt, val box: Rect)

/** The box of the letters from [start] to [end] in the window. */
internal fun wordBox(l: TextLayoutResult, spot: LayoutCoordinates, start: Int, end: Int): Rect =
    (lineRects(l, start, end).firstOrNull() ?: Rect.Zero).translate(spot.positionInWindow())

/** What a held word means, from the dictionary on the phone, in a small card beside it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WordCard(held: HeldWord, onSound: () -> Unit, onHighlight: (() -> Unit)?, onCopied: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    // Shown once it's looked up, which takes a moment nobody sees, so the card doesn't change size.
    val uses by produceState<List<Words.Use>?>(null, held) { value = withContext(Dispatchers.IO) { Words.of(ctx).uses(held.word, held.before) } }
    val all = uses ?: return
    var more by remember(held) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val large = LocalDensity.current.fontScale > 1.2f
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    // As tall as the roomier side of the word allows, less its buttons, so the word itself stays in view.
    val window = LocalWindowInfo.current.containerSize.height
    val high = with(LocalDensity.current) { (maxOf(window - held.box.bottom, held.box.top) - gap * 5).toDp() - 53.dp }.coerceIn(120.dp, (LocalConfiguration.current.screenHeightDp * 0.5f).dp)
    val place = remember(held, gap) { Beside(held.box, gap) }
    Popup(place, onDismiss, PopupProperties(focusable = true)) {
        Surface(
            shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, colors.outlineVariant), shadowElevation = 10.dp, contentColor = colors.onSurface,
            color = if (LocalLook.current.dark) colors.surfaceContainerHigh else colors.surfaceContainerLowest,
            modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 340.dp).fillMaxWidth().testTag("word-card"),
        ) {
            Column(Modifier.animateContentSize()) {
                Column(
                    Modifier.weight(1f, fill = false).heightIn(max = high).verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column {
                        Text(held.word, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }.testTag("word-card-word"))
                        all.firstOrNull()?.let { KindLine(it, held.word) }
                    }
                    if (all.isEmpty()) Text("It isn’t in the dictionary on your phone. It may be a name, or from another language.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("word-unknown"))
                    all.forEachIndexed { u, use ->
                        if (u > 0) { if (!more) return@forEachIndexed; KindLine(use, held.word) }
                        val shown = if (more) use.senses else use.senses.take(if (large || use.senses.first().meaning.length > 90) 1 else 2)
                        shown.forEachIndexed { i, s -> Meaning(s, if (use.senses.size > 1 && shown.size > 1) i + 1 else null) }
                    }
                    if (!more && (all.size > 1 || (all.firstOrNull()?.senses?.size ?: 0) > 1)) TextButton(
                        onClick = { more = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("word-more"),
                    ) { Text("More meanings") }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)) {
                    @Composable fun Do(text: String, tag: String, act: () -> Unit) = TextButton(onClick = act, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) { Text(text, maxLines = 1, softWrap = false) }
                    Do("How it’s said", "word-said", onSound)
                    if (onHighlight != null) Do("Highlight line", "word-highlight") { onHighlight(); onDismiss() }
                    Do("Copy", "word-copy") { copyToClipboard(ctx, "Word", held.word); onDismiss(); onCopied("Copied “${held.word}”") }
                }
            }
        }
    }
}

/** "verb, from hold": what kind of word it is, and the one it's looked up under when that's another. */
@Composable
private fun KindLine(use: Words.Use, word: String) = Text(
    use.kind + if (use.word.equals(word, ignoreCase = true)) "" else ", from “${use.word}”",
    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Meaning(s: Words.Sense, n: Int?) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Text((if (n != null) "$n. " else "") + s.meaning.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("word-meaning"))
    s.example?.let { Text("“$it”", style = MaterialTheme.typography.bodyMedium, color = soft) }
    s.like?.let { Text("Like: $it", style = MaterialTheme.typography.bodyMedium, color = soft) }
}

/** Under the word, or above it where there's no room below. */
private class Beside(private val word: Rect, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (word.center.x - popupContentSize.width / 2).toInt().coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val below = word.bottom.toInt() + gap
        val above = word.top.toInt() - gap - popupContentSize.height
        val last = windowSize.height - popupContentSize.height - gap * 3
        val y = if (below <= last) below else if (above >= gap * 4) above else last.coerceAtLeast(0)
        return IntOffset(x, y)
    }
}
