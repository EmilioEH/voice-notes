package com.emilioeh.voicenotes.ui

import android.content.Context
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.animation.animateContentSize
import android.content.Intent
import android.media.MediaPlayer
import android.webkit.MimeTypeMap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import com.emilioeh.voicenotes.data.NoteItem
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.NotesFormat
import com.emilioeh.voicenotes.data.Person
import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import com.emilioeh.voicenotes.work.Notifier
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.Speakers
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.work.Job
import com.emilioeh.voicenotes.work.JobProgress
import kotlinx.coroutines.delay
import java.io.File

val LANGUAGES = listOf(
    "auto" to "Detect automatically",
    "en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian",
    "pt" to "Portuguese", "nl" to "Dutch", "pl" to "Polish", "ru" to "Russian", "uk" to "Ukrainian",
    "tr" to "Turkish", "ar" to "Arabic", "hi" to "Hindi", "zh" to "Chinese", "ja" to "Japanese",
    "ko" to "Korean", "vi" to "Vietnamese", "id" to "Indonesian", "tl" to "Tagalog",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(vm: AppViewModel, id: String, host: @Composable () -> Unit, jump: Jump? = null) {
    val ctx = LocalContext.current
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val errors by vm.core.jobs.errors.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val rec = recordings.firstOrNull { it.id == id }

    if (rec == null) {
        LaunchedEffect(Unit) { vm.leave { it is Screen.Detail && it.id == id } }
        return
    }

    val transcript = remember(id, version) { store.transcript(id) }
    val people = remember(id, version) { NoteItems.people(store, id) }
    var renamingPerson by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    // A suggested new folder this recording is part of: a dot on the menu, and the idea in a sheet.
    val newFolders by vm.core.folderIdeas.newFolders.collectAsStateWithLifecycle()
    val newFolderIdea = newFolders.firstOrNull { "rec:$id" in it.keys }
    var ideaSheet by remember { mutableStateOf(false) }
    if (ideaSheet && newFolderIdea != null) NewFolderIdeasSheet(vm, listOf(newFolderIdea), onDismiss = { ideaSheet = false })
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var advanced by rememberSaveable(id) { mutableStateOf(false) }
    var copyShare by rememberSaveable(id) { mutableStateOf(false) }
    val seekTo = remember { mutableStateOf<Long?>(null) }
    val playPos = remember(id) { mutableLongStateOf(0L) }
    val playing = remember(id) { mutableStateOf(false) }
    val hasSpeech = remember(installed, settings) { vm.core.models.selected(ModelKind.WHISPER) != null }
    val hasLlm = remember(installed, settings) { vm.core.models.selected(ModelKind.LLM) != null }

    val progress = current?.takeIf { it.job.recordingId == id }
    val waiting = queue.filter { it.recordingId == id }
    val jobsHere = listOfNotNull(progress?.job) + waiting
    // Just recorded with live text: the last piece of the transcript is being written.
    val recorder by com.emilioeh.voicenotes.work.RecordingService.state.collectAsStateWithLifecycle()
    val finishingHere = recorder.finishingId == id
    val transcribing = finishingHere || jobsHere.any { it is Job.Transcribe || it is Job.Speakers }
    fun making(t: OutputType) = jobsHere.any { it is Job.Generate && it.type == t }
    val seek: (Long) -> Unit = { seekTo.value = it }
    // Opened from a to-do's source line: play from that moment.
    LaunchedEffect(jump) { if (jump?.play == true && jump.atMs >= 0) seekTo.value = jump.atMs }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = {},
                navigationIcon = { BackButton { vm.back() } },
                actions = {
                    Box {
                        OverflowButton(dot = newFolderIdea != null) { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (newFolderIdea != null) {
                                DropdownMenuItem(
                                    text = { Text("Folder idea: ${newFolderIdea.name ?: "new folder"}") },
                                    trailingIcon = { IdeaDot() },
                                    onClick = { menu = false; ideaSheet = true },
                                    modifier = Modifier.testTag("menu-folder-idea"),
                                )
                            }
                            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; moving = true })
                            if (transcript != null) {
                                DropdownMenuItem(text = { Text("Copy or share text") }, onClick = { menu = false; copyShare = true })
                            }
                            DropdownMenuItem(text = { Text("Share audio file") }, onClick = {
                                menu = false
                                shareFile(ctx, store.audioFile(rec), rec.title)
                            })
                            if (transcript != null) {
                                DropdownMenuItem(text = { Text("Share everything as a text file") }, onClick = {
                                    menu = false
                                    shareTextFile(ctx, rec.title, fullExport(vm, rec, transcript))
                                })
                            }
                            DropdownMenuItem(text = { Text("Advanced") }, onClick = { menu = false; advanced = true })
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; deleting = true })
                        }
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                Box(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(Modifier.widthIn(max = ReadableWidth)) {
                        Player(store.audioFile(rec), rec.durationMs, seekTo, playPos, playing)
                    }
                }
            }
        },
        snackbarHost = host,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .readableWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            NoteHeader(rec, people, onRename = { renaming = true }, onPerson = { renamingPerson = it }, onSeek = seek)
            if (rec.folderId == null) FolderIdeaBanner(vm, "rec:$id", onOther = { moving = true })
            errors[id]?.let { ErrorCard(it) }
            if (progress != null) ProgressCard(progress) { vm.core.jobs.cancel(progress.job) }
            if (waiting.isNotEmpty()) {
                Text(
                    "Up next: " + waiting.joinToString(", ") { jobLabel(it) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (transcript == null) {
                val live = progress?.liveSegments.orEmpty()
                if (live.isNotEmpty()) {
                    SectionHeader("Transcript")
                    SegmentList(live, emptyMap(), emptyList(), seek, {})
                } else if (finishingHere) {
                    SectionHeader("Transcript")
                    Text(
                        "Finishing the transcript…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (!transcribing) {
                    GetStarted(vm, rec, hasSpeech, hasLlm)
                }
            } else {
                NotesSections(vm, rec, version, progress, makingNotes = jobsHere.any { it is Job.Generate && it.type.isNotes }, hasLlm, people, seek, jump)
                AskSection(vm, rec, version, progress, making(OutputType.ASK), hasLlm)
                TranscriptSection(
                    vm, rec, transcript, version, progress, playPos, playing,
                    transcribing = transcribing, makingClean = making(OutputType.CLEAN), hasLlm = hasLlm, onSeek = seek,
                    jump = jump?.takeIf { it.atMs >= 0 && it.section == null },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (advanced) {
        ModalBottomSheet(onDismissRequest = { advanced = false }) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Advanced", style = MaterialTheme.typography.titleLarge)
                AdvancedSection(vm, rec, transcript, version, busy = jobsHere.isNotEmpty(), hasLlm = hasLlm)
            }
        }
    }

    if (copyShare && transcript != null) {
        ModalBottomSheet(onDismissRequest = { copyShare = false }) {
            CopyShareSheet(vm, rec, transcript, version)
        }
    }

    if (renaming) {
        var name by remember { mutableStateOf(rec.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) store.save(rec.copy(title = name.trim(), titleBy = Recording.TITLE_USER))
                    renaming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    renamingPerson?.let { k ->
        RenameSpeakerDialog(
            current = people.firstOrNull { it.speaker == k }?.name ?: "Speaker ${k + 1}",
            onDismiss = { renamingPerson = null },
        ) { name ->
            renamingPerson = null
            vm.renameSpeaker(rec.id, k, name)
        }
    }
    if (moving) {
        MoveToFolderDialog(vm = vm, currentFolderId = rec.folderId, onDismiss = { moving = false }, itemKey = "rec:$id") { target ->
            moving = false
            vm.moveToFolder(id, target)
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete this recording?") },
            text = { Text("The audio, transcript and summaries will be removed from your phone. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    vm.deleteRecording(id)
                    vm.back()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

private fun jobLabel(j: Job) = when (j) {
    is Job.Transcribe -> "transcript"
    is Job.Speakers -> "speaker labels"
    is Job.Generate -> if (j.type.isNotes) "notes" else j.type.label.lowercase()
    is Job.NameFolders -> "folder names"
    is Job.Recap -> "daily recap"
    is Job.Connections -> "connections"
}

@Composable
private fun ErrorCard(msg: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Text(
            "Something went wrong: $msg",
            Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun SectionHeader(title: String, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        actions()
    }
}

/**
 * Copy or share one part of the note. Kept in the note's menu, so the page itself has no row of
 * copy and share icons on every section.
 */
@Composable
private fun CopyShareSheet(vm: AppViewModel, rec: Recording, transcript: List<Segment>, version: Long) {
    val ctx = LocalContext.current
    val store = vm.core.store
    val parts = remember(rec.id, version) {
        fun out(t: OutputType) = store.output(rec.id, t)?.let { NotesFormat.withoutKind(Notifier.stripMadeWith(it)) }?.takeIf { it.isNotBlank() }
        val names = store.speakerNames(rec.id)
        val question = store.askQuestion(rec.id)
        listOfNotNull(
            out(OutputType.SUMMARY)?.let { (if (NotesFormat.isNewShape(it)) "Overview and key points" else "Summary") to it },
            out(OutputType.DECISIONS)?.let { "Decisions" to it },
            out(OutputType.AGREEMENTS)?.let { "Agreements" to it },
            out(OutputType.TODOS)?.let { "To-dos" to it },
            out(OutputType.ASK)?.let { a -> "Answer" to (if (question != null) "$question\n\n$a" else a) },
            "Transcript" to Speakers.text(transcript, names),
            out(OutputType.CLEAN)?.let { "Clean transcript" to it },
        )
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 12.dp, bottom = 24.dp),
    ) {
        Text("Copy or share text", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
        parts.forEach { (label, text) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { copyToClipboard(ctx, "${rec.title}: $label", text); vm.message("Copied") }) { Text("Copy") }
                TextButton(onClick = { shareText(ctx, "${rec.title}: $label", text) }) { Text("Share") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoteHeader(rec: Recording, people: List<Person>, onRename: () -> Unit, onPerson: (Int) -> Unit, onSeek: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RecordingShape(rec.id, people.map { it.speaker }, 56.dp, lands = true)
        Text(
            rec.title,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.clickable(onClickLabel = "Rename", onClick = onRename),
        )
        Text(
            listOfNotNull(
                formatDate(rec.createdAt),
                rec.durationMs.takeIf { it > 0 }?.let { formatDuration(it) },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (people.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                people.forEach { p -> PersonChip(p.name, speakerColor(p.speaker), onClick = { onPerson(p.speaker) }) }
            }
        }
        if (rec.bookmarks.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rec.bookmarks.forEach { at ->
                    AssistChip(
                        onClick = { onSeek(at) },
                        shape = CircleShape,
                        label = { Text(formatDuration(at)) },
                        leadingIcon = { Icon(Icons.Filled.Star, contentDescription = "Marked moment", Modifier.size(AssistChipDefaults.IconSize)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun GetStarted(vm: AppViewModel, rec: Recording, hasSpeech: Boolean, hasLlm: Boolean) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Make notes from this recording", style = MaterialTheme.typography.titleMedium)
            Text(
                if (hasLlm) "A transcript with who said what, then a summary, what was agreed, to-dos and a title. It all runs on your phone."
                else "A transcript with who said what, made on your phone. Download a summary model to also get an overview, key points, decisions, to-dos and a title.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (hasSpeech) {
                Button(onClick = { vm.core.jobs.makeNotes(rec.id) }) { Text("Make notes") }
                if (!hasLlm) TextButton(onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.MODELS, ModelKind.LLM)) }) { Text("Download a summary model") }
            } else {
                Button(onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.MODELS, ModelKind.WHISPER)) }) { Text("Download a speech model") }
            }
        }
    }
}

// ---------------------------------------------------------------- summary, to-dos, ask

/**
 * The notes: Overview, Key points, Decisions and To-dos, all made from one read of the transcript.
 * Notes made before this layout keep their Summary, Agreements and To-dos, with a button to redo them.
 */
@Composable
private fun NotesSections(
    vm: AppViewModel,
    rec: Recording,
    version: Long,
    progress: JobProgress?,
    makingNotes: Boolean,
    hasLlm: Boolean,
    people: List<Person>,
    onSeek: (Long) -> Unit,
    jump: Jump? = null,
) {
    val store = vm.core.store
    val summary = remember(rec.id, version) { store.output(rec.id, OutputType.SUMMARY)?.let { Notifier.stripMadeWith(it) } }
    val todosMd = remember(rec.id, version) { store.output(rec.id, OutputType.TODOS)?.let { Notifier.stripMadeWith(it) } }
    val split = remember(summary) { NotesFormat.splitSummary(summary) }
    val live = progress?.takeIf { (it.job as? Job.Generate)?.type?.isNotes == true }

    if (live != null) {
        SectionHeader("Notes")
        Hint(live.phase + "…")
        if (live.liveText.isNotBlank()) {
            Text(
                live.liveText.takeLast(600),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    if (summary == null && todosMd == null) {
        when {
            makingNotes -> { SectionHeader("Notes"); Hint("Waiting its turn…") }
            hasLlm -> Button(onClick = { vm.core.jobs.generate(rec.id, OutputType.SUMMARY) }) { Text("Make the notes") }
        }
        return
    }
    if (split == null) {
        // Notes from before the new layout.
        if (hasLlm) {
            if (makingNotes) Hint("Redoing the notes is waiting its turn…")
            else OutlinedButton(onClick = { vm.core.jobs.generate(rec.id, OutputType.SUMMARY) }) { Text("Redo notes in the new layout") }
        }
        OutputSection(vm, rec, OutputType.SUMMARY, version, null, false, hasLlm, jump)
        ItemsSection(vm, rec, OutputType.AGREEMENTS, version, null, false, hasLlm, people, jump)
        ItemsSection(vm, rec, OutputType.TODOS, version, null, false, hasLlm, people, jump)
        return
    }
    if (makingNotes) Hint("Redoing the notes is waiting its turn…")

    val flaggedClaims by vm.core.connections.facts.flagged.collectAsStateWithLifecycle()
    FactFlags(flaggedClaims.filter { it.source == "rec:${rec.id}" })

    SectionHeader("Overview")
    Panel(Modifier.fillMaxWidth().then(foundSection("Overview", jump))) { Text(split.first, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge) }

    SectionHeader("Key points")
    val points = remember(split.second) { NotesFormat.keyPoints(split.second) }
    if (points.none { it.moments.isNotEmpty() }) Panel(Modifier.fillMaxWidth().then(foundSection("Key points", jump))) { MarkdownText(split.second, Modifier.padding(16.dp)) }
    else Panel(Modifier.fillMaxWidth().then(foundSection("Key points", jump))) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            points.forEachIndexed { i, point -> ThemeLine(rec.id, i, point, onSeek) }
        }
    }

    // What the person recording said to the recorder in between, in a casual recording.
    val asides = remember(summary) { NotesFormat.asides(summary) }
    if (asides.isNotEmpty()) {
        SectionHeader("Said to yourself")
        Panel(Modifier.fillMaxWidth().then(foundSection("Said to yourself", jump)).testTag("asides")) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                asides.forEachIndexed { i, point -> ThemeLine(rec.id, 100 + i, point, onSeek) }
            }
        }
    }

    val decisions = remember(rec.id, version) { NoteItems.decisions(store.output(rec.id, OutputType.DECISIONS)?.let { Notifier.stripMadeWith(it) }) }
    val todos = remember(todosMd) { NoteItems.todos(todosMd) }
    if (NotesFormat.kind(summary) == NotesFormat.CASUAL && decisions.isEmpty() && todos.isEmpty()) {
        // A walk or play time: no empty Decisions and To-dos headings, one plain line instead.
        Hint("Everyday time together, so no decisions or to-dos.")
        return
    }
    SectionHeader("Decisions")
    if (decisions.isEmpty()) Hint("Nothing was decided in this one.")
    else Panel(Modifier.fillMaxWidth().then(foundSection("Decisions", jump))) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            decisions.forEach { AgreementLine(it, people, onSource = onSeek) }
        }
    }

    val ticks = remember(rec.id, version) { store.ticks(rec.id) }
    SectionHeader("To-dos")
    if (todos.isEmpty()) Hint("Nobody committed to anything in this one.")
    else Panel(Modifier.fillMaxWidth().then(foundSection("To-dos", jump))) {
        Column(Modifier.padding(4.dp)) {
            todos.forEach { item ->
                TodoLine(item, people, done = ticks[item.key] != null, onSource = onSeek) { store.setTick(rec.id, item.key, it) }
            }
        }
    }
}

@Composable
private fun OutputSection(
    vm: AppViewModel,
    rec: Recording,
    type: OutputType,
    version: Long,
    progress: JobProgress?,
    making: Boolean,
    hasLlm: Boolean,
    jump: Jump? = null,
) {
    val output = remember(rec.id, type, version) { vm.core.store.output(rec.id, type)?.let { Notifier.stripMadeWith(it) } }
    val live = progress?.takeIf { (it.job as? Job.Generate)?.type == type }
    // Nothing written yet: the one Make button above the sections covers it.
    if (output == null && live == null && !making) return
    SectionHeader(type.label)
    when {
        live != null -> if (live.liveText.isNotBlank()) MarkdownText(live.liveText) else Hint("Writing…")
        output != null -> Panel(Modifier.fillMaxWidth().then(foundSection(type.label, jump))) { MarkdownText(output, Modifier.padding(16.dp)) }
        making -> Hint("Waiting its turn…")
    }
}

/**
 * Agreements (who agreed to what) or To-dos (with real checkboxes), each person in their color.
 * Falls back to the plain text when the model didn't write it as a list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemsSection(
    vm: AppViewModel,
    rec: Recording,
    type: OutputType,
    version: Long,
    progress: JobProgress?,
    making: Boolean,
    hasLlm: Boolean,
    people: List<Person>,
    jump: Jump? = null,
) {
    val store = vm.core.store
    val output = remember(rec.id, type, version) { store.output(rec.id, type)?.let { Notifier.stripMadeWith(it) } }
    val live = progress?.takeIf { (it.job as? Job.Generate)?.type == type }
    if (output == null && live == null && !making) return
    val todo = type == OutputType.TODOS
    val items = remember(output, type) { if (todo) NoteItems.todos(output) else NoteItems.agreements(output) }
    val ticks = remember(rec.id, version) { store.ticks(rec.id) }
    val none = output?.trim()?.trimEnd('.')?.let { it.equals("No action items", true) || it.equals("No agreements", true) } == true
    SectionHeader(type.label)
    when {
        live != null -> if (live.liveText.isNotBlank()) MarkdownText(live.liveText) else Hint("Writing…")
        output != null && none -> Hint(if (todo) "Nothing to do from this one." else "Nobody agreed to anything in this one.")
        output != null && items.isEmpty() -> Panel(Modifier.fillMaxWidth().then(foundSection(type.label, jump))) { MarkdownText(output, Modifier.padding(16.dp)) }
        output != null -> Panel(Modifier.fillMaxWidth().then(foundSection(type.label, jump))) {
            Column(Modifier.padding(horizontal = if (todo) 4.dp else 16.dp, vertical = if (todo) 4.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (todo) 0.dp else 12.dp)) {
                if (todo) {
                    items.forEach { item ->
                        TodoLine(item, people, done = ticks[item.key] != null) { store.setTick(rec.id, item.key, it) }
                    }
                } else {
                    items.forEach { item -> AgreementLine(item, people) }
                }
            }
        }
        making -> Hint("Waiting its turn…")
    }
}

/**
 * One key point, as a theme: a tap opens the moments in the recording behind it, and a tap on a
 * moment plays the recording from there.
 */
@Composable
private fun ThemeLine(recId: String, index: Int, point: NotesFormat.KeyPoint, onSeek: (Long) -> Unit) {
    var open by rememberSaveable(recId, index) { mutableStateOf(false) }
    val count = point.moments.size
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .then(if (count > 0) Modifier.clickable(onClickLabel = if (open) "Hide moments" else "Show moments") { open = !open } else Modifier)
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(if (count == 0) "•" else if (open) "▾" else "▸", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            Text(point.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            if (count > 0) FactChip(if (count == 1) "1 moment" else "$count moments")
        }
        if (open) {
            Column(Modifier.fillMaxWidth().padding(start = 30.dp, end = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                point.moments.forEach { (at, said) -> MomentRow(at, said, onSeek) }
            }
        }
    }
}

/** "▶ 4:12  Who: words", which plays the recording from that moment. */
@Composable
private fun MomentRow(at: Long, said: String, onSeek: (Long) -> Unit) {
    val stamp = Speakers.stamp(at)
    Text(
        "▶ $stamp  $said",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Play from here") { onSeek(at) }
            .semantics { contentDescription = "Said at $stamp: $said" }
            .padding(vertical = 6.dp),
    )
}

/** One agreement or decision: who, in their color, then what, by when, and where it was said. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgreementLine(item: NoteItem, people: List<Person>, onSource: ((Long) -> Unit)? = null) {
    val k = NoteItems.speakerFor(item.who, people)
    val color = if (k != null) speakerColor(k) else MaterialTheme.colorScheme.outline
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(4.dp).fillMaxHeight().clip(CircleShape).background(color))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val who = NoteItems.displayWho(item.who, people)
            if (who != null || item.by != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (who != null) PersonChip(who, color, small = true)
                    item.by?.let { FactChip("by $it") }
                }
            }
            Text(item.text, style = MaterialTheme.typography.bodyLarge)
            val at = item.atMs
            if (onSource != null && at != null && item.said != null) MomentRow(at, item.said, onSource)
        }
    }
}

@Composable
private fun AskSection(vm: AppViewModel, rec: Recording, version: Long, progress: JobProgress?, making: Boolean, hasLlm: Boolean) {
    if (!hasLlm) return
    val store = vm.core.store
    val answer = remember(rec.id, version) { store.output(rec.id, OutputType.ASK)?.let { Notifier.stripMadeWith(it) } }
    val asked = remember(rec.id, version) { store.askQuestion(rec.id) }
    var question by rememberSaveable(rec.id) { mutableStateOf("") }
    val liveJob = progress?.job as? Job.Generate
    val live = progress?.takeIf { liveJob?.type == OutputType.ASK }
    val focus = LocalFocusManager.current
    fun send() {
        val q = question.trim()
        if (q.isEmpty() || making) return
        vm.core.jobs.generate(rec.id, OutputType.ASK, q)
        question = ""
        focus.clearFocus()
    }
    OutlinedTextField(
        value = question,
        onValueChange = { question = it },
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Ask about this recording") },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        trailingIcon = {
            IconButton(onClick = { send() }, enabled = question.isNotBlank() && !making) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Ask")
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
    )
    val shownQuestion = if (live != null) liveJob?.question else asked
    val shownAnswer = if (live != null) live.liveText else answer
    if (shownQuestion != null && (live != null || shownAnswer != null)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(shownQuestion, style = MaterialTheme.typography.titleSmall)
                if (!shownAnswer.isNullOrBlank()) MarkdownText(shownAnswer) else Hint("Thinking…")
            }
        }
    } else if (making && live == null) {
        Hint("Your question is waiting its turn…")
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------------------------------------------------------------- transcript

@Composable
private fun TranscriptSection(
    vm: AppViewModel,
    rec: Recording,
    transcript: List<Segment>,
    version: Long,
    progress: JobProgress?,
    playPos: State<Long>,
    playing: State<Boolean>,
    transcribing: Boolean,
    makingClean: Boolean,
    hasLlm: Boolean,
    onSeek: (Long) -> Unit,
    jump: Jump? = null,
) {
    val names = remember(rec.id, version) { vm.core.store.speakerNames(rec.id) }
    // The lines a search result covers: marked, and scrolled to when the note opens.
    val found = remember(transcript, jump) { jump?.let { foundLines(transcript, it) } }
    val cleanText = remember(rec.id, version) { vm.core.store.output(rec.id, OutputType.CLEAN)?.let { Notifier.stripMadeWith(it) } }
    var clean by rememberSaveable(rec.id) { mutableStateOf(false) }
    var editing by rememberSaveable(rec.id) { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var renamingSpeaker by remember { mutableStateOf<Int?>(null) }

    if (editing && !transcribing) {
        TranscriptEditor(
            segments = transcript,
            names = names,
            onSeek = onSeek,
            onCancel = { editing = false },
        ) { changed ->
            editing = false
            vm.saveTranscriptEdits(rec.id, changed)
        }
        return
    }

    SectionHeader("Transcript")
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(selected = !clean, onClick = { clean = false }, label = { Text("Original") })
        if (hasLlm || cleanText != null) {
            FilterChip(selected = clean, onClick = { clean = true }, label = { Text("Clean") })
        }
        if (!clean) {
            FilterChip(selected = follow, onClick = { follow = !follow }, label = { Text("Follow the audio") })
            if (!transcribing) {
                AssistChip(
                    onClick = { editing = true },
                    label = { Text("Edit") },
                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null, Modifier.size(AssistChipDefaults.IconSize)) },
                )
            }
        }
    }

    if (clean) {
        val live = progress?.takeIf { (it.job as? Job.Generate)?.type == OutputType.CLEAN }
        when {
            live != null -> if (live.liveText.isNotBlank()) MarkdownText(live.liveText) else Hint("Writing…")
            cleanText != null -> MarkdownText(cleanText)
            makingClean -> Hint("Waiting its turn…")
            else -> {
                Hint("A copy without filler words, split into paragraphs. Long recordings take a while.")
                OutlinedButton(onClick = { vm.core.jobs.generate(rec.id, OutputType.CLEAN) }) { Text("Make a clean copy") }
            }
        }
    } else {
        val live = progress?.takeIf { it.job is Job.Transcribe }?.liveSegments.orEmpty()
        if (live.isNotEmpty()) {
            SegmentList(live, emptyMap(), emptyList(), onSeek, {})
        } else {
            if (!transcribing) {
                val hints = remember(rec.id, version, transcript) {
                    val no = vm.core.store.dismissedHints(rec.id)
                    val byVoice = com.emilioeh.voicenotes.data.Voiceprints.Match
                        .maybe(vm.core.voiceprints.all(), vm.core.store.voices(rec.id), names)
                        .filter { (k, n) -> "$k:${n.lowercase()}" !in no }
                        .map { (k, n) -> com.emilioeh.voicenotes.data.NameHints.Hint(k, n, "", byVoice = true) }
                    byVoice + com.emilioeh.voicenotes.data.NameHints.suggest(transcript, names, no)
                        .filter { h -> byVoice.none { it.speaker == h.speaker || it.name.equals(h.name, true) } }
                }
                hints.firstOrNull()?.let { h ->
                    NameHintCard(
                        h, Speakers.name(h.speaker, names),
                        onYes = { vm.renameSpeaker(rec.id, h.speaker, h.name) },
                        onNo = { vm.core.store.dismissHint(rec.id, h.speaker, h.name) },
                    )
                }
            }
            SpeakerChips(transcript, names) { renamingSpeaker = it }
            // Words the live draft heard differently are underlined; a tap on the line plays it.
            val unsure = remember(rec.id, version) { vm.core.store.unsureWords(rec.id) }
            val notes = remember(rec.id, version) { vm.core.store.momentNotes(rec.id) }
            if (unsure.isNotEmpty()) {
                Text(
                    "Underlined words may be misheard. Tap the line to hear it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("unsure-hint"),
                )
            }
            SegmentList(transcript, names, rec.bookmarks, onSeek, { renamingSpeaker = it }, playPos, playing, follow, found, unsure, notes)
        }
    }

    renamingSpeaker?.let { k ->
        RenameSpeakerDialog(
            current = Speakers.name(k, names),
            onDismiss = { renamingSpeaker = null },
        ) { name ->
            renamingSpeaker = null
            vm.renameSpeaker(rec.id, k, name)
        }
    }
}

/** "Is Speaker 2 Anthony?" from what was said, for the user to confirm with a tap. */
@Composable
private fun NameHintCard(hint: com.emilioeh.voicenotes.data.NameHints.Hint, current: String, onYes: () -> Unit, onNo: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Is $current ${hint.name}?", style = MaterialTheme.typography.titleMedium)
            Text(
                if (hint.byVoice) "Sounds like ${hint.name}'s voice from your earlier recordings."
                else "\u201C" + hint.quote.take(140) + (if (hint.quote.length > 140) "\u2026" else "") + "\u201D",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onYes) { Text("Yes, it's ${hint.name}") }
                TextButton(onClick = onNo) { Text("No") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerChips(transcript: List<Segment>, names: Map<Int, String>, onRename: (Int) -> Unit) {
    val ids = remember(transcript) { Speakers.ids(transcript) }
    if (ids.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ids.forEach { k -> PersonChip(Speakers.name(k, names), speakerColor(k), onClick = { onRename(k) }) }
        }
    }
    Text(
        if (ids.isNotEmpty()) "Tap a name to change it. Tap a line to play from there." else "Tap a line to play from there.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ---------------------------------------------------------------- advanced

/** Model details, rating and redo controls. Opened from the note's three-dot menu. */
@Composable
private fun AdvancedSection(
    vm: AppViewModel,
    rec: Recording,
    transcript: List<Segment>?,
    version: Long,
    busy: Boolean,
    hasLlm: Boolean,
) {
    val ctx = LocalContext.current
    var restoring by remember { mutableStateOf(false) }
    if (transcript != null) {
        val edited = remember(rec.id, version) { vm.core.store.isEdited(rec.id) }
        Text(
            listOfNotNull(
                rec.transcriptModel?.let { "Transcript by $it" },
                rec.language?.let { "language: $it" },
                if (edited) "edited by you" else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RateTranscript(vm, rec)
        val names = remember(rec.id, version) { vm.core.store.speakerNames(rec.id) }
        TextButton(onClick = {
            copyToClipboard(ctx, rec.title, Speakers.text(transcript, names) { formatDuration(it) })
            vm.message("Copied")
        }) { Text("Copy the transcript with times") }
        SpeakerTools(vm, rec, transcript, busy)
        if (edited && !busy) {
            TextButton(onClick = { restoring = true }) { Text("Undo my edits: go back to the original transcript") }
        }
    }
    if (busy) {
        Hint("More settings show here once nothing is running for this recording.")
    } else {
        Text(if (transcript == null) "Transcript settings" else "Redo the transcript", style = MaterialTheme.typography.titleSmall)
        ModelPicker(vm, ModelKind.WHISPER)
        SpeechLanguagePicker(vm)
        if (transcript != null) {
            OutlinedButton(onClick = { vm.core.jobs.transcribe(rec.id) }) { Text("Make transcript again") }
            Text("Redo the notes", style = MaterialTheme.typography.titleSmall)
            ModelPicker(vm, ModelKind.LLM)
            if (hasLlm) {
                OutlinedButton(onClick = { vm.core.jobs.generate(rec.id, OutputType.SUMMARY) }) { Text("Make the notes again") }
            }
        }
    }
    if (restoring) {
        AlertDialog(
            onDismissRequest = { restoring = false },
            title = { Text("Go back to the original?") },
            text = { Text("Your fixes to this transcript will be thrown away. Speaker names stay.") },
            confirmButton = {
                TextButton(onClick = { restoring = false; vm.restoreOriginalTranscript(rec.id) }) { Text("Go back") }
            },
            dismissButton = { TextButton(onClick = { restoring = false }) { Text("Cancel") } },
        )
    }
}

/** Find speakers again, or for the first time, in the Advanced sheet. */
@Composable
private fun SpeakerTools(
    vm: AppViewModel,
    rec: Recording,
    transcript: List<Segment>,
    busy: Boolean,
) {
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val hasModel = remember(installed) { vm.core.models.selected(ModelKind.SPEAKER) != null }
    val ids = remember(transcript) { Speakers.ids(transcript) }
    var asking by remember { mutableStateOf(false) }

    if (ids.isNotEmpty()) {
        if (hasModel && !busy) {
            TextButton(onClick = { asking = true }) { Text("Wrong speakers? Find them again") }
        }
    } else if (!busy) {
        if (hasModel) {
            OutlinedButton(onClick = { asking = true }) { Text("Find who said what") }
        } else {
            Text(
                "It needs a small model to hear who said what.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.MODELS, ModelKind.SPEAKER)) }) { Text("Get the model") }
        }
    }

    if (asking) {
        var count by remember { mutableIntStateOf(vm.core.settings.current.speakerCount) }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("How many people talk?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "If you know, picking the number gives better labels. Names you gave stay with the voices they belong to.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = count == 0, onClick = { count = 0 }, label = { Text("Not sure") })
                        (2..6).forEach { n ->
                            FilterChip(selected = count == n, onClick = { count = n }, label = { Text("$n") })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    vm.core.jobs.findSpeakers(rec.id, count)
                }) { Text("Find speakers") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RenameSpeakerDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Name this speaker") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onSave(name.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SegmentList(
    segments: List<Segment>,
    names: Map<Int, String>,
    bookmarks: List<Long>,
    onSeek: (Long) -> Unit,
    onSpeaker: (Int) -> Unit,
    playPos: State<Long>? = null,
    playing: State<Boolean>? = null,
    follow: Boolean = false,
    found: IntRange? = null,
    unsure: List<com.emilioeh.voicenotes.data.LiveWords.Unsure> = emptyList(),
    notes: Map<Long, String> = emptyMap(),
) {
    val starts = remember(segments) { LongArray(segments.size) { segments[it].startMs } }
    val foundAt = remember { BringIntoViewRequester() }
    LaunchedEffect(found) {
        if (found != null) {
            delay(350)
            // Bring the passage up with room below it, so it reads near the top of the screen.
            runCatching { foundAt.bringIntoView(Rect(0f, 0f, 1f, 1200f)) }
        }
    }
    // Notes typed while recording, by the line they belong to.
    val lineNotes = remember(segments, notes) {
        notes.entries.groupBy({ (b, _) ->
            var lo = 0
            var hi = starts.size - 1
            var ans = 0
            while (lo <= hi) {
                val m = (lo + hi) / 2
                if (starts[m] <= b) { ans = m; lo = m + 1 } else hi = m - 1
            }
            ans
        }, { it.value })
    }
    // Lines that hold a moment marked while recording.
    val marked = remember(segments, bookmarks) {
        bookmarks.mapNotNull { b ->
            var lo = 0
            var hi = starts.size - 1
            var ans = -1
            while (lo <= hi) {
                val m = (lo + hi) / 2
                if (starts[m] <= b) { ans = m; lo = m + 1 } else hi = m - 1
            }
            ans.takeIf { it >= 0 } ?: if (starts.isNotEmpty()) 0 else null
        }.toSet()
    }
    // The line being played. Only changes when playback moves to another line.
    val active by remember(segments, playPos, playing) {
        derivedStateOf {
            val p = playPos?.value ?: return@derivedStateOf -1
            if (playing?.value != true && p <= 0L) return@derivedStateOf -1
            var lo = 0
            var hi = starts.size - 1
            var ans = -1
            while (lo <= hi) {
                val m = (lo + hi) / 2
                if (starts[m] <= p) { ans = m; lo = m + 1 } else hi = m - 1
            }
            ans
        }
    }
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(active, follow) {
        if (follow && active >= 0 && playing?.value == true) {
            delay(50)
            // Keep some of the next lines in view too.
            runCatching { requester.bringIntoView(Rect(0f, 0f, 1f, 700f)) }
        }
    }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            var last = Int.MIN_VALUE
            segments.forEachIndexed { i, s ->
                if (s.speaker >= 0 && s.speaker != last) {
                    Text(
                        Speakers.name(s.speaker, names),
                        style = MaterialTheme.typography.titleSmall,
                        color = speakerColor(s.speaker),
                        modifier = Modifier.padding(top = if (last == Int.MIN_VALUE) 0.dp else 10.dp, bottom = 2.dp)
                            .clickable { onSpeaker(s.speaker) },
                    )
                }
                last = s.speaker
                val isActive = i == active
                val isFound = found != null && i in found
                val edge = if (s.speaker >= 0) speakerColor(s.speaker) else Color.Transparent
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (isActive) Modifier.bringIntoViewRequester(requester) else Modifier)
                        .then(if (found != null && i == found.first) Modifier.bringIntoViewRequester(foundAt).testTag("foundPassage") else Modifier)
                        .background(
                            if (isActive || isFound) LocalLook.current.highlight else Color.Transparent,
                            RoundedCornerShape(12.dp),
                        )
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSeek(s.startMs) }
                        .height(IntrinsicSize.Min)
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                ) {
                    // Each line carries its speaker's color on the edge.
                    Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(edge))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.widthIn(min = 52.dp).padding(top = 2.dp)) {
                        Text(
                            formatDuration(s.startMs),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (i in marked) {
                            Icon(
                                Icons.Filled.Star, contentDescription = "Marked moment",
                                tint = if (LocalLook.current.dark) NightGlow.Peach else Confetti.Sunshine, modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    val underline = LocalLook.current.action
                    val text = remember(s, unsure) {
                        val t = s.text.trim()
                        val lead = s.text.length - s.text.trimStart().length
                        val ranges = com.emilioeh.voicenotes.data.LiveWords.ranges(s, unsure)
                        androidx.compose.ui.text.buildAnnotatedString {
                            append(t)
                            for (r in ranges) {
                                val a = r.first - lead
                                val b = r.last - lead + 1
                                if (a >= 0 && b <= t.length && b > a) {
                                    addStyle(
                                        androidx.compose.ui.text.SpanStyle(
                                            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                                            color = underline,
                                        ),
                                        a, b,
                                    )
                                }
                            }
                        }
                    }
                    Column {
                        Text(
                            text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.Unspecified,
                        )
                        lineNotes[i]?.forEach { n ->
                            Text(
                                "Your note: $n",
                                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp).testTag("moment-note"),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Lets the user fix the words, and the speaker of each line when there are speaker labels. */
@Composable
private fun TranscriptEditor(
    segments: List<Segment>,
    names: Map<Int, String>,
    onSeek: (Long) -> Unit,
    onCancel: () -> Unit,
    onSave: (List<Segment>) -> Unit,
) {
    val texts = remember(segments) { mutableStateListOf<String>().apply { addAll(segments.map { it.text.trim() }) } }
    val speakers = remember(segments) { mutableStateListOf<Int>().apply { addAll(segments.map { it.speaker }) } }
    val hasSpeakers = remember(segments) { Speakers.has(segments) }
    var confirmCancel by remember { mutableStateOf(false) }
    val changed = texts.indices.any { texts[it] != segments[it].text.trim() || speakers[it] != segments[it].speaker }
    val save = {
        onSave(segments.mapIndexed { i, s -> s.copy(text = texts[i].trim(), speaker = speakers[i]) })
    }

    Text("Editing the transcript", style = MaterialTheme.typography.titleMedium)
    Text(
        "Fix any words, then Save. Clear a line to remove it. Tap a time to hear that part." +
            if (hasSpeakers) " Tap a speaker's name to change who said a line." else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = save, enabled = changed) { Text("Save") }
        TextButton(onClick = { if (changed) confirmCancel = true else onCancel() }) { Text("Cancel") }
    }
    segments.forEachIndexed { i, s ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatDuration(s.startMs),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onSeek(s.startMs) }.padding(vertical = 4.dp, horizontal = 2.dp),
                )
                if (hasSpeakers) {
                    Spacer(Modifier.width(8.dp))
                    SpeakerPicker(speakers[i], segments, names) { speakers[i] = it }
                }
            }
            OutlinedTextField(
                value = texts[i],
                onValueChange = { texts[i] = it },
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyLarge,
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = save, enabled = changed) { Text("Save") }
        TextButton(onClick = { if (changed) confirmCancel = true else onCancel() }) { Text("Cancel") }
    }
    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Throw away your changes?") },
            confirmButton = { TextButton(onClick = { confirmCancel = false; onCancel() }) { Text("Throw away") } },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Keep editing") } },
        )
    }
}

@Composable
private fun SpeakerPicker(current: Int, segments: List<Segment>, names: Map<Int, String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val ids = remember(segments) { Speakers.ids(segments) }
    val all = (ids + current).filter { it >= 0 }.distinct().sorted()
    Box {
        TextButton(onClick = { open = true }) {
            Text(if (current >= 0) Speakers.name(current, names) else "No speaker", color = MaterialTheme.colorScheme.tertiary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            all.forEach { k ->
                DropdownMenuItem(text = { Text(Speakers.name(k, names)) }, onClick = { open = false; onPick(k) })
            }
            val next = (all.maxOrNull() ?: -1) + 1
            DropdownMenuItem(text = { Text("New speaker (${Speakers.name(next, emptyMap())})") }, onClick = { open = false; onPick(next) })
        }
    }
}

// ---------------------------------------------------------------- pickers

@Composable
fun ModelPicker(vm: AppViewModel, kind: ModelKind) {
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val options = remember(installed, settings) { vm.core.models.installedOf(kind) }
    val selected = remember(installed, settings) { vm.core.models.selected(kind) }
    var open by remember { mutableStateOf(false) }
    if (options.isEmpty()) {
        OutlinedButton(onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.MODELS, kind)) }) {
            Text(if (kind == ModelKind.WHISPER) "Download a speech model" else "Download a summary model")
        }
        return
    }
    Column {
        Text(
            if (kind == ModelKind.WHISPER) "Speech model" else "Summary model",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box {
            OutlinedButton(onClick = { open = true }) { Text(selected?.name ?: "Choose") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { m ->
                    DropdownMenuItem(text = { Text(m.name) }, onClick = { vm.core.models.select(m); open = false })
                }
                DropdownMenuItem(text = { Text("Get more models…") }, onClick = { open = false; vm.navigate(Screen.SettingsPage(SettingsPart.OTHER_MODELS, kind)) })
            }
        }
    }
}

/** Parakeet picks the language by itself, so the picker only shows for Whisper models. */
@Composable
fun SpeechLanguagePicker(vm: AppViewModel) {
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val engine = remember(installed, settings) { vm.core.models.selected(ModelKind.WHISPER)?.engine }
    if (engine == null || engine == com.emilioeh.voicenotes.models.SpeechEngine.WHISPER_CPP) LanguagePicker(vm)
    else Text(
        "This model detects the spoken language by itself.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Lets the person score the latest transcript, saved with its run for comparing models. */
@Composable
private fun RateTranscript(vm: AppViewModel, rec: Recording) {
    val runs by vm.core.runs.runs.collectAsStateWithLifecycle()
    val run = remember(runs, rec.id) { runs.firstOrNull { it.recordingId == rec.id && it.outcome == "finished" } } ?: return
    Column {
        Text(
            buildString {
                append("Took ${formatDuration(run.transcribeMs)} for ${formatDuration(run.audioMs)} of audio")
                if (run.speed > 0) append(" (%.1fx real time)".format(run.speed))
                if (run.diffModel != null && run.diffPercent != null)
                    append(". %.0f%% of words differ from %s".format(run.diffPercent, run.diffModel))
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Rate this transcript", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 4.dp))
            (1..5).forEach { n ->
                TextButton(onClick = { vm.core.runs.rate(run.id, n) }, modifier = Modifier.widthIn(min = 36.dp)) {
                    Text(
                        if ((run.rating ?: 0) >= n) "\u2605" else "\u2606",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
fun LanguagePicker(vm: AppViewModel) {
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val current = LANGUAGES.firstOrNull { it.first == settings.language }?.second ?: settings.language
    Column {
        Text("Spoken language", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { open = true }) { Text(current) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                LANGUAGES.forEach { (code, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        vm.core.settings.update { copy(language = code) }
                        open = false
                    })
                }
            }
        }
    }
}

// ---------------------------------------------------------------- player

@Composable
private fun Player(
    file: File,
    knownDurationMs: Long,
    seekTo: androidx.compose.runtime.MutableState<Long?>,
    positionOut: MutableLongState,
    playingState: androidx.compose.runtime.MutableState<Boolean>,
) {
    val player = remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var playing by playingState
    var position by remember { mutableFloatStateOf(0f) }
    SideEffect { positionOut.longValue = position.toLong() }
    var duration by remember { mutableFloatStateOf(knownDurationMs.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    DisposableEffect(file) {
        val mp = runCatching {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener { playing = false; position = 0f }
            }
        }.getOrNull()
        if (mp == null) failed = true else {
            player.value = mp
            if (mp.duration > 0) duration = mp.duration.toFloat()
        }
        onDispose {
            player.value?.release()
            player.value = null
        }
    }

    LaunchedEffect(playing) {
        while (playing) {
            val mp = player.value ?: break
            if (!dragging) position = mp.currentPosition.toFloat()
            delay(100)
        }
    }

    LaunchedEffect(seekTo.value) {
        val target = seekTo.value ?: return@LaunchedEffect
        player.value?.let { mp ->
            mp.seekTo(target.toInt())
            position = target.toFloat()
            if (!mp.isPlaying) { mp.start(); playing = true }
        }
        seekTo.value = null
    }

    if (failed) {
        Text(
            "This audio can't be played here, but it can still be transcribed.",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }

    val skip = { by: Int ->
        player.value?.let { mp ->
            val target = (mp.currentPosition + by).coerceIn(0, duration.toInt().coerceAtLeast(0))
            mp.seekTo(target)
            position = target.toFloat()
        }
    }
    DisposableEffect(Unit) { onDispose { playing = false } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val look = LocalLook.current
        // The big round Play in the look's main color.
        Surface(
            onClick = {
                val mp = player.value
                if (mp != null) {
                    if (mp.isPlaying) { mp.pause(); playing = false } else { mp.start(); playing = true }
                }
            },
            shape = CircleShape,
            color = look.action,
            contentColor = look.onAction,
            modifier = Modifier.padding(8.dp).size(52.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                IconRes(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (playing) "Pause" else "Play")
            }
        }
        TextButton(onClick = { skip(-10_000) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("−10s") }
        Slider(
            value = position.coerceIn(0f, duration.coerceAtLeast(1f)),
            onValueChange = { dragging = true; position = it },
            onValueChangeFinished = {
                player.value?.seekTo(position.toInt())
                dragging = false
            },
            valueRange = 0f..duration.coerceAtLeast(1f),
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { skip(10_000) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("+10s") }
        Text(
            "${formatDuration(position.toLong())} / ${formatDuration(duration.toLong())}",
            style = MaterialTheme.typography.labelSmall,
        )
        Spacer(Modifier.width(8.dp))
    }
}

// ---------------------------------------------------------------- sharing

private fun shareFile(context: Context, file: File, title: String) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "audio/*"
    val send = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share audio"))
}

private fun shareTextFile(context: Context, title: String, text: String) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val safe = title.replace(Regex("[^A-Za-z0-9 _.-]"), "_").take(60).ifBlank { "notes" }
    val file = File(dir, "$safe.txt").apply { writeText(text) }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share text file"))
}

private fun fullExport(vm: AppViewModel, rec: Recording, transcript: List<Segment>): String = buildString {
    appendLine(rec.title)
    appendLine(formatDate(rec.createdAt) + if (rec.durationMs > 0) " · " + formatDuration(rec.durationMs) else "")
    appendLine()
    for (t in listOf(OutputType.SUMMARY, OutputType.DECISIONS, OutputType.AGREEMENTS, OutputType.TODOS)) {
        vm.core.store.output(rec.id, t)?.let { md ->
            val label = if (t == OutputType.SUMMARY && NotesFormat.isNewShape(md)) "Notes" else t.label
            appendLine("== $label =="); appendLine(md.trim()); appendLine()
        }
    }
    appendLine("== Transcript ==")
    appendLine(Speakers.text(transcript, vm.core.store.speakerNames(rec.id)) { formatDuration(it) })
}


/**
 * The transcript lines a search passage covers: from the line playing at [Jump.atMs], on through the
 * lines whose words are in the passage.
 */
internal fun foundLines(segments: List<Segment>, jump: Jump): IntRange? {
    if (segments.isEmpty() || jump.atMs < 0) return null
    var first = segments.indexOfLast { it.startMs <= jump.atMs }
    if (first < 0) first = 0
    val text = jump.text.lowercase()
    fun inPassage(s: Segment): Boolean {
        val words = s.text.trim().lowercase().take(40)
        return words.isNotBlank() && text.contains(words)
    }
    var last = first
    while (last + 1 < segments.size && last - first < 40 && inPassage(segments[last + 1])) last++
    return first..last
}

/** The notes section a search result points to: outlined, and scrolled to when the note opens. */
@Composable
private fun foundSection(title: String, jump: Jump?): Modifier {
    if (jump?.section == null || !title.equals(jump.section, ignoreCase = true)) return Modifier
    val req = remember { BringIntoViewRequester() }
    LaunchedEffect(jump) {
        delay(350)
        runCatching { req.bringIntoView(Rect(0f, 0f, 1f, 1200f)) }
    }
    return Modifier.bringIntoViewRequester(req)
        .border(3.dp, LocalLook.current.highlight.copy(alpha = 1f), MaterialTheme.shapes.large)
        .testTag("foundSection")
}
