package com.emilioeh.voicenotes.ui

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.webkit.MimeTypeMap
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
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

private val TABS = listOf("Transcript", "Summary", "To-dos", "Clean", "Ask")
private val TAB_TYPES = listOf(null, OutputType.SUMMARY, OutputType.TODOS, OutputType.CLEAN, OutputType.ASK)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(vm: AppViewModel, id: String, host: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val errors by vm.core.jobs.errors.collectAsStateWithLifecycle()
    val rec = recordings.firstOrNull { it.id == id }

    if (rec == null) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }

    val transcript = remember(id, version) { store.transcript(id) }
    var tab by rememberSaveable(id) { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val seekTo = remember { mutableStateOf<Long?>(null) }

    val progress = current?.takeIf { it.job.recordingId == id }
    val queuedHere = queue.filter { it.recordingId == id }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(rec.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { TextButton(onClick = { vm.back() }) { Text("Back") } },
                actions = {
                    Box {
                        TextButton(onClick = { menu = true }) { Text("More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; moving = true })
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
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; deleting = true })
                        }
                    }
                },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Player(store.audioFile(rec), rec.durationMs, seekTo)
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                TABS.forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label) })
                }
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                errors[id]?.let { ErrorCard(it) }
                val type = TAB_TYPES[tab]
                val progressHere = progress?.takeIf { p ->
                    val j = p.job
                    (type == null && (j is Job.Transcribe || j is Job.Speakers)) || (j is Job.Generate && j.type == type)
                }
                val waitingHere = queuedHere.any { j ->
                    (type == null && (j is Job.Transcribe || j is Job.Speakers)) || (j is Job.Generate && j.type == type)
                }
                if (progressHere != null) {
                    ProgressCard(progressHere) { vm.core.jobs.cancel(progressHere.job) }
                } else if (progress != null) {
                    Text(
                        "Working on ${jobLabel(progress.job)} for this recording…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (waitingHere && progressHere == null) {
                    Text("Waiting for the current job to finish.", style = MaterialTheme.typography.bodyMedium)
                }
                if (type == null) {
                    TranscriptTab(vm, rec, transcript, version, progressHere, busy = progressHere != null || waitingHere) {
                        seekTo.value = it
                    }
                } else {
                    OutputTab(vm, rec, type, transcript, version, progressHere, busy = progressHere != null || waitingHere) {
                        tab = 0
                    }
                }
            }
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
                    if (name.isNotBlank()) store.save(rec.copy(title = name.trim()))
                    renaming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (moving) {
        MoveToFolderDialog(vm = vm, currentFolderId = rec.folderId, onDismiss = { moving = false }) { target ->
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
    is Job.Transcribe -> "the transcript"
    is Job.Speakers -> "speaker labels"
    is Job.Generate -> j.type.label.lowercase()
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

// ---------------------------------------------------------------- transcript

@Composable
private fun TranscriptTab(
    vm: AppViewModel,
    rec: Recording,
    transcript: List<Segment>?,
    version: Long,
    progress: JobProgress?,
    busy: Boolean,
    onSeek: (Long) -> Unit,
) {
    val ctx = LocalContext.current
    if (progress != null && progress.liveSegments.isNotEmpty()) {
        SegmentList(progress.liveSegments, emptyMap(), onSeek) {}
        return
    }
    if (transcript == null) {
        if (busy) return
        Text("Turn the audio into text, right on your phone.", style = MaterialTheme.typography.bodyLarge)
        ModelPicker(vm, ModelKind.WHISPER)
        SpeechLanguagePicker(vm)
        Button(
            onClick = { vm.core.jobs.transcribe(rec.id) },
            enabled = vm.core.models.selected(ModelKind.WHISPER) != null,
        ) { Text("Make transcript") }
        return
    }
    val names = remember(rec.id, version) { vm.core.store.speakerNames(rec.id) }
    val plain = Speakers.text(transcript, names)
    val timed = Speakers.text(transcript, names) { formatDuration(it) }
    var renamingSpeaker by remember { mutableStateOf<Int?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            listOfNotNull(rec.transcriptModel, rec.language?.let { "language: $it" }).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
    ActionRow(
        "Copy" to { copyToClipboard(ctx, rec.title, plain); vm.message("Copied") },
        "Copy with times" to { copyToClipboard(ctx, rec.title, timed); vm.message("Copied") },
        "Share" to { shareText(ctx, rec.title, plain) },
    )
    RateTranscript(vm, rec)
    SpeakersPanel(vm, rec, transcript, names, busy) { renamingSpeaker = it }
    HorizontalDivider()
    SegmentList(transcript, names, onSeek) { renamingSpeaker = it }
    HorizontalDivider()
    if (!busy) {
        Text("Redo with different settings", style = MaterialTheme.typography.titleSmall)
        ModelPicker(vm, ModelKind.WHISPER)
        SpeechLanguagePicker(vm)
        OutlinedButton(onClick = { vm.core.jobs.transcribe(rec.id) }) { Text("Make transcript again") }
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

@Composable
private fun SpeakersPanel(
    vm: AppViewModel,
    rec: Recording,
    transcript: List<Segment>,
    names: Map<Int, String>,
    busy: Boolean,
    onRename: (Int) -> Unit,
) {
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val hasModel = remember(installed) { vm.core.models.selected(ModelKind.SPEAKER) != null }
    val ids = remember(transcript) { Speakers.ids(transcript) }
    var asking by remember { mutableStateOf(false) }

    if (ids.isNotEmpty()) {
        Text("Speakers", style = MaterialTheme.typography.titleSmall)
        Text(
            "Tap a name to change it. Summaries you make next will use the names.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ids.forEach { k ->
                AssistChip(onClick = { onRename(k) }, label = { Text(Speakers.name(k, names)) })
            }
        }
        if (hasModel && !busy) {
            TextButton(onClick = { asking = true }) { Text("Wrong speakers? Find them again") }
        }
    } else if (!busy) {
        if (hasModel) {
            OutlinedButton(onClick = { asking = true }) { Text("Find who said what") }
        } else {
            Text(
                "Download Speaker labels in Models to see who said what.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { vm.navigate(Screen.Models(0)) }) { Text("Go to Models") }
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
                        "If you know, picking the number gives better labels. Names you gave are cleared.",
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

@Composable
private fun SegmentList(
    segments: List<Segment>,
    names: Map<Int, String>,
    onSeek: (Long) -> Unit,
    onSpeaker: (Int) -> Unit,
) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var last = Int.MIN_VALUE
            segments.forEach { s ->
                if (s.speaker >= 0 && s.speaker != last) {
                    Text(
                        Speakers.name(s.speaker, names),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(top = if (last == Int.MIN_VALUE) 0.dp else 8.dp)
                            .clickable { onSpeaker(s.speaker) },
                    )
                }
                last = s.speaker
                Row {
                    Text(
                        formatDuration(s.startMs),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(min = 52.dp).clickable { onSeek(s.startMs) }.padding(top = 2.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(s.text.trim(), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- outputs

@Composable
private fun OutputTab(
    vm: AppViewModel,
    rec: Recording,
    type: OutputType,
    transcript: List<Segment>?,
    version: Long,
    progress: JobProgress?,
    busy: Boolean,
    goToTranscript: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = vm.core.store
    val output = remember(rec.id, type, version) { store.output(rec.id, type) }
    val savedQuestion = remember(rec.id, version) { store.askQuestion(rec.id) }

    if (transcript == null) {
        Text("Make a transcript first. Summaries are made from it.", style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(onClick = goToTranscript) { Text("Go to transcript") }
        return
    }

    if (progress != null) {
        if (progress.liveText.isNotBlank()) MarkdownText(progress.liveText)
        return
    }

    var question by rememberSaveable(rec.id) { mutableStateOf(savedQuestion ?: "") }

    if (type == OutputType.ASK) {
        Text("Ask anything about this recording.", style = MaterialTheme.typography.bodyLarge)
        OutlinedTextField(
            value = question,
            onValueChange = { question = it },
            label = { Text("Your question") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
    }

    if (output != null) {
        if (type == OutputType.ASK && savedQuestion != null) {
            Text("Q: $savedQuestion", style = MaterialTheme.typography.titleSmall)
        }
        val clean = output
        ActionRow(
            "Copy" to { copyToClipboard(ctx, "${rec.title} ${type.label}", clean); vm.message("Copied") },
            "Share" to { shareText(ctx, "${rec.title}: ${type.label}", clean) },
        )
        MarkdownText(output)
        HorizontalDivider()
    }

    if (busy) return
    if (type != OutputType.ASK) {
        Text(
            when (type) {
                OutputType.SUMMARY -> "A short summary with the key points and decisions."
                OutputType.TODOS -> "A checklist of action items, with who and when if mentioned."
                OutputType.CLEAN -> "The transcript with filler words removed and paragraphs added. Long recordings take a while."
                else -> ""
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    ModelPicker(vm, ModelKind.LLM)
    val hasModel = vm.core.models.selected(ModelKind.LLM) != null
    val label = when {
        type == OutputType.ASK -> "Ask"
        output != null -> "Make it again"
        else -> "Make ${type.label.lowercase()}"
    }
    Button(
        onClick = { vm.core.jobs.generate(rec.id, type, question.trim().takeIf { type == OutputType.ASK }) },
        enabled = hasModel && (type != OutputType.ASK || question.isNotBlank()),
    ) { Text(label) }
}

// ---------------------------------------------------------------- pickers

@Composable
fun ModelPicker(vm: AppViewModel, kind: ModelKind) {
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val options = remember(installed, settings) { vm.core.models.installedOf(kind) }
    val selected = remember(installed, settings) { vm.core.models.selected(kind) }
    var open by remember { mutableStateOf(false) }
    val tab = if (kind == ModelKind.WHISPER) 0 else 1
    if (options.isEmpty()) {
        OutlinedButton(onClick = { vm.navigate(Screen.Models(tab)) }) {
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
                DropdownMenuItem(text = { Text("Get more models…") }, onClick = { open = false; vm.navigate(Screen.Models(tab)) })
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
private fun Player(file: File, knownDurationMs: Long, seekTo: androidx.compose.runtime.MutableState<Long?>) {
    val player = remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableFloatStateOf(0f) }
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
            delay(200)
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

    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            val mp = player.value ?: return@IconButton
            if (mp.isPlaying) { mp.pause(); playing = false } else { mp.start(); playing = true }
        }) {
            IconRes(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (playing) "Pause" else "Play")
        }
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
        Spacer(Modifier.width(8.dp))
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
    for (t in listOf(OutputType.SUMMARY, OutputType.TODOS)) {
        vm.core.store.output(rec.id, t)?.let { appendLine("== ${t.label} =="); appendLine(it.trim()); appendLine() }
    }
    appendLine("== Transcript ==")
    appendLine(Speakers.text(transcript, vm.core.store.speakerNames(rec.id)) { formatDuration(it) })
}
