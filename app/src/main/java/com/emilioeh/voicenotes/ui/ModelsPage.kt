package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.models.DownloadProgress
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.models.ModelInfo
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.ModelManager.Companion.formatBytes

/*
 * Every model on one page, each by what it does. Picking a different model for a job, or finding one
 * on Hugging Face, is on a page of its own (Try other models).
 */

/** What [m] does in the app, first word first; null when nothing uses it. [speech] and [notes] are the models picked for those jobs. */
internal fun jobOf(m: ModelInfo, speech: ModelInfo?, notes: ModelInfo?): String? {
    val jobs = buildList {
        if (m.id == speech?.id) add("Turns speech into text")
        if (m.id == notes?.id) add("Notes and answers")
        when (m.id) {
            ModelCatalog.LIVE_ID -> add("Live text")
            ModelCatalog.LIVE_FALLBACK_ID -> add("Live text for slower phones")
            ModelCatalog.SPEAKER_ID -> add("Who said what")
            ModelCatalog.LINKS_LLM_ID -> { add("Finds ideas"); add("Feeling when reading aloud") }
            ModelCatalog.LINKS_JUDGE_ID -> add("Checks insights")
            ModelCatalog.LINKS_WRITER_ID -> add("Writes insights")
            ModelCatalog.LINKS_EMBED_ID -> add("Matches ideas")
            ModelCatalog.SEARCH_ID -> add("Search")
        }
        if (m.kind == ModelKind.VOICE && m.id != ModelCatalog.OLD_VOICE_ID) add("Reads aloud")
    }
    return jobs.mapIndexed { i, j -> if (i == 0) j else j.replaceFirstChar { it.lowercase() } }.joinToString(", ").ifEmpty { null }
}

/** The model's own name, for the ones the catalog names after their job. */
private fun nameOf(m: ModelInfo): String = when (m.id) {
    ModelCatalog.LIVE_ID -> "Nemotron Speech Streaming"
    ModelCatalog.LIVE_FALLBACK_ID -> "Nemotron Speech Streaming, half-second steps"
    ModelCatalog.SPEAKER_ID -> "Nemotron Diarization"
    else -> m.name
}

/** The models the app works with as it's set now, in the order of the work: first your words, then what's made of them. */
internal fun modelsInUse(all: List<ModelInfo>, speech: ModelInfo?, notes: ModelInfo?): List<ModelInfo> {
    fun id(i: String) = all.firstOrNull { it.id == i }
    fun best(k: ModelKind) = all.firstOrNull { it.kind == k && it.recommended }
    return listOfNotNull(
        speech ?: best(ModelKind.WHISPER), id(ModelCatalog.LIVE_ID), id(ModelCatalog.SPEAKER_ID),
        notes ?: best(ModelKind.LLM), id(ModelCatalog.LINKS_LLM_ID), id(ModelCatalog.LINKS_JUDGE_ID), id(ModelCatalog.LINKS_WRITER_ID),
        id(ModelCatalog.LINKS_EMBED_ID), id(ModelCatalog.SEARCH_ID), best(ModelKind.VOICE),
    ).distinctBy { it.id }
}

private class Shelf(val used: List<ModelInfo>, val others: List<ModelInfo>, val speech: ModelInfo?, val notes: ModelInfo?, val installed: Set<String>, val downloads: Map<String, DownloadProgress>) {
    val here get() = used.count { it.id in installed }
}

@Composable
private fun shelf(vm: AppViewModel): Shelf {
    val mm = vm.core.models
    val all by mm.models.collectAsStateWithLifecycle()
    val installed by mm.installed.collectAsStateWithLifecycle()
    val downloads by mm.downloads.collectAsStateWithLifecycle()
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    return remember(all, installed, downloads, settings) {
        val speech = mm.selected(ModelKind.WHISPER)
        val notes = mm.selected(ModelKind.LLM)
        val used = modelsInUse(all, speech, notes)
        val ids = used.map { it.id }.toSet()
        Shelf(used, all.filter { it.id !in ids && (it.id in installed || it.id in downloads) }, speech, notes, installed, downloads)
    }
}

