package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.data.DayRecap
import com.emilioeh.voicenotes.data.Loop
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.Person
import com.emilioeh.voicenotes.data.TodoTime
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.work.Job
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private data class RecapData(
    val days: List<LocalDate>,
    val day: DayRecap.Day,
    /** The "In short" paragraph's stamp for the day's notes as they are now, to tell when it's out of date. */
    val stamp: Long,
    /** People per recording, for every to-do shown. */
    val people: Map<String, List<Person>>,
    /** The day each to-do shown is due, set by hand or worked out from what was said. */
    val due: Map<String, LocalDate?>,
    val picked: Set<String>,
)

private fun loopKey(l: Loop) = l.recording.id + "|" + l.item.key

/**
 * The daily recap: one day at a time, with what was talked about, what was learned and decided,
 * what was listened to, and what to follow up on. The third page on the Notes | To-dos | Recap switch.
 * Arrows step to the days before and after that have something in them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecapScreen(vm: AppViewModel, host: @Composable () -> Unit, actions: AppActions) {
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val recapVersion by vm.core.recaps.version.collectAsStateWithLifecycle()
    val recorder by RecordingService.state.collectAsStateWithLifecycle()
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val modelList by vm.core.models.models.collectAsStateWithLifecycle()
    val hasLlm = remember(modelList) { vm.core.models.selected(ModelKind.LLM) != null }
    val today = remember(version) { LocalDate.now() }
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    val date = chosen?.let { LocalDate.ofEpochDay(it) }?.takeIf { !it.isAfter(today) } ?: today

    val data by produceState<RecapData?>(null, recordings, version, reads, date, today) {
        value = withContext(Dispatchers.Default) {
            val day = DayRecap.load(store, reads, date, today)
            val loops = day.notes.flatMap { it.todos } + day.alsoDue
            val ids = loops.map { it.recording.id }.distinct()
            val people = ids.associateWith { NoteItems.people(store, it) } + day.notes.associate { it.recording.id to it.people }
            val schedules = ids.associateWith { store.schedules(it) }
            val picked = HashSet<String>()
            val due = loops.associate { l ->
                val set = schedules[l.recording.id]?.get(l.item.key)?.let { LocalDate.ofEpochDay(it) }
                if (set != null) picked += loopKey(l)
                loopKey(l) to (set ?: TodoTime.resolve(l.item.by, l.recording.createdAt))
            }
            RecapData(
                days = DayRecap.days(recordings, reads, today),
                day = day,
                stamp = DayRecap.stamp(store, day.notes.filter { it.hasNotes }.map { it.recording.id }),
                people = people,
                due = due,
                picked = picked,
            )
        }
    }
    val written = remember(date, recapVersion) { vm.core.recaps.get(date) }
    val writing = (current?.job as? Job.Recap)?.day == date.toEpochDay()
    val waiting = queue.any { it is Job.Recap && it.day == date.toEpochDay() }

    var scheduling by remember { mutableStateOf<Loop?>(null) }
    scheduling?.let { l ->
        val d = data
        ScheduleSheet(
            todo = l.item.text,
            current = d?.due?.get(loopKey(l))?.takeIf { d.picked.contains(loopKey(l)) },
            today = today,
            onDismiss = { scheduling = null },
        ) { day ->
            scheduling = null
            val said = if (day == null) "Back to what was said" else "Scheduled for " + TodoTime.dayName(day, today)
            vm.scheduleTodo(l.recording.id, l.item.key, day?.toEpochDay(), said)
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
            val d = data
            val openCount = remember(version, recordings) { NoteItems.loops(store).count { it.doneAt == null } }
            LazyColumn(
                Modifier.fillMaxSize().testTag("recap-list"),
                contentPadding = PaddingValues(side, 8.dp, side, 128.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "switch") { PageSwitch(Page.RECAP, todoCount = openCount) { vm.showPage(it) } }
                item(key = "day") {
                    val days = d?.days ?: listOf(today)
                    val i = days.indexOf(date)
                    val older = days.getOrNull(if (i < 0) days.indexOfFirst { it.isBefore(date) } else i + 1)
                    val newer = if (i > 0) days[i - 1] else days.lastOrNull { it.isAfter(date) }
                    DayPicker(date, today, older, newer) { chosen = it.toEpochDay() }
                }
                if (d == null) return@LazyColumn
                val day = d.day
                item(key = "intro") {
                    Text(
                        intro(day, date == today),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("recap-intro"),
                    )
                }

                // In short: the model's few sentences about the day.
                if (day.notes.isNotEmpty()) {
                    item(key = "short") {
                        InShort(
                            hasNotes = day.notes.any { it.hasNotes },
                            text = written?.text,
                            stale = written != null && written.stamp != d.stamp,
                            madeAt = written?.madeAt,
                            busy = writing || waiting,
                            live = if (writing) current?.liveText.orEmpty() else "",
                            hasModel = hasLlm,
                            onWrite = { vm.core.jobs.writeRecap(date) },
                        )
                    }
                }

                if (day.notes.isNotEmpty()) {
                    item(key = "talked-head") { RecapHead("What you talked about", day.notes.size, recapColor(0)) }
                    day.notes.forEach { n ->
                        item(key = "rec-" + n.recording.id) { TalkedRow(n, day.you) { vm.navigate(Screen.Detail(n.recording.id)) } }
                    }
                }

                // Only the few things worth keeping, not every key point (see NoteDay.learned).
                val points = day.notes.flatMap { n -> n.learned.map { n to it } }
                if (points.isNotEmpty() || day.heard.isNotEmpty()) {
                    item(key = "learned-head") { RecapHead("What you learned", points.size + day.heard.size, recapColor(1)) }
                }
                if (points.isNotEmpty()) {
                    item(key = "points") {
                        var all by rememberSaveable(date) { mutableStateOf(false) }
                        Panel(Modifier.fillMaxWidth().animateContentSize().testTag("recap-points")) {
                            Column(Modifier.padding(vertical = 6.dp)) {
                                val shown = if (all) points else points.take(6)
                                shown.forEach { (n, p) ->
                                    val first = p.moments.firstOrNull()
                                    PointRow(
                                        text = p.text,
                                        from = listOfNotNull(
                                            if (n.casual) "Said to yourself" else null,
                                            if (day.notes.size > 1) n.recording.title else null,
                                        ).joinToString(" · ").ifEmpty { null },
                                        onClick = {
                                            vm.navigate(
                                                Screen.Detail(
                                                    n.recording.id,
                                                    first?.let { Jump(atMs = it.first, text = it.second, play = true) }
                                                        ?: Jump(section = if (n.casual) "Said to yourself" else "Key points"),
                                                ),
                                            )
                                        },
                                    )
                                }
                                if (points.size > 6) {
                                    TextButton(onClick = { all = !all }, modifier = Modifier.padding(horizontal = 8.dp)) {
                                        Text(if (all) "Show fewer" else "Show all ${points.size}")
                                    }
                                }
                            }
                        }
                    }
                }
                day.heard.forEach { h ->
                    item(key = "heard-" + h.read.id) {
                        HeardRow(h, onOpen = { vm.navigate(Screen.Focus(h.read.id)) }) { m -> vm.listenFrom(h.read.id, m.sentence) }
                    }
                }

                val decisions = day.notes.flatMap { n -> n.decisions.map { n to it } }
                if (decisions.isNotEmpty()) {
                    item(key = "decided-head") { RecapHead("What was decided", decisions.size, recapColor(2)) }
                    item(key = "decided") {
                        Panel(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(vertical = 6.dp)) {
                                decisions.forEach { (n, it) ->
                                    val who = NoteItems.displayWho(it.who, n.people)
                                    PointRow(
                                        text = (who?.let { w -> "$w: " } ?: "") + it.text,
                                        from = if (day.notes.size > 1) n.recording.title else null,
                                        onClick = {
                                            vm.navigate(
                                                Screen.Detail(
                                                    n.recording.id,
                                                    if (it.atMs != null) Jump(atMs = it.atMs, text = it.said.orEmpty(), play = true) else Jump(section = "Decisions"),
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                val todos = day.notes.flatMap { it.todos }
                val follow = todos.filter { it.doneAt == null } + day.alsoDue + todos.filter { it.doneAt != null }
                if (follow.isNotEmpty()) {
                    item(key = "follow-head") { RecapHead("To follow up", follow.count { it.doneAt == null }, recapColor(3)) }
                    item(key = "follow") {
                        Panel(Modifier.fillMaxWidth().animateContentSize().testTag("recap-todos")) {
                            Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                                var earlierShown = false
                                follow.forEach { l ->
                                    if (l in day.alsoDue && !earlierShown) {
                                        earlierShown = true
                                        Text(
                                            "From earlier days, due now",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 2.dp),
                                        )
                                    }
                                    FollowRow(vm, l, d, today, onSchedule = { scheduling = l })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun intro(day: DayRecap.Day, isToday: Boolean): String {
    if (day.isEmpty) {
        val due = day.alsoDue.size
        return when {
            isToday && due > 0 -> "Nothing recorded or listened to yet today. " +
                (if (due == 1) "1 thing from earlier days is due." else "$due things from earlier days are due.")
            isToday -> "Nothing yet today. What you record or listen to shows up here."
            else -> "Nothing recorded or listened to on this day."
        }
    }
    val parts = listOfNotNull(
        day.notes.size.takeIf { it > 0 }?.let { if (it == 1) "1 recording" else "$it recordings" },
        day.heard.size.takeIf { it > 0 }?.let { if (it == 1) "1 piece listened to" else "$it pieces listened to" },
        (day.notes.sumOf { n -> n.todos.count { it.doneAt == null } } + day.alsoDue.size).takeIf { it > 0 }
            ?.let { if (it == 1) "1 thing to follow up" else "$it things to follow up" },
    )
    return when (parts.size) {
        1 -> parts[0]
        2 -> parts[0] + " and " + parts[1]
        else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }.replaceFirstChar { it.uppercase() } + "."
}

/** "Today", "Yesterday" or "Monday, Dec 15", with arrows to the days before and after that have something. */
@Composable
private fun DayPicker(date: LocalDate, today: LocalDate, older: LocalDate?, newer: LocalDate?, onPick: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("recap-day"), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { older?.let(onPick) }, enabled = older != null, modifier = Modifier.testTag("recap-older")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Day before")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(dayTitle(date, today), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (date == today || date == today.minusDays(1)) {
                Text(
                    date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.getDefault())),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = { newer?.let(onPick) }, enabled = newer != null, modifier = Modifier.testTag("recap-newer")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Day after")
        }
    }
}

