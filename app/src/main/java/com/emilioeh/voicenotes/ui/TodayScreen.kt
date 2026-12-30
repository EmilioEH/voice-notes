package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.Connections
import com.emilioeh.voicenotes.data.DayRecap
import com.emilioeh.voicenotes.data.Entry
import com.emilioeh.voicenotes.data.Library
import com.emilioeh.voicenotes.data.ListQuery
import com.emilioeh.voicenotes.data.Today
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.work.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The day shown on the recap card, with the days before and after it that have something in them. */
private class RecapGlance(val date: LocalDate, val title: String, val text: String, val counts: String?, val older: LocalDate?, val newer: LocalDate?)

private val TileShape = RoundedCornerShape(26.dp)

/**
 * Today, the page the app opens on: a new link between two things you said or heard, the piece you're
 * partway through, what's still to do, the day's recap and the latest recordings.
 */
@Composable
fun TodayScreen(vm: AppViewModel, actions: AppActions) {
    val core = vm.core
    val store = core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val reads by core.reads.reads.collectAsStateWithLifecycle()
    val folders by core.folders.folders.collectAsStateWithLifecycle()
    val installed by core.models.installed.collectAsStateWithLifecycle()
    val recapVersion by core.recaps.version.collectAsStateWithLifecycle()
    val found by core.connections.links.collectAsStateWithLifecycle()
    val close by core.connections.maybe.collectAsStateWithLifecycle()
    val choices by core.connections.choiceCount.collectAsStateWithLifecycle()
    val listening by core.listener.state.collectAsStateWithLifecycle()
    val today = rememberToday(version)
    val menus = rememberItemMenus(vm)
    val spots = LocalSpots.current
    val openRecap: (LocalDate) -> Unit = { spots.tap("recap"); vm.navigate(Screen.Recap(it.toEpochDay())) }

    val news by produceKept<Pair<Connections.Shown, Boolean>?>(vm, "today:news", null, found, close, choices, recordings, reads, folders) {
        withContext(Dispatchers.Default) { core.connections.news() }
    }
    val openId = listening.readId
    val piece by produceKept<Pair<Read, Int>?>(vm, "today:piece", null, reads, openId) {
        withContext(Dispatchers.Default) { Today.keepListening(reads, openId)?.let { it to Today.minutesLeft(it) } }
    }
    val todos by produceKept<List<Today.OpenTodo>?>(vm, "today:todos", null, recordings, version) {
        withContext(Dispatchers.Default) { Today.openTodos(store) }
    }
    val recent by produceKept<List<Entry>>(vm, "today:recent", emptyList(), recordings, version, reads, folders) {
        withContext(Dispatchers.Default) { Library.entries(store, recordings, reads, folders, null, ListQuery()).take(4) }
    }
    var chosen by rememberSaveable(today.toEpochDay()) { mutableStateOf<Long?>(null) }
    val glance by produceKept<RecapGlance?>(vm, "today:glance", null, recordings, version, reads, recapVersion, chosen, today) {
        withContext(Dispatchers.Default) {
            val days = DayRecap.days(recordings, reads, today)
            val date = chosen?.let { LocalDate.ofEpochDay(it) } ?: Today.recapDay(days, today, core.recaps.get(today) != null)
            val day = DayRecap.load(store, reads, date, today)
            val counts = recapIntro(day, date == today)
            val text = Today.recapText(day, core.recaps.get(date)?.text)
            RecapGlance(
                date = date,
                title = if (date == today) "Today so far" else recapTitle(date, today),
                text = text ?: counts,
                counts = counts.takeIf { text != null },
                older = days.firstOrNull { it.isBefore(date) },
                newer = days.lastOrNull { it.isAfter(date) },
            )
        }
    }

    val hasWhisper = remember(installed) { core.models.installedOf(ModelKind.WHISPER).isNotEmpty() }
    val hasLlm = remember(installed) { core.models.installedOf(ModelKind.LLM).isNotEmpty() }
    val nothingYet = recordings.isEmpty() && reads.isEmpty()
    val frame = LocalFrame.current
    val onDay: (LocalDate) -> Unit = { chosen = it.toEpochDay() }

    val work = workNow(vm)
    val settings by core.settings.values.collectAsStateWithLifecycle()
    val saving by core.mirror.state.collectAsStateWithLifecycle()
    val folderTrouble = when {
        settings.storageUri == null -> "Nothing is saved outside the app yet"
        saving.error != null && saving.error == com.emilioeh.voicenotes.storage.StorageMirror.GONE -> "Can’t reach the folder everything is saved to"
        saving.error != null -> "Not everything is saved to your folder. ${saving.error}"
        else -> null
    }
    // The lists get fixed values: they may be read again halfway through drawing, and must not have changed by then.
    val n = news
    val g = glance
    val latest = recent
    val left: LazyListScope.() -> Unit = {
        if (work != null) item(key = "work") { WorkStrip(work) }
        if (folderTrouble != null) item(key = "folder") { FolderStrip(folderTrouble, actions.pickStorageFolder) }
        if (!hasWhisper || !hasLlm) item(key = "setup") { SetupTile(!hasWhisper, !hasLlm) { vm.navigate(Screen.SettingsPage(SettingsPart.MODELS, it)) } }
        if (!nothingYet) {
            if (n != null) {
                item(key = "hero") { LinkTile(n.first, closeCall = n.second, tall = frame.two) { spots.tap("hero"); vm.openLink(n.first.link) } }
                if (frame.two && g != null) item(key = "recap") { RecapCard(g, lines = 4, onDay) { openRecap(g.date) } }
            } else if (g != null) {
                item(key = "hero") { RecapTile(g, tall = frame.two, onDay) { openRecap(g.date) } }
            }
        }
    }
    val right: LazyListScope.() -> Unit = {
        if (nothingYet) item(key = "first") { FirstNote { actions.onImport(null) } }
        else {
            item(key = "tiles") {
                Pair2(
                    { ListenTile(vm, actions, piece, it) },
                    { TodoTile(vm, todos, it) },
                )
            }
            if (!frame.two && n != null && g != null) item(key = "recap") { RecapCard(g, lines = 2, onDay) { openRecap(g.date) } }
            item(key = "recent-head") { HomeHead("Recent", action = "See all", actionTag = "see-all") { vm.showTab(Tab.LIBRARY) } }
            latest.forEach { e -> item(key = e.key) { EntryRow(vm, e, menus, day = dayLabel(e.createdAt, today).takeIf { it != "Today" }) } }
        }
    }
    HomePage(
        "today-list",
        top = {
            PageTop(
                today.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault())),
                small = today.format(DateTimeFormatter.ofPattern("MMMM d", Locale.getDefault())),
            ) { HomeTools(vm, actions) }
        },
        left = left, right = right, topScrolls = true,
    )
}

