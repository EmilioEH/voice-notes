package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.data.Loop
import com.emilioeh.voicenotes.data.NoteItem
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.Person
import com.emilioeh.voicenotes.data.Speakers
import com.emilioeh.voicenotes.data.TodoTime
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** A to-do on the to-dos page: the to-do, its note, who it's on (as shown), and the day it's due. */
private data class TodoRow(val loop: Loop, val who: String?, val whoKey: String?, val due: LocalDate?)

/**
 * The to-dos page: every commitment from every note in one place, grouped by when it's due
 * (Past due, Today, Next 7 days, Later, No date set), with a filter by person. Its own page beside
 * Notes, switched with the Notes | To-dos switch at the top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodosScreen(vm: AppViewModel, host: @Composable () -> Unit, actions: AppActions) {
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val recorder by RecordingService.state.collectAsStateWithLifecycle()
    val today = remember(version) { LocalDate.now() }
    val data by produceState<Pair<List<TodoRow>, Map<String, List<Person>>>?>(null, recordings, version) {
        value = withContext(Dispatchers.Default) {
            val loops = NoteItems.loops(store)
            val people = loops.map { it.recording.id }.distinct().associateWith { NoteItems.people(store, it) }
            loops.map { l ->
                val who = NoteItems.displayWho(l.item.who, people[l.recording.id].orEmpty())
                TodoRow(l, who, who?.trim()?.lowercase(), TodoTime.resolve(l.item.by, l.recording.createdAt))
            } to people
        }
    }
    var person by rememberSaveable { mutableStateOf<String?>(null) }
    var showDone by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text("Vox Motif", style = MaterialTheme.typography.headlineMedium) },
            )
        },
        floatingActionButton = {
            RecordPill(
                recording = recorder.active,
                elapsedMs = recorder.elapsedMs,
                onClick = { if (recorder.active) vm.navigate(Screen.Recorder) else actions.onRecord(null) },
            )
        },
        floatingActionButtonPosition = FabPosition.Center,
        snackbarHost = host,
    ) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val side = readableSide(maxWidth)
            val (rows, people) = data ?: (emptyList<TodoRow>() to emptyMap())
            val allOpen = rows.filter { it.loop.doneAt == null }
            // Everyone who owes something, most to-dos first.
            val names = allOpen.filter { it.whoKey != null }.groupBy { it.whoKey!! }
                .map { (k, g) -> Triple(k, g.first().who!!, g.size) }.sortedByDescending { it.third }
            val chosen = person?.takeIf { p -> names.any { it.first == p } }
            val open = allOpen.filter { chosen == null || it.whoKey == chosen }
            val done = rows.filter { it.loop.doneAt != null && (chosen == null || it.whoKey == chosen) }.sortedByDescending { it.loop.doneAt }
            val groups = open.groupBy { TodoTime.group(it.due, today) }

            LazyColumn(
                Modifier.fillMaxSize().testTag("todos-list"),
                contentPadding = PaddingValues(side, 8.dp, side, 128.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "switch") {
                    PageSwitch(onTodos = true, todoCount = allOpen.size, onNotes = { vm.showNotes() }, onTodosClick = {})
                }
                item(key = "intro") {
                    Text(
                        when {
                            data == null -> " "
                            rows.isEmpty() -> "When someone in a recording says they'll do something, it shows up here."
                            allOpen.isEmpty() -> "All done. Nothing is left from your recordings."
                            chosen != null -> {
                                val name = names.first { it.first == chosen }.second
                                if (open.size == 1) "1 thing for $name." else "${open.size} things for $name."
                            }
                            else -> buildString {
                                append(if (allOpen.size == 1) "1 thing to do" else "${allOpen.size} things to do")
                                append(" from your recordings")
                                val late = groups[TodoTime.When.PAST_DUE]?.size ?: 0
                                val now = groups[TodoTime.When.TODAY]?.size ?: 0
                                if (chosen == null && (late > 0 || now > 0)) {
                                    append(", ")
                                    append(listOfNotNull(late.takeIf { it > 0 }?.let { "$it past due" }, now.takeIf { it > 0 }?.let { "$it today" }).joinToString(" and "))
                                }
                                append(".")
                            }
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                if (names.size >= 2 || chosen != null) {
                    item(key = "people") {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(selected = chosen == null, onClick = { person = null }, label = { Text("All") })
                            names.forEach { (k, name, n) ->
                                FilterChip(
                                    selected = chosen == k,
                                    onClick = { person = if (chosen == k) null else k },
                                    label = { Text("$name  $n") },
                                    modifier = Modifier.testTag("person-$name"),
                                )
                            }
                        }
                    }
                }
                TodoTime.When.values().forEach { w ->
                    val g = groups[w].orEmpty()
                    if (g.isEmpty()) return@forEach
                    item(key = "head-${w.name}") { WhenHead(w, g.size) }
                    item(key = "group-${w.name}") {
                        Panel(Modifier.fillMaxWidth().animateContentSize()) {
                            Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                                // Soonest first; for the same day, the newest note first.
                                g.sortedWith(compareBy<TodoRow> { it.due ?: LocalDate.MAX }.thenByDescending { it.loop.recording.createdAt })
                                    .forEach { r -> TodoRowView(vm, r, people, today, done = false) }
                            }
                        }
                    }
                }
                if (done.isNotEmpty()) {
                    item(key = "done-head") {
                        TextButton(onClick = { showDone = !showDone }, modifier = Modifier.testTag("toggle-done")) {
                            Text((if (showDone) "Hide done" else "Show done") + " (${done.size})")
                        }
                    }
                    if (showDone) {
                        items(done, key = { "d-" + it.loop.recording.id + it.loop.item.key }) { r ->
                            Panel(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) { TodoRowView(vm, r, people, today, done = true) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoRowView(vm: AppViewModel, r: TodoRow, people: Map<String, List<Person>>, today: LocalDate, done: Boolean) {
    val rec = r.loop.recording
    val item = r.loop.item
    TodoLine(
        item,
        people[rec.id].orEmpty(),
        done = done,
        note = rec.title,
        byLabel = TodoTime.label(item.by, r.due, today),
        late = !done && TodoTime.group(r.due, today) == TodoTime.When.PAST_DUE,
        onNote = { vm.navigate(Screen.Detail(rec.id)) },
        onSource = { at -> vm.navigate(Screen.Detail(rec.id, Jump(atMs = at, text = item.said.orEmpty(), play = true))) },
    ) { vm.tickTodo(rec.id, item.key, it) }
}

/** A group's title with its color dot and count. */
@Composable
private fun WhenHead(w: TodoTime.When, count: Int) {
    val c = whenColor(w)
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(10.dp))
        Text(w.label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Text("$count", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun whenColor(w: TodoTime.When): Color {
    val dark = LocalLook.current.dark
    return when (w) {
        TodoTime.When.PAST_DUE -> if (dark) NightGlow.Peach else Confetti.Coral
        TodoTime.When.TODAY -> Confetti.Sunshine
        TodoTime.When.SOON -> if (dark) NightGlow.Sky else Confetti.Sky
        TodoTime.When.LATER -> if (dark) NightGlow.Lavender else Confetti.Violet
        TodoTime.When.NO_DATE -> MaterialTheme.colorScheme.outline
    }
}

/**
 * The Notes | To-dos switch at the top of Home and of the to-dos page. To-dos carries a bubble
 * with how many are still open.
 */
@Composable
fun PageSwitch(onTodos: Boolean, todoCount: Int, onNotes: () -> Unit, onTodosClick: () -> Unit) {
    val look = LocalLook.current
    val accent = if (look.dark) NightGlow.Lavender else Confetti.Violet
    val bubble = if (look.dark) NightGlow.Peach else Confetti.Coral
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).padding(4.dp)
            .testTag("page-switch"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (todos in listOf(false, true)) {
            val selected = todos == onTodos
            val bg by animateColorAsState(if (selected) accent else Color.Transparent, label = "switch")
            val fg = if (selected) onColor(accent) else MaterialTheme.colorScheme.onSurface
            Row(
                Modifier.weight(1f).height(44.dp).clip(CircleShape).background(bg)
                    .clickable(role = Role.Tab) { if (todos) onTodosClick() else onNotes() }
                    .semantics { this.selected = selected }
                    .testTag(if (todos) "switch-todos" else "switch-notes"),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (todos) "To-dos" else "Notes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = fg)
                if (todos && todoCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.heightIn(min = 22.dp).clip(CircleShape).background(bubble).padding(horizontal = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("$todoCount", style = MaterialTheme.typography.labelLarge, color = onColor(bubble))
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
    /** The time chip's words, in place of "by <what was said>" (the to-dos page adds the day). */
    byLabel: String? = null,
    /** True when the day has passed: the time chip turns coral. */
    late: Boolean = false,
    /** When set, the note chip opens the note. */
    onNote: (() -> Unit)? = null,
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
                checkmarkColor = if (look.dark) NightGlow.Night else Color.White,
            ),
        )
        Column(Modifier.weight(1f).padding(top = 12.dp, end = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                item.text,
                style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (done) TextDecoration.LineThrough else null,
                color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            val who = NoteItems.displayWho(item.who, people)
            val by = byLabel ?: item.by?.let { "by $it" }
            if (who != null || by != null || note != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (who != null) PersonChip(who, speakerColor(NoteItems.speakerFor(item.who, people)), small = true)
                    by?.let { if (late) LateChip(it) else FactChip(it) }
                    note?.let { n ->
                        FactChip(
                            n,
                            Modifier.then(if (onNote != null) Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Open the note") { onNote() } else Modifier),
                        )
                    }
                }
            }
            val at = item.atMs
            if (onSource != null && at != null && item.said != null) {
                Text(
                    "▶ " + Speakers.stamp(at) + "  " + item.said,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = "Play from here") { onSource(at) }
                        .semantics { contentDescription = "Said at " + Speakers.stamp(at) + ": " + item.said }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

/** A time chip for a to-do whose day has passed. */
@Composable
private fun LateChip(text: String) {
    val c = if (LocalLook.current.dark) NightGlow.Peach else Confetti.Coral
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (LocalLook.current.dark) c else Color(0xFFB93A1E),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.clip(CircleShape).background(c.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