private fun dayTitle(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(
        DateTimeFormatter.ofPattern(if (date.year == today.year) "EEEE, MMM d" else "EEE, MMM d, yyyy", Locale.getDefault()),
    )
}

@Composable
private fun InShort(
    hasNotes: Boolean,
    text: String?,
    stale: Boolean,
    madeAt: Long?,
    busy: Boolean,
    live: String,
    hasModel: Boolean,
    onWrite: () -> Unit,
) {
    val look = LocalLook.current
    val accent = if (look.dark) NightGlow.Lavender else Confetti.Violet
    Panel(Modifier.fillMaxWidth().animateContentSize().testTag("recap-short")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("In short", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = accent)
            when {
                busy && text == null -> {
                    Text(
                        live.ifBlank { "Writing the recap on your phone…" },
                        style = MaterialTheme.typography.bodyLarge,
                        fontStyle = if (live.isBlank()) FontStyle.Italic else FontStyle.Normal,
                    )
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                text != null -> {
                    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("recap-short-text"))
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (stale && hasModel) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "There are newer notes since this was written.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onWrite, modifier = Modifier.testTag("recap-update")) { Text("Update") }
                        }
                    } else if (madeAt != null) {
                        Text(
                            "Written on your phone at " + Instant.ofEpochMilli(madeAt).atZone(ZoneId.systemDefault()).toLocalTime()
                                .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                !hasNotes -> Text(
                    "This shows up once the notes for this day's recordings are made.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                !hasModel -> Text(
                    "Download a summary model to get a few written lines about the day.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    Text(
                        "A few lines about the day, written on your phone from the notes below.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onWrite, modifier = Modifier.testTag("recap-write")) { Text("Write the recap") }
                }
            }
        }
    }
}

