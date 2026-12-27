package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.ai.WhisperNative
import com.emilioeh.voicenotes.listen.Voices
import com.emilioeh.voicenotes.models.DownloadProgress
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.models.ModelInfo
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.ModelManager.Companion.formatBytes
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(vm: AppViewModel, initialTab: Int, host: @Composable () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text("Models and settings") },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // Clear, so the tabs sit on the same background as the bar above (no dark band on Night Glow).
            val tabs = @Composable {
                listOf("Speech", "Summaries", "Listening", "Settings").forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label, maxLines = 1, softWrap = false) })
                }
            }
            // With large text the four don't fit side by side, so the row slides.
            if (LocalDensity.current.fontScale > 1.15f || LocalConfiguration.current.screenWidthDp < 400) {
                ScrollableTabRow(selectedTabIndex = tab, containerColor = Color.Transparent, edgePadding = 0.dp, tabs = tabs)
            } else TabRow(selectedTabIndex = tab, containerColor = Color.Transparent, tabs = tabs)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).readableWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    0 -> ModelList(vm, ModelKind.WHISPER)
                    1 -> ModelList(vm, ModelKind.LLM)
                    2 -> ListeningTab(vm)
                    else -> SettingsTab(vm)
                }
            }
        }
    }
}

@Composable
private fun ModelList(vm: AppViewModel, kind: ModelKind) {
    val mm = vm.core.models
    val models by mm.models.collectAsStateWithLifecycle()
    val installed by mm.installed.collectAsStateWithLifecycle()
    val downloads by mm.downloads.collectAsStateWithLifecycle()
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val selectedId = remember(installed, settings) { mm.selected(kind)?.id }

    Text(
        if (kind == ModelKind.WHISPER)
            "Speech models turn audio into text. Bigger models are more accurate but slower."
        else
            "Summary models write summaries, to-do lists and answers from the transcript. Around 4B parameters is the sweet spot on your phone.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        "Free space: ${formatBytes(mm.freeBytes())}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    models.filter { it.kind == kind }.forEach { m ->
        ModelCard(
            m = m,
            installed = m.id in installed,
            selected = m.id == selectedId,
            progress = downloads[m.id],
            onDownload = { mm.download(m)?.let { vm.message(it) } },
            onCancel = { mm.cancelDownload(m) },
            onUse = { mm.select(m) },
            onDelete = { mm.delete(m) },
            onDismissError = { mm.clearFailure(m) },
        )
    }
    OutlinedButton(onClick = { vm.navigate(Screen.HfBrowser(kind)) }) { Text("Find other models on Hugging Face") }
    if (kind == ModelKind.WHISPER) {
        // The one way in to transcript runs: they compare speech models, so they live with them.
        OutlinedButton(onClick = { vm.navigate(Screen.Runs) }) { Text("Compare models: transcript runs") }
    }
}

/** The voice that reads pages and books aloud. */
@Composable
private fun ListeningTab(vm: AppViewModel) {
    Text("Reading voice", style = MaterialTheme.typography.titleMedium)
    Text(
        "Reads your books, articles and pages aloud, right on this phone. You need it once, before you can press play.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        "Free space: ${formatBytes(vm.core.models.freeBytes())}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    FixedModels(vm) { it.kind == ModelKind.VOICE && (it.id != ModelCatalog.OLD_VOICE_ID || it.id in installed) }
    val s by vm.core.listener.state.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    val added by vm.core.shelf.added.collectAsStateWithLifecycle()
    val voice = remember(s.voice, added) { Voices.byId(s.voice) } ?: return
    Text("Who reads to you", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Card(onClick = { picking = true }, modifier = Modifier.testTag("pick-voice")) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            VoiceDot(40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(voice.name, style = MaterialTheme.typography.titleMedium)
                Text(voice.line, style = MaterialTheme.typography.bodyMedium)
            }
            Text("Change", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (picking) VoiceSheet(vm.core.listener) { picking = false }
}

/** Cards for models that are simply there or not, with nothing to choose between. */
@Composable
private fun FixedModels(vm: AppViewModel, which: (ModelInfo) -> Boolean) {
    val mm = vm.core.models
    val models by mm.models.collectAsStateWithLifecycle()
    val installed by mm.installed.collectAsStateWithLifecycle()
    val downloads by mm.downloads.collectAsStateWithLifecycle()
    models.filter(which).forEach { m ->
        ModelCard(
            m = m,
            installed = m.id in installed,
            selected = m.id in installed && m.id != ModelCatalog.OLD_VOICE_ID,
            progress = downloads[m.id],
            onDownload = { mm.download(m)?.let { vm.message(it) } },
            onCancel = { mm.cancelDownload(m) },
            onUse = null,
            onDelete = { mm.delete(m) },
            onDismissError = { mm.clearFailure(m) },
        )
    }
}

@Composable
private fun SpeakerSection(vm: AppViewModel) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()

    Text("While you record", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Live text", style = MaterialTheme.typography.titleSmall)
            Text(
                "Shows your words as you talk, and writes the transcript while you record, so it's ready when you stop. " +
                    "The transcript comes from Parakeet, so pick it above.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = s.liveText,
            onCheckedChange = { c -> vm.core.settings.update { copy(liveText = c) } },
            modifier = Modifier.testTag("live-text-switch"),
        )
    }
    FixedModels(vm) { it.kind == ModelKind.LIVE }
    HorizontalDivider()
    Text("After you record", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Make notes automatically", style = MaterialTheme.typography.titleSmall)
            Text(
                "When a recording stops, make the transcript, then a summary, to-dos and a title in the background. " +
                    "Uses the models you picked here.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = s.autoProcess,
            onCheckedChange = { c -> vm.core.settings.update { copy(autoProcess = c) } },
        )
    }
    HorizontalDivider()
    Text("Who said what", style = MaterialTheme.typography.titleMedium)
    Text(
        "Labels each part of the transcript with the person speaking, as Speaker 1, Speaker 2 and so on. You can rename them on each recording.",
        style = MaterialTheme.typography.bodyMedium,
    )
    FixedModels(vm) { it.kind == ModelKind.SPEAKER }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Label speakers with every transcript", style = MaterialTheme.typography.titleSmall)
            Text("Adds a little time after the transcript is done.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = s.speakerLabels,
            onCheckedChange = { c -> vm.core.settings.update { copy(speakerLabels = c) } },
        )
    }
    Text("How many people usually talk", style = MaterialTheme.typography.titleSmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = s.speakerCount == 0, onClick = { vm.core.settings.update { copy(speakerCount = 0) } }, label = { Text("Let the app decide") })
        (2..6).forEach { n ->
            FilterChip(
                selected = s.speakerCount == n,
                onClick = { vm.core.settings.update { copy(speakerCount = n) } },
                label = { Text("$n") },
            )
        }
    }
    RememberedVoices(vm)
}

/** People whose voice the app knows, from names the user gave. Each can be forgotten. */
@Composable
private fun RememberedVoices(vm: AppViewModel) {
    var tick by remember { mutableIntStateOf(0) }
    val people = remember(tick) { vm.core.voiceprints.all().sortedBy { it.name.lowercase() } }
    Text("Remembered voices", style = MaterialTheme.typography.titleSmall)
    Text(
        if (people.isEmpty()) "When you name a speaker, the app learns their voice and labels them in later recordings. Kept only on this phone."
        else "These people are labeled by voice in new recordings. Kept only on this phone.",
        style = MaterialTheme.typography.bodySmall,
    )
    people.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (p.recordings == 1) "Learned from 1 recording" else "Learned from ${p.recordings} recordings",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = { vm.core.voiceprints.forget(p.name); tick++ }) { Text("Forget") }
        }
    }
}

