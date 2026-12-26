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
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.listen.ListenState
import kotlin.math.roundToInt

/** One place you can jump to from the outline: a chapter, a page or a paragraph. */
private data class Spot(val sentence: Int, val title: String, val minutes: Float)

private enum class OutlineTab(val label: String) { CONTENTS("Contents"), SEARCH("Search"), MARKS("Marks") }

/**
 * The outline of the piece, from the Outline button in the player: Contents (chapters, pages or
 * paragraphs, opened at the one you're in), Search (find words in the piece) and Marks (moments
 * you marked and notes you recorded). Tapping any of them goes there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OutlineSheet(vm: AppViewModel, s: ListenState, cum: IntArray, onDismiss: () -> Unit) {
    val listener = vm.core.listener
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by rememberSaveable { mutableStateOf(OutlineTab.CONTENTS) }
    fun go(sentence: Int) { listener.seek(sentence); onDismiss() }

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
                OutlineTab.CONTENTS -> Contents(s, cum, ::go)
                OutlineTab.SEARCH -> Search(s, ::go)
                OutlineTab.MARKS -> Marks(vm, s, ::go)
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

@Composable
private fun Contents(s: ListenState, cum: IntArray, go: (Int) -> Unit) {
    val n = s.sentences.size
    val chapters = remember(s.sentences, s.headings) { s.headings.indices.filter { s.headings[it] } }
    val hasPages = s.pages.any { it > 0 }
    val kinds = buildList { if (chapters.isNotEmpty()) add("Chapters"); if (hasPages) add("Pages"); if (isEmpty()) add("Paragraphs") }
    var kind by rememberSaveable { mutableStateOf(kinds.first()) }
    if (kind !in kinds) kind = kinds.first()

    fun mins(from: Int, to: Int) = (cum[to.coerceAtMost(n)] - cum[from]) * s.secPerWord / 60f
    val spots = remember(kind, s.sentences, s.headings, s.pages) {
        val starts: List<Pair<Int, String>> = when (kind) {
            "Chapters" -> chapters.map { it to s.sentences[it].trimEnd('.') }
            "Pages" -> (0 until n).filter { it == 0 || s.pages.getOrElse(it) { 0 } != s.pages.getOrElse(it - 1) { 0 } }
                .map { it to "Page ${s.pages.getOrElse(it) { 0 }.coerceAtLeast(1)}" }
            else -> paragraphsOf(s).map { it.first to s.sentences[it.first] }
        }
        starts.mapIndexed { k, (i, t) -> Spot(i, t, mins(i, starts.getOrNull(k + 1)?.first ?: n)) }
    }
    val here = spots.indexOfLast { it.sentence <= s.sentence }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (here - 2).coerceAtLeast(0))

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
            items(spots.size) { k ->
                val spot = spots[k]
                val isHere = k == here
                val look = LocalLook.current
                Row(
                    Modifier.fillMaxWidth().clickable { go(spot.sentence) }
                        .background(if (isHere) look.highlight else Color.Transparent)
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                        .testTag(if (isHere) "contents-here" else "contents-item"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        spot.title,
                        style = if (kind == "Paragraphs") MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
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
        }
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