/** Two tiles side by side, as tall as the taller one; one above the other when the phone's text is large. */
@Composable
private fun Pair2(a: @Composable (Modifier) -> Unit, b: @Composable (Modifier) -> Unit) {
    if (LocalDensity.current.fontScale > 1.3f) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        a(Modifier.fillMaxWidth()); b(Modifier.fillMaxWidth())
    } else Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        a(Modifier.weight(1f).fillMaxHeight()); b(Modifier.weight(1f).fillMaxHeight())
    }
}

// ------------------------------------------------------------------ work going on

private class Work(val words: AnnotatedString, val waiting: Int, val onClick: (() -> Unit)?)

/** What the phone is busy making, and how much is waiting. Null when there's nothing. */
@Composable
private fun workNow(vm: AppViewModel): Work? {
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val notra by vm.notraBusy.collectAsStateWithLifecycle()
    val fetching by vm.fetching.collectAsStateWithLifecycle()
    val job = current?.job
    val title = job?.let { vm.core.store.get(it.recordingId)?.title }
    val words: AnnotatedString = when {
        importing || notra -> AnnotatedString("Bringing in your recordings")
        fetching -> AnnotatedString("Getting it ready to listen to")
        job is Job.Transcribe -> about("Turning ", title, " into words")
        job is Job.Speakers -> about("Finding who talks in ", title)
        job is Job.Generate -> about("Writing notes for ", title)
        job is Job.NameFolders -> AnnotatedString("Looking for folder ideas")
        job is Job.Recap -> AnnotatedString("Writing a recap")
        job is Job.Connections -> AnnotatedString("Looking for insights")
        else -> return null
    }
    val open: (() -> Unit)? = when {
        title != null && job != null -> { { vm.navigate(Screen.Detail(job.recordingId)) } }
        job is Job.Connections -> { { vm.showTab(Tab.LINKS) } }
        else -> null
    }
    return Work(words, queue.size, open)
}

