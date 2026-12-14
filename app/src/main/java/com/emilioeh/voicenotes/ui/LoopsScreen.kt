package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.data.Loop
import com.emilioeh.voicenotes.data.NoteItem
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every to-do across all notes: what's still owed, grouped by the note it came from. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoopsScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val data by produceState<Pair<List<Loop>, Map<String, List<Person>>>?>(null, recordings, version) {
        value = withContext(Dispatchers.Default) {
            val loops = NoteItems.loops(store)
            loops to loops.map { it.recording.id }.distinct().associateWith { NoteItems.people(store, it) }
        }
    }
    var showDone by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text("Still to do", style = MaterialTheme.typography.headlineMedium) },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        val (loops, people) = data ?: return@Scaffold
        val open = loops.filter { it.doneAt == null }
        val done = loops.filter { it.doneAt != null }.sortedByDescending { it.doneAt }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
        val side = readableSide(maxWidth)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(side, 8.dp, side, 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "intro") {
                Text(
                    when (open.size) {
                        0 -> "Nothing left to do. Ticked items stay below."
                        1 -> "1 thing is still open from your notes."
                        else -> "${open.size} things are still open from your notes."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (loops.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "To-dos show up here once notes are made from a recording.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }
            open.groupBy { it.recording.id }.forEach { (id, group) ->
                item(key = "note-$id") {
                    val rec = group.first().recording
                    Panel(Modifier.fillMaxWidth().animateContentSize()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.navigate(Screen.Detail(id)) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val ps = people[id].orEmpty()
                                NoteGlyph(NoteKind.of(ps.size, rec.source != "recorded"), speakerColor(ps.firstOrNull()?.speaker ?: 0), 28.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(rec.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(dayLabel(rec.createdAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            group.forEach { l ->
                                TodoLine(l.item, people[id].orEmpty(), done = false) { store.setTick(id, l.item.key, it) }
                            }
                        }
                    }
                }
            }
            if (done.isNotEmpty()) {
                item(key = "done-head") {
                    TextButton(onClick = { showDone = !showDone }) {
                        Text((if (showDone) "Hide done" else "Show done") + " (${done.size})")
                    }
                }
                if (showDone) {
                    items(done, key = { "d-" + it.recording.id + it.item.key }) { l ->
                        Panel(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                                TodoLine(l.item, people[l.recording.id].orEmpty(), done = true, note = l.recording.title) {
                                    store.setTick(l.recording.id, l.item.key, it)
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/** One to-do with a real checkbox, who it's on in their speaker color, and when it's due. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodoLine(
    item: NoteItem,
    people: List<Person>,
    done: Boolean,
    note: String? = null,
    /** When set, the line the to-do came from shows under it, and a tap plays the recording from there. */
    onSource: ((Long) -> Unit)? = null,
    onTick: (Boolean) -> Unit,
) {
    val look = LocalLook.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onTick(!done) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(
            checked = done,
            onCheckedChange = { onTick(it) },
            colors = CheckboxDefaults.colors(
                checkedColor = if (look.dark) NightGlow.Mint else Confetti.Mint,
                checkmarkColor = if (look.dark) NightGlow.Night else androidx.compose.ui.graphics.Color.White,
            ),
        )
        Column(Modifier.weight(1f).padding(top = 12.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                item.text,
                style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (done) TextDecoration.LineThrough else null,
                color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            val who = NoteItems.displayWho(item.who, people)
            if (who != null || item.by != null || note != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (who != null) PersonChip(who, speakerColor(NoteItems.speakerFor(item.who, people)), small = true)
                    item.by?.let { FactChip("by $it") }
                    note?.let { FactChip(it) }
                }
            }
            val at = item.atMs
            if (onSource != null && at != null && item.said != null) {
                Text(
                    "▶ " + com.emilioeh.voicenotes.data.Speakers.stamp(at) + "  " + item.said,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = "Play from here") { onSource(at) }
                        .semantics { contentDescription = "Said at " + com.emilioeh.voicenotes.data.Speakers.stamp(at) + ": " + item.said }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

/** On the home screen: how many things are still open, the first three, and a way to see them all. */
@Composable
fun OpenLoopsCard(loops: List<Loop>, onOpenAll: () -> Unit, onOpenNote: (String) -> Unit, onTick: (Loop) -> Unit) {
    val look = LocalLook.current
    val tint = if (look.dark) NightGlow.Peach else Confetti.Coral
    Panel(Modifier.fillMaxWidth().animateContentSize()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(tint),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${loops.size}", style = MaterialTheme.typography.labelLarge, color = onColor(tint))
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    if (loops.size == 1) "Still to do" else "Still to do",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenAll) { Text("See all") }
            }
            Spacer(Modifier.size(4.dp))
            loops.take(3).forEach { l ->
                Row(verticalAlignment = Alignment.Top) {
                    Checkbox(checked = false, onCheckedChange = { onTick(l) })
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { onOpenNote(l.recording.id) }
                            .padding(top = 12.dp, bottom = 8.dp, end = 8.dp),
                    ) {
                        Text(l.item.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            buildString {
                                l.item.who?.let { append(it).append(" · ") }
                                l.item.by?.let { append("by ").append(it).append(" · ") }
                                append(l.recording.title)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