/** For the list of settings: how many of the app's models are on the phone. */
@Composable
internal fun modelsNow(vm: AppViewModel): String {
    val s = shelf(vm)
    val going = s.downloads.values.count { it.failed == null }
    return when {
        going > 0 -> if (going == 1) "Downloading 1 model" else "Downloading $going models"
        s.here == s.used.size -> "All ${s.used.size} are on your phone"
        else -> "${s.here} of ${s.used.size} are on your phone"
    }
}

@Composable
internal fun ModelsPage(vm: AppViewModel, at: ModelKind?) {
    val s = shelf(vm)
    val mm = vm.core.models
    val taken = remember(s.installed) { (s.used + s.others).filter { it.id in s.installed }.sumOf { it.sizeBytes } }
    val free = remember(s.installed, s.downloads.keys) { mm.freeBytes() }
    Text(
        "These run on your phone." + (if (taken > 0) " Together they take ${formatBytes(taken)}." else "") + (if (free > 0) " You have ${formatBytes(free)} free." else ""),
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 6.dp).testTag("models-room"),
    )
    // Before one is picked, the recommended one stands in its place.
    val speech = s.speech ?: s.used.firstOrNull { it.kind == ModelKind.WHISPER }
    val notes = s.notes ?: s.used.firstOrNull { it.kind == ModelKind.LLM && it.recommended }
    SettingsGroup {
        s.used.forEachIndexed { i, m ->
            if (i > 0) RowLine()
            // Opened to get one kind of model: that one, already open and in view.
            val first = at != null && m == s.used.firstOrNull { it.kind == at }
            InView(first) { ModelRow(vm, jobOf(m, speech, notes) ?: nameOf(m), m, s, open = first) }
        }
    }
    if (s.others.isNotEmpty()) SettingsGroup("Also on your phone", "The app doesn’t use these as it’s set now, so you can delete them to make room.") {
        s.others.forEachIndexed { i, m ->
            if (i > 0) RowLine()
            ModelRow(vm, jobOf(m, s.speech, s.notes) ?: "Not used now", m, s, open = false)
        }
    }
    SettingsGroup {
        SettingRow(
            "Try other models", "Pick a different one for turning speech into text, or for notes and answers", "settings-other-models",
            onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.OTHER_MODELS)) },
        )
    }
}

