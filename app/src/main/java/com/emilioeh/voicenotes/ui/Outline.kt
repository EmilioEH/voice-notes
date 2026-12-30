package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.listen.ListenState
import kotlin.math.roundToInt

/** One place you can jump to from the outline: a chapter, a page or a paragraph. */
private data class Spot(val sentence: Int, val title: String, val minutes: Float, val level: Int = 0, val extra: Boolean = false)

private enum class OutlineTab(val label: String) { CONTENTS("Contents"), SEARCH("Search"), MARKS("Marks") }

/**
 * The outline of the piece, from the Outline button in the text and in the player: Contents (chapters,
 * pages or paragraphs, opened at the one you're in), Search (find words in the piece) and Marks (moments
 * you marked and notes you recorded). Tapping any of them goes there ([onGo]); "Listen from here" on a
 * mark plays from it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OutlineSheet(vm: AppViewModel, s: ListenState, cum: IntArray, onGo: (Int) -> Unit, onListen: (Int) -> Unit = onGo, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by rememberSaveable { mutableStateOf(OutlineTab.CONTENTS) }
    fun go(sentence: Int) { onGo(sentence); onDismiss() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, modifier = Modifier.testTag("outline-sheet")) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlineTab.entries.forEach { t ->
                    TabPill(t.label, selected = t == tab, tag = "outline-" + t.name.lowercase(), modifier = Modifier.weight(1f)) { tab = t }
                }
            }
            Spacer(Modifier.padding(top = 8.dp))
            when (tab) {
                OutlineTab.CONTENTS -> Contents(vm, s, cum, ::go)
                OutlineTab.SEARCH -> Search(s, ::go)
                OutlineTab.MARKS -> Marks(vm, s) { onListen(it); onDismiss() }
            }
        }
    }
}

@Composable
internal fun TabPill(label: String, selected: Boolean, tag: String, modifier: Modifier, side: androidx.compose.ui.unit.Dp = 0.dp, onClick: () -> Unit) {
    val look = LocalLook.current
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) look.action else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (selected) look.onAction else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.testTag(tag),
    ) {
        Text(
            label, style = MaterialTheme.typography.titleSmall, maxLines = 1,
            modifier = Modifier.padding(vertical = 12.dp, horizontal = side).fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

private fun minutesLabel(m: Float) = if (m < 1f) "under 1 min" else "${m.roundToInt()} min"

/** A line of the contents list: a place to go, or the closed pages before or after the book. */
private sealed interface Line {
    class To(val spot: Spot) : Line
    class Around(val front: Boolean, val spots: List<Spot>) : Line
}

@Composable
private fun Contents(vm: AppViewModel, s: ListenState, cum: IntArray, go: (Int) -> Unit) {
    val n = s.sentences.size
    val hasPages = s.pages.any { it > 0 }
    val kinds = buildList { if (s.chapters.isNotEmpty()) add("Chapters"); if (hasPages) add("Pages"); if (isEmpty()) add("Paragraphs") }
    var kind by rememberSaveable { mutableStateOf(kinds.first()) }
    if (kind !in kinds) kind = kinds.first()

    val spots = remember(kind, s.sentences, s.chapters, s.pages) {
        fun mins(from: Int, to: Int) = (cum[to.coerceAtMost(n)] - cum[from]) * s.secPerWord / 60f
        when (kind) {
            // A part lasts until the next part, not until its first chapter.
            "Chapters" -> s.chapters.mapIndexed { k, c ->
                val end = (k + 1 until s.chapters.size).firstOrNull { s.chapters[it].level <= c.level }?.let { s.chapters[it].sentence } ?: n
                Spot(c.sentence, c.title, mins(c.sentence, end), c.level, c.extra)
            }
            "Pages" -> (0 until n).filter { it == 0 || s.pages.getOrElse(it) { 0 } != s.pages.getOrElse(it - 1) { 0 } }
                .let { at -> at.mapIndexed { k, i -> Spot(i, "Page ${s.pages.getOrElse(i) { 0 }.coerceAtLeast(1)}", mins(i, at.getOrNull(k + 1) ?: n)) } }
            else -> paragraphsOf(s).let { ps -> ps.mapIndexed { k, p -> Spot(p.first, s.sentences[p.first], mins(p.first, ps.getOrNull(k + 1)?.first ?: n)) } }
        }
    }
    val here = spots.indexOfLast { it.sentence <= s.sentence }.coerceAtLeast(0)
    // The pages before and after the book are closed until they're tapped, or you're in them.
    val hereExtra = spots.getOrNull(here)?.extra == true
    var frontOpen by rememberSaveable(kind) { mutableStateOf(hereExtra && here < spots.indexOfFirst { !it.extra }) }
    var backOpen by rememberSaveable(kind) { mutableStateOf(hereExtra && here > spots.indexOfLast { !it.extra }) }
    val lines: List<Line> = remember(spots, frontOpen, backOpen) {
        val first = spots.indexOfFirst { !it.extra }
        if (first < 0) spots.map { Line.To(it) }
        else buildList<Line> {
            val last = spots.indexOfLast { !it.extra }
            val front = spots.take(first)
            val back = spots.drop(last + 1)
            if (front.isNotEmpty()) { add(Line.Around(true, front)); if (frontOpen) front.forEach { add(Line.To(it)) } }
            spots.subList(first, last + 1).forEach { add(Line.To(it)) }
            if (back.isNotEmpty()) { add(Line.Around(false, back)); if (backOpen) back.forEach { add(Line.To(it)) } }
        }
    }
    val hereLine = lines.indexOfFirst { it is Line.To && it.spot === spots.getOrNull(here) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (hereLine - 2).coerceAtLeast(0))

    Column {
        if (kinds.size > 1) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                kinds.forEach { k ->
                    androidx.compose.material3.FilterChip(
                        selected = k == kind, onClick = { kind = k }, label = { Text(k) },
                        modifier = Modifier.testTag("contents-" + k.lowercase()),
                    )
                }
            }
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().testTag("contents-list"), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(lines.size) { k ->
                when (val line = lines[k]) {
                    is Line.Around -> {
                        val open = if (line.front) frontOpen else backOpen
                        AroundRow(if (line.front) "Front pages" else "Back pages", open, here = !open && spots.getOrNull(here) in line.spots, tag = if (line.front) "contents-front" else "contents-back") {
                            if (line.front) frontOpen = !frontOpen else backOpen = !backOpen
                        }
                    }
                    is Line.To -> SpotRow(line.spot, k == hereLine, whole = kind != "Paragraphs", go)
                }
            }
            if (kind == "Paragraphs") item(key = "again") {
                val read = remember(s.readId) { s.readId?.let { vm.core.reads.get(it) } }
                if (read != null && read.contents == null && read.url.isBlank() && read.site != "Shared text") Text(
                    "This was saved before the app kept a book's own contents list. Add the file again to get its chapters. Your place and marks stay.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp).testTag("contents-again"),
                )
            }
        }
    }
}