@Composable
private fun ModelCard(
    m: ModelInfo,
    installed: Boolean,
    selected: Boolean,
    progress: DownloadProgress?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    /** Null when there's nothing to choose: it's simply there or not. */
    onUse: (() -> Unit)?,
    onDelete: () -> Unit,
    onDismissError: () -> Unit,
) {
    Card(
        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        else CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (m.recommended) Text("Recommended", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(m.description, style = MaterialTheme.typography.bodySmall)
            Text(formatBytes(m.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                progress?.failed != null -> {
                    Text(progress.failed, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onDismissError(); onDownload() }) { Text("Try again") }
                        TextButton(onClick = onDismissError) { Text("Dismiss") }
                    }
                }
                progress != null -> {
                    val f = progress.fraction
                    if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${formatBytes(progress.downloaded)} of ${formatBytes(progress.total)}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
                installed -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selected) Text("In use", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    else if (onUse != null) Button(onClick = onUse) { Text("Use this") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDelete) { Text("Delete") }
                }
                else -> Button(onClick = onDownload) { Text("Download") }
            }
        }
    }
}

@Composable
private fun SettingsTab(vm: AppViewModel) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    val cores = Runtime.getRuntime().availableProcessors()

    // What happens after a recording, and who said what, come first: they're settings, not models.
    SpeakerSection(vm)
    HorizontalDivider()

    Text("Search and links", style = MaterialTheme.typography.titleMedium)
    Text(
        "Search finds what you meant, not only the same words. Links find ideas your recordings and reading share. Each needs its own small model.",
        style = MaterialTheme.typography.bodyMedium,
    )
    FixedModels(vm) { it.kind == ModelKind.SEARCH }
    HorizontalDivider()

    Text("Processing threads: ${s.threads}", style = MaterialTheme.typography.titleSmall)
    Text(
        "More threads can be faster but make the phone warmer. Your phone has $cores cores; ${vm.core.settings.defaultThreads} is a good start.",
        style = MaterialTheme.typography.bodySmall,
    )
    Slider(
        value = s.threads.toFloat(),
        onValueChange = { v -> vm.core.settings.update { copy(threads = v.roundToInt()) } },
        valueRange = 1f..cores.coerceAtLeast(2).toFloat(),
        steps = (cores - 2).coerceAtLeast(0),
    )
    HorizontalDivider()

    Text("Summary memory (context size)", style = MaterialTheme.typography.titleSmall)
    Text(
        "How much text the summary model reads at once. Longer recordings are summarized in parts either way. Bigger uses more memory.",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(4096, 8192, 16384).forEach { n ->
            FilterChip(
                selected = s.contextSize == n,
                onClick = { vm.core.settings.update { copy(contextSize = n) } },
                label = { Text("${n / 1024}K") },
            )
        }
    }
    HorizontalDivider()

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Extra-careful transcription", style = MaterialTheme.typography.titleSmall)
            Text("Uses beam search. A little more accurate, noticeably slower.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = s.accurateTranscription,
            onCheckedChange = { c -> vm.core.settings.update { copy(accurateTranscription = c) } },
        )
    }
    HorizontalDivider()

    Text("Summary creativity: ${"%.1f".format(s.temperature)}", style = MaterialTheme.typography.titleSmall)
    Text("Lower sticks closer to what was said. 0.3 is a good default.", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = s.temperature,
        onValueChange = { v -> vm.core.settings.update { copy(temperature = (v * 10).roundToInt() / 10f) } },
        valueRange = 0f..1f,
        steps = 9,
    )
    HorizontalDivider()

    Text("Language", style = MaterialTheme.typography.titleSmall)
    LanguagePicker(vm)
    HorizontalDivider()

    OutlinedButton(onClick = { vm.navigate(Screen.Storage) }) { Text("Storage folder and BOYA Notra") }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    OutlinedButton(onClick = {
        copyToClipboard(ctx, "Vox Motif diagnostics", com.emilioeh.voicenotes.diag.CrashReporter.diagnostics(ctx))
        vm.message("Copied the engine log")
    }) { Text("Copy engine log for troubleshooting") }

    val info = remember { runCatching { WhisperNative.nativeSystemInfo() }.getOrElse { "Engine not loaded: ${it.message}" } }
    Text("About", style = MaterialTheme.typography.titleSmall)
    Text(
        "Everything runs on this phone. The internet is only used to download models from Hugging Face.\n\nEngine: $info",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
