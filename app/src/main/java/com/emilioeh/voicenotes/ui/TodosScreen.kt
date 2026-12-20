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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberDatePickerState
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
import java.util.Locale
import java.time.format.DateTimeFormatter

/** A to-do on the to-dos page: the to-do, its note, who it's on (as shown), and the day it's due. */
/** One to-do on the page. [picked] is true when its day was set by hand, not worked out from what was said. */
private data class TodoRow(val loop: Loop, val who: String?, val whoKey: String?, val due: LocalDate?, val picked: Boolean = false)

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
            val ids = loops.map { it.recording.id }.distinct()
            val people = ids.associateWith { NoteItems.people(store, it) }
            val picked = ids.associateWith { store.schedules(it) }
            loops.map { l ->
                val who = NoteItems.displayWho(l.item.who, people[l.recording.id].orEmpty())
                val set = picked[l.recording.id]?.get(l.item.key)?.let { LocalDate.ofEpochDay(it) }
                TodoRow(l, who, who?.trim()?.lowercase(), set ?: TodoTime.resolve(l.item.by, l.recording.createdAt), picked = set != null)
            } to people
        }
    }
    var person by rememberSaveable { mutableStateOf<String?>(null) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    // The to-do whose day is being picked, if any.
    var scheduling by remember { mutableStateOf<TodoRow?>(null) }
    scheduling?.let { r ->
        ScheduleSheet(
            todo = r.loop.item.text,
            current = r.due.takeIf { r.picked },
            today = today,
            onDismiss = { scheduling = null },
        ) { day ->
            scheduling = null
            val said = if (day == null) "Back to what was said" else "Scheduled for " + TodoTime.dayName(day, today)
            vm.scheduleTodo(r.loop.recording.id, r.loop.item.key, day?.toEpochDay(), said)
        }
    }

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
                    PageSwitch(Page.TODOS, todoCount = allOpen.size) { vm.showPage(it) }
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
                                    .forEach { r -> TodoRowView(vm, r, people, today, done = false) { scheduling = r } }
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
private fun TodoRowView(
    vm: AppViewModel,
    r: TodoRow,
    people: Map<String, List<Person>>,
    today: LocalDate,
    done: Boolean,
    onSchedule: (() -> Unit)? = null,
) {
    val rec = r.loop.recording
    val item = r.loop.item
    TodoLine(
        item,
        people[rec.id].orEmpty(),
        done = done,
        note = rec.title,
        byLabel = if (r.picked && r.due != null) "due " + TodoTime.dayName(r.due, today) else TodoTime.label(item.by, r.due, today),
        onSchedule = if (done) null else onSchedule,
        unscheduled = r.due == null,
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

/** The pages at the top of Home: Notes, To-dos, the daily Recap and Links (connections). */
enum class Page(val label: String, val tag: String) {
    NOTES("Notes", "switch-notes"), TODOS("To-dos", "switch-todos"), RECAP("Recap", "switch-recap"), LINKS("Links", "switch-links")
}

/**
 * The Notes | To-dos | Recap switch at the top of Home, the to-dos page and the recap page.
 * To-dos carries a bubble with how many are still open.
 */
@Composable
fun PageSwitch(page: Page, todoCount: Int, onPage: (Page) -> Unit) {
    val look = LocalLook.current
    val accent = if (look.dark) NightGlow.Lavender else Confetti.Violet
    val bubble = if (look.dark) NightGlow.Peach else Confetti.Coral
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).padding(4.dp)
            .testTag("page-switch"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (p in Page.entries) {
            val selected = p == page
            val bg by animateColorAsState(if (selected) accent else Color.Transparent, label = "switch")
            val fg = if (selected) onColor(accent) else MaterialTheme.colorScheme.onSurface
            Row(
                Modifier.weight(1f).height(44.dp).clip(CircleShape).background(bg)
                    .clickable(role = Role.Tab) { if (!selected) onPage(p) }
                    .semantics { this.selected = selected }
                    .testTag(p.tag),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(p.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
                if (p == Page.TODOS && todoCount > 0) {
                    Spacer(Modifier.width(6.dp))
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
    /** When set, a to-do with no day gets a calendar button, and a tap on the day chip changes the day. */
    onSchedule: (() -> Unit)? = null,
    /** True when the to-do has no day yet: shows the calendar button. */
    unscheduled: Boolean = false,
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
                    by?.let {
                        val tap = if (onSchedule != null) Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Change the day") { onSchedule() } else Modifier
                        if (late) LateChip(it, tap) else FactChip(it, tap)
                    }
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
        if (onSchedule != null && unscheduled && !done) {
            IconButton(onClick = onSchedule, modifier = Modifier.padding(top = 2.dp).testTag("schedule")) {
                Icon(Icons.Filled.DateRange, contentDescription = "Schedule", tint = if (look.dark) NightGlow.Lavender else Confetti.Violet)
            }
        }
    }
}

/** A time chip for a to-do whose day has passed. */
@Composable
private fun LateChip(text: String, modifier: Modifier = Modifier) {
    val c = if (LocalLook.current.dark) NightGlow.Peach else Confetti.Coral
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (LocalLook.current.dark) c else Color(0xFFB93A1E),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(CircleShape).background(c.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/**
 * Picks a day for a to-do: quick picks (Today, Tomorrow, This weekend, Next week), a calendar for any
 * other day, and, when a day was picked before, a way back to what was said. Stays on the phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleSheet(
    todo: String,
    current: LocalDate?,
    today: LocalDate,
    onDismiss: () -> Unit,
    onPick: (LocalDate?) -> Unit,
) {
    val look = LocalLook.current
    val accent = if (look.dark) NightGlow.Lavender else Confetti.Violet
    var calendar by remember { mutableStateOf(false) }
    if (calendar) {
        val utc = java.time.ZoneOffset.UTC
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (current ?: today).atStartOfDay(utc).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { calendar = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ms = state.selectedDateMillis
                        calendar = false
                        if (ms != null) onPick(java.time.Instant.ofEpochMilli(ms).atZone(utc).toLocalDate())
                    },
                    enabled = state.selectedDateMillis != null,
                    modifier = Modifier.testTag("schedule-ok"),
                ) { Text("Schedule") }
            },
            dismissButton = { TextButton(onClick = { calendar = false }) { Text("Cancel") } },
        ) { DatePicker(state = state) }
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("schedule-sheet")) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("When will you do it?", style = MaterialTheme.typography.titleLarge)
            Text(todo, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            TodoTime.quickPicks(today).forEach { (name, day) ->
                val on = day == current
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (on) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                        .clickable(role = Role.Button) { onPick(day) }
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .testTag("pick-$name"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US).format(day), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                    .clickable(role = Role.Button) { calendar = true }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("pick-calendar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.DateRange, contentDescription = null, tint = accent)
                Spacer(Modifier.width(12.dp))
                Text("Pick a day on the calendar", style = MaterialTheme.typography.titleMedium)
            }
            if (current != null) {
                TextButton(onClick = { onPick(null) }, modifier = Modifier.testTag("pick-clear")) { Text("Clear the day") }
            }
        }
    }
}