@Composable
private fun SpotRow(spot: Spot, isHere: Boolean, whole: Boolean, go: (Int) -> Unit) {
    val look = LocalLook.current
    val soft = spot.extra
    Row(
        Modifier.fillMaxWidth().clickable { go(spot.sentence) }
            .background(if (isHere) look.highlight else Color.Transparent)
            .padding(start = 24.dp + 18.dp * spot.level, end = 24.dp, top = 14.dp, bottom = 14.dp)
            .testTag(if (isHere) "contents-here" else "contents-item"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            spot.title,
            style = if (whole && !soft) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
            color = if (soft && !isHere) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (isHere) FontWeight.Bold else null,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            if (isHere) "You're here" else minutesLabel(spot.minutes),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The pages before the first chapter, or after the last, folded into one line. */
@Composable
private fun AroundRow(title: String, open: Boolean, here: Boolean, tag: String, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .background(if (here) LocalLook.current.highlight else Color.Transparent)
            .padding(horizontal = 24.dp, vertical = 14.dp).semantics { stateDescription = if (open) "Open" else "Closed" }.testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = muted, modifier = Modifier.weight(1f))
        if (here) Text("You're here", style = MaterialTheme.typography.labelLarge, color = muted, modifier = Modifier.padding(end = 8.dp))
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = muted)
    }
}

@Composable
private fun Search(s: ListenState, go: (Int) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val n = s.sentences.size
    val hits = remember(q, s.sentences) {
        val t = q.trim()
        if (t.length < 2) emptyList()
        else s.sentences.indices.filter { s.sentences[it].contains(t, ignoreCase = true) }.take(200)
    }
    val look = LocalLook.current
    Column {
        OutlinedTextField(
            value = q, onValueChange = { q = it }, singleLine = true,
            placeholder = { Text("Search this piece") },
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("outline-search-field"),
        )
        val t = q.trim()
        if (t.length >= 2) {
            Text(
                when (hits.size) { 0 -> "No matches"; 1 -> "1 match"; 200 -> "200+ matches"; else -> "${hits.size} matches" },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(hits, key = { it }) { i ->
                val sentence = s.sentences[i]
                val at = sentence.indexOf(t, ignoreCase = true).coerceAtLeast(0)
                val from = (at - 50).coerceAtLeast(0).let { f -> if (f > 0) sentence.indexOf(' ', f).takeIf { it in 0 until at }?.plus(1) ?: f else 0 }
                val snippet = buildAnnotatedString {
                    if (from > 0) append("…")
                    val base = length
                    append(sentence.substring(from))
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold, background = look.highlight), base + at - from, base + at - from + t.length)
                }
                Row(
                    Modifier.fillMaxWidth().clickable { go(i) }.padding(horizontal = 24.dp, vertical = 12.dp).testTag("search-result"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(snippet, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        s.pages.getOrNull(i)?.takeIf { it > 0 }?.let { "p. $it" } ?: "${(i * 100f / n.coerceAtLeast(1)).roundToInt()}%",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Marks(vm: AppViewModel, s: ListenState, go: (Int) -> Unit) {
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val read = reads.firstOrNull { it.id == s.readId }
    val moments = read?.moments.orEmpty().sortedBy { it.sentence }
    if (read == null || moments.isEmpty()) {
        Text(
            "Nothing marked yet. Tap Mark moment or Record note while you listen, and they'll show up here.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp).testTag("marks-empty"),
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxWidth().testTag("marks-list"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(moments, key = { it.id }) { m ->
            MomentCard(
                m,
                onListen = { go(m.sentence) },
                onNote = m.noteId?.let { id -> { vm.navigate(Screen.Detail(id)) } },
                onRemove = { vm.core.reads.deleteMoment(read.id, m.id) },
            )
        }
    }
}