/** Brings [content] into view once, when the page opens for it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InView(wanted: Boolean, content: @Composable () -> Unit) {
    val r = remember { BringIntoViewRequester() }
    if (wanted) LaunchedEffect(Unit) { repeat(2) { withFrameNanos { } }; r.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(r)) { content() }
}

/** One model: its job, its name and size, and the button to get it. A tap on one that's here opens what else there is to it. */
@Composable
private fun ModelRow(vm: AppViewModel, job: String, m: ModelInfo, s: Shelf, open: Boolean) {
    val mm = vm.core.models
    var more by rememberSaveable(m.id) { mutableStateOf(open) }
    val here = m.id in s.installed
    val p = s.downloads[m.id]
    val turn by animateFloatAsState(if (more) 180f else 0f, label = "more")
    Column(Modifier.fillMaxWidth().animateContentSize().testTag("model-" + m.id)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { more = !more }.semantics { stateDescription = if (more) "Open" else "Closed" }
                .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowWords(job, "${nameOf(m)}, ${formatBytes(m.sizeBytes)}", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            if (!here && p == null) FilledTonalButton(onClick = { mm.download(m)?.let { vm.message(it) } }, modifier = Modifier.testTag("get-" + m.id)) { Text("Download") }
            else Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (p != null && !here) Progress(p, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), onCancel = { mm.cancelDownload(m) }, onDismiss = { mm.clearFailure(m) }) {
            mm.clearFailure(m); mm.download(m)?.let { vm.message(it) }
        }
        if (more) Details(vm, m, s, here)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Details(vm: AppViewModel, m: ModelInfo, s: Shelf, here: Boolean) {
    val mm = vm.core.models
    val picked = m.id == s.speech?.id || m.id == s.notes?.id
    Text(m.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
    val choice = m.kind == ModelKind.WHISPER || m.kind == ModelKind.LLM
    FlowRow(Modifier.padding(horizontal = 8.dp).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (here && choice && !picked) TextButton(onClick = { mm.select(m) }, modifier = Modifier.testTag("use-" + m.id)) { Text(if (m.kind == ModelKind.WHISPER) "Use for speech" else "Use for notes") }
        if (choice) TextButton(onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.OTHER_MODELS, m.kind)) }) { Text("Try another") }
        if (here) TextButton(onClick = { mm.delete(m) }, modifier = Modifier.testTag("delete-" + m.id)) { Text("Delete", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun Progress(p: DownloadProgress, modifier: Modifier, onCancel: () -> Unit, onDismiss: () -> Unit, onAgain: () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (p.failed != null) {
            Text(p.failed, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onAgain) { Text("Try again") }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
            return@Column
        }
        val f = p.fraction
        if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.note?.takeIf { p.downloaded <= 0 } ?: "${formatBytes(p.downloaded)} of ${formatBytes(p.total)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/**
 * On the page of something that needs a model of its own: the model, until it's on the phone. [line] puts
 * the dividing line above it, otherwise it's below.
 */
@Composable
internal fun NeedsModel(vm: AppViewModel, kind: ModelKind, line: Boolean = true) {
    val s = shelf(vm)
    val m = s.used.firstOrNull { it.kind == kind } ?: return
    if (m.id in s.installed || kind == ModelKind.LIVE && ModelCatalog.LIVE_FALLBACK_ID in s.installed) return
    if (line) RowLine()
    ModelRow(vm, if (kind == ModelKind.VOICE) "Get the reading voice" else "It needs a model", m, s, open = false)
    if (!line) RowLine()
}

// ------------------------------------------------------------------ try other models

@Composable
internal fun OtherModelsPage(vm: AppViewModel, at: ModelKind?) {
    InView(at == ModelKind.WHISPER) { ModelList(vm, ModelKind.WHISPER) }
    InView(at == ModelKind.LLM) { ModelList(vm, ModelKind.LLM) }
    val mm = vm.core.models
    val installed by mm.installed.collectAsStateWithLifecycle()
    val downloads by mm.downloads.collectAsStateWithLifecycle()
    val slow = remember { mm.byId(ModelCatalog.LIVE_FALLBACK_ID) } ?: return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Live text", style = MaterialTheme.typography.titleLarge)
        ModelCard(
            slow, slow.id in installed, slow.id in installed, downloads[slow.id],
            onDownload = { mm.download(slow)?.let { vm.message(it) } }, onCancel = { mm.cancelDownload(slow) }, onUse = null,
            onDelete = { mm.delete(slow) }, onDismissError = { mm.clearFailure(slow) },
        )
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (kind == ModelKind.WHISPER) "Speech into text" else "Notes and answers", style = MaterialTheme.typography.titleLarge)
        Text(
            if (kind == ModelKind.WHISPER) "Bigger ones are more accurate but slower."
            else "These write summaries, to-do lists and answers. Around 4B is the sweet spot on your phone.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        OutlinedButton(onClick = { vm.navigate(Screen.HfBrowser(kind)) }) { Text("Find more on Hugging Face") }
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
        modifier = Modifier.testTag("model-" + m.id),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(nameOf(m), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (m.recommended) Text("Recommended", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(m.description, style = MaterialTheme.typography.bodySmall)
            Text(formatBytes(m.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                progress != null -> Progress(progress, Modifier, onCancel = onCancel, onDismiss = onDismissError) { onDismissError(); onDownload() }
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