/** A section's title with its color dot and count. */
@Composable
private fun RecapHead(title: String, count: Int, color: Color) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (count > 0) Text("$count", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun recapColor(i: Int): Color {
    val dark = LocalLook.current.dark
    return when (i) {
        0 -> if (dark) NightGlow.Sky else Confetti.Sky
        1 -> if (dark) NightGlow.Mint else Confetti.Mint
        2 -> if (dark) NightGlow.Lavender else Confetti.Violet
        else -> if (dark) NightGlow.Peach else Confetti.Coral
    }
}

/** One recording of the day: when and how long, its title, who was there and the start of its overview. */
@Composable
private fun TalkedRow(n: DayRecap.NoteDay, you: String?, onClick: () -> Unit) {
    val rec = n.recording
    val time = Instant.ofEpochMilli(rec.createdAt).atZone(ZoneId.systemDefault()).toLocalTime()
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    val mins = (rec.durationMs / 60_000).toInt()
    val length = if (mins < 1) "under a minute" else "$mins min"
    // Not you: you're at every one of your recordings.
    val names = n.people.map { it.name }.filterNot { it.startsWith("Speaker ") || it == you }
    Panel(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).clickable(onClick = onClick).testTag("recap-rec")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "$time · $length" + if (names.isNotEmpty()) " · with " + names.joinToString(", ") else "",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(rec.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                DayRecap.firstSentence(n.overview) ?: "Notes aren't made yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = if (n.hasNotes) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A key point or decision: tap to hear where it was said. */
@Composable
private fun PointRow(text: String, from: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text("•", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(end = 10.dp))
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            if (from != null) {
                Text(from, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A piece listened to that day, how far along it is, and the passages marked that day. */
@Composable
private fun HeardRow(h: DayRecap.Heard, onOpen: () -> Unit, onMoment: (com.emilioeh.voicenotes.listen.Moment) -> Unit) {
    val r = h.read
    val pct = if (r.sentences > 0) ((r.position + 1) * 100 / r.sentences).coerceIn(0, 100) else 0
    Panel(Modifier.fillMaxWidth().testTag("recap-heard")) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "Listened to" + (if (r.site.isNotBlank()) " · " + r.site else "") + if (pct > 0) " · $pct% through" else "",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(r.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            if (h.moments.isNotEmpty()) {
                Text(
                    if (h.moments.size == 1) "1 passage you marked" else "${h.moments.size} passages you marked",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp),
                )
                h.moments.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onMoment(m) }.padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Box(Modifier.width(3.dp).height(40.dp).clip(CircleShape).background(recapColor(1)))
                        Spacer(Modifier.width(10.dp))
                        Text(m.text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis, fontStyle = FontStyle.Italic)
                    }
                }
            }
        }
    }
}

@Composable
private fun FollowRow(vm: AppViewModel, l: Loop, d: RecapData, today: LocalDate, onSchedule: () -> Unit) {
    val rec = l.recording
    val item = l.item
    val due = d.due[loopKey(l)]
    val done = l.doneAt != null
    val picked = d.picked.contains(loopKey(l))
    TodoLine(
        item,
        d.people[rec.id].orEmpty(),
        done = done,
        note = rec.title,
        byLabel = if (picked && due != null) "due " + TodoTime.dayName(due, today) else TodoTime.label(item.by, due, today),
        onSchedule = if (done) null else onSchedule,
        unscheduled = due == null,
        late = !done && TodoTime.group(due, today) == TodoTime.When.PAST_DUE,
        onNote = { vm.navigate(Screen.Detail(rec.id)) },
        onSource = { at -> vm.navigate(Screen.Detail(rec.id, Jump(atMs = at, text = item.said.orEmpty(), play = true))) },
    ) { vm.tickTodo(rec.id, item.key, it) }
}