@Composable
private fun WorkStrip(w: Work) {
    val spots = LocalSpots.current
    Row(
        Modifier.fillMaxWidth().spot("work").clip(RoundedCornerShape(20.dp)).background(homeInk.soft)
            .then(if (w.onClick != null) Modifier.clickable { spots.tap("work"); w.onClick.invoke() } else Modifier)
            .heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag("work"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Ripple()
        Text(w.words, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (w.waiting > 0) Text("${w.waiting} waiting", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shown while what's in the app isn't safe in the user's folder. */
@Composable
private fun FolderStrip(words: String, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(homeInk.soft).clickable(onClick = onPick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag("folder-strip"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(words, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text("Pick a folder", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

private fun about(before: String, title: String?, after: String = ""): AnnotatedString = buildAnnotatedString {
    append(before)
    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(title ?: "a recording") }
    append(after)
}

// ------------------------------------------------------------------ the big tile

/** A link not looked at yet, between two things you said or heard. A tap opens it on the Links page. */
@Composable
private fun LinkTile(s: Connections.Shown, closeCall: Boolean, tall: Boolean, onClick: () -> Unit) {
    val ink = homeInk
    Box(
        Modifier.fillMaxWidth().spot("hero").clip(TileShape).background(ink.hero).clickable(role = Role.Button, onClick = onClick).testTag("hero-link"),
    ) {
        if (tall) JoinedArtWide(Modifier.fillMaxWidth().height(208.dp)) else JoinedArt(Modifier.matchParentSize())
        Column(
            Modifier.fillMaxWidth().heightIn(min = if (tall) 348.dp else 156.dp)
                .padding(start = 18.dp, end = if (tall) 18.dp else 150.dp, top = if (tall) 210.dp else 16.dp, bottom = 16.dp),
            verticalArrangement = if (tall) Arrangement.Bottom else Arrangement.SpaceBetween,
        ) {
            Column {
                Text(if (closeCall) "Close call" else "New insight", style = MaterialTheme.typography.labelLarge, color = ink.onHero)
                Text(linkHeadline(s), style = homeTitle(24, 29), color = ink.onHero, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Source(s.titleA, ink.of(Hue.PINK))
                Source(s.titleB, ink.of(Hue.MINT))
            }
        }
    }
}

/** What the two sides share, as a headline. */
private fun linkHeadline(s: Connections.Shown): String =
    s.link.shared.ifBlank { DayRecap.firstSentence(s.link.why) ?: s.link.a.text }.replaceFirstChar { it.uppercase() }

@Composable
private fun Source(title: String, dot: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(Color.White).padding(2.dp).clip(CircleShape).background(dot))
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = homeInk.onHero, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** On a day with no new link the recap takes the big tile. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RecapTile(g: RecapGlance, tall: Boolean, onDay: (LocalDate) -> Unit, onOpen: () -> Unit) {
    val ink = homeInk
    Box(Modifier.fillMaxWidth().spot("recap").clip(TileShape).background(ink.hero).testTag("hero-recap")) {
        if (!tall) QuietArt(Modifier.matchParentSize())
        Column {
            if (tall) MotifCloth(listOf(cloth[2], cloth[1], cloth[0], cloth[3], cloth[7], cloth[4]), columns = 3)
            Column(Modifier.padding(start = 18.dp, end = if (tall) 18.dp else 116.dp, top = if (tall) 18.dp else 16.dp, bottom = if (tall) 18.dp else 16.dp)) {
                Text(g.title, style = homeTitle(24, 29), color = ink.onHero, modifier = Modifier.testTag("recap-day-title"))
                Text(g.text, style = MaterialTheme.typography.bodyLarge, color = ink.onHero, maxLines = if (tall) 6 else 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                if (tall && g.counts != null) Text(g.counts, style = MaterialTheme.typography.bodyMedium, color = ink.onHero.copy(alpha = 0.85f), modifier = Modifier.padding(top = 8.dp))
                // On a narrow phone or with large text the arrows go under the button instead of being squeezed.
                androidx.compose.foundation.layout.FlowRow(
                    Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    HeroButton("Read the recap", "recap-open", onOpen)
                    g.older?.let { d -> HeroArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Day before", "recap-older") { onDay(d) } }
                    g.newer?.let { d -> HeroArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Day after", "recap-newer") { onDay(d) } }
                }
            }
        }
    }
}

@Composable
private fun HeroButton(label: String, tag: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = Color.White, contentColor = Confetti.Ink, modifier = Modifier.testTag(tag)) {
        Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun HeroArrow(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = Color.White.copy(alpha = 0.18f), contentColor = homeInk.onHero, modifier = Modifier.size(44.dp).testTag(tag)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp)) }
    }
}

// ------------------------------------------------------------------ listening and to-dos

/** The piece you're partway through: how much is left and a button that plays on from there. */
@Composable
private fun ListenTile(vm: AppViewModel, actions: AppActions, piece: Pair<Read, Int>?, modifier: Modifier) {
    val ink = homeInk
    if (piece == null) {
        var open by remember { mutableStateOf(false) }
        var link by remember { mutableStateOf(false) }
        Column(modifier.heightIn(min = 128.dp).clip(TileShape).background(ink.listen).padding(start = 16.dp, end = 12.dp, top = 15.dp, bottom = 6.dp).testTag("listen-none")) {
            Text("Something to listen to?", style = homeTitle(19, 23), color = ink.onListen)
            Text("Paste a link or add a book", style = MaterialTheme.typography.bodyMedium, color = ink.listenMute, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.weight(1f))
            Box {
                Row(
                    Modifier.offset(x = (-4).dp).clip(CircleShape).clickable(role = Role.Button) { open = true }.heightIn(min = 44.dp).padding(horizontal = 4.dp).testTag("listen-add"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = ink.onListen, modifier = Modifier.size(22.dp))
                    Text("Add", style = MaterialTheme.typography.titleMedium, color = ink.onListen)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(text = { Text("Paste link") }, onClick = { open = false; link = true })
                    DropdownMenuItem(text = { Text("Upload file") }, onClick = { open = false; actions.onImport(null) })
                }
            }
        }
        if (link) PasteLinkDialog(onDismiss = { link = false }) { l -> link = false; vm.importLink(l) }
        return
    }
    val (r, left) = piece
    val spots = LocalSpots.current
    val open = { spots.tap("listen"); vm.navigate(Screen.Focus(r.id)) }
    Column(
        modifier.heightIn(min = 174.dp).spot("listen").clip(TileShape).background(ink.listen).clickable(onClick = open)
            .padding(start = 16.dp, end = 16.dp, top = 15.dp, bottom = 14.dp).testTag("listen"),
    ) {
        Text("Keep listening", style = MaterialTheme.typography.labelLarge, color = ink.listenMute)
        Text(r.title, style = homeTitle(19, 23), color = ink.onListen, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        Spacer(Modifier.weight(1f))
        Text(Today.minutesText(left) + " left", style = MaterialTheme.typography.bodyMedium, color = ink.listenMute, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WindingProgress(Today.fraction(r), Modifier.weight(1f).height(24.dp))
            Surface(
                onClick = {
                    // The player starts a piece it wasn't on by itself; one it's already on has to be told.
                    if (vm.core.listener.state.value.readId == r.id) vm.core.listener.play()
                    open()
                },
                shape = CircleShape, color = ink.onListen, contentColor = ink.dock, modifier = Modifier.size(46.dp).testTag("listen-play"),
            ) { Box(contentAlignment = Alignment.Center) { Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_play), contentDescription = "Play", modifier = Modifier.size(26.dp)) } }
        }
    }
}

/** What's still to do: how many, and the first two to tick off right here. */
@Composable
private fun TodoTile(vm: AppViewModel, todos: List<Today.OpenTodo>?, modifier: Modifier) {
    val ink = homeInk
    val list = todos.orEmpty()
    val spots = LocalSpots.current
    val open = { spots.tap("todos"); vm.navigate(Screen.Todos) }
    Column(
        modifier.heightIn(min = if (list.isEmpty()) 128.dp else 174.dp).spot("todos").clip(TileShape).background(ink.todo).clickable(onClick = open)
            .padding(start = 16.dp, end = 12.dp, top = 15.dp, bottom = 10.dp).testTag("todos"),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("To-dos", style = homeTitle(19, 23), color = ink.onTodo, modifier = Modifier.alignByBaseline())
            if (list.isNotEmpty()) Text("${list.size} open", style = MaterialTheme.typography.titleMedium, color = ink.onTodo, modifier = Modifier.alignByBaseline(), maxLines = 1)
        }
        if (list.isEmpty()) {
            if (todos != null) Text("All done. Nothing is waiting on you.", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = ink.onTodo)
            return@Column
        }
        Spacer(Modifier.weight(1f).heightIn(min = 6.dp))
        list.take(2).forEach { t ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .toggleable(value = false, role = Role.Checkbox) { vm.tickTodo(t.loop.recording.id, t.loop.item.key, true) }
                    .padding(vertical = 4.dp).testTag("todo-tick"),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top,
            ) {
                Box(Modifier.size(20.dp).clip(RoundedCornerShape(7.dp)).background(ink.onTodo).padding(2.dp).clip(RoundedCornerShape(5.dp)).background(ink.todo))
                Text(
                    t.loop.item.text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 19.sp), fontWeight = FontWeight.Medium,
                    color = ink.onTodo, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
            }
        }
        if (list.size > 2) Text("${list.size - 2} more", style = MaterialTheme.typography.labelLarge, color = ink.onTodo, modifier = Modifier.padding(start = 29.dp, top = 4.dp))
        else Spacer(Modifier.weight(1f))
    }
}

// ------------------------------------------------------------------ the recap card

@Composable
private fun RecapCard(g: RecapGlance, lines: Int, onDay: (LocalDate) -> Unit, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().spot("recap").clip(TileShape).background(homeInk.panel).clickable(onClick = onOpen).animateContentSize()
            .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp).testTag("recap-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(g.title, style = homeTitle(22, 28), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("recap-day-title"))
            Arrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Day before", "recap-older", g.older, onDay)
            Arrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Day after", "recap-newer", g.newer, onDay)
        }
        Text(g.text, style = MaterialTheme.typography.bodyLarge, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 12.dp))
        if (lines > 2 && g.counts != null) Text(g.counts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp, end = 12.dp))
        LinkText("Read the full recap", "recap-open", onOpen, Modifier.offset(x = (-4).dp))
    }
}

@Composable
private fun Arrow(icon: ImageVector, label: String, tag: String, to: LocalDate?, onDay: (LocalDate) -> Unit) {
    IconButton(onClick = { to?.let(onDay) }, enabled = to != null, modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp))
    }
}

// ------------------------------------------------------------------ a brand-new app

/** What still has to be downloaded once: the speech model, the summary model or both. */
@Composable
private fun SetupTile(needsSpeech: Boolean, needsNotes: Boolean, open: (ModelKind) -> Unit) {
    val ink = homeInk
    Column(Modifier.fillMaxWidth().clip(TileShape).background(ink.hero).padding(18.dp).testTag("setup")) {
        Text(if (needsSpeech && needsNotes) "Two downloads and you’re set" else "One download and you’re set", style = homeTitle(22, 28), color = ink.onHero)
        Text("Your recordings stay on your phone. You only do this once, on Wi-Fi.", style = MaterialTheme.typography.bodyLarge, color = ink.onHero, modifier = Modifier.padding(top = 4.dp))
        if (needsSpeech) Download("Turn speech into words", "The speech model", "get-speech") { open(ModelKind.WHISPER) }
        if (needsNotes) Download("Write notes and to-dos", "The summary model", "get-notes") { open(ModelKind.LLM) }
    }
}

@Composable
private fun Download(what: String, model: String, tag: String, onGet: () -> Unit) {
    val c = homeInk.onHero
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(what, style = MaterialTheme.typography.titleMedium, color = c)
            Text(model, style = MaterialTheme.typography.bodyMedium, color = c)
        }
        HeroButton("Get it", tag, onGet)
    }
}

/** What to do first, before there's anything to show. */
@Composable
private fun FirstNote(onImport: () -> Unit) {
    val ink = homeInk
    Column(Modifier.fillMaxWidth().clip(TileShape).background(ink.panel).testTag("first-note")) {
        if (LocalFrame.current.two) MotifCloth(cloth, columns = 4) else MotifCloth(cloth.take(6), columns = 6)
        Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 18.dp)) {
            Text("Record your first note", style = homeTitle(22, 28))
            Text(
                "Tap the ${if (ink.dark) "white" else "orange"} button and talk. Your day, your to-dos and anything you listen to will show up on this page.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp),
            )
            Surface(onClick = onImport, shape = CircleShape, color = ink.soft, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 14.dp).testTag("first-import")) {
                Box(Modifier.heightIn(min = 46.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) { Text("Bring in a file", style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}
