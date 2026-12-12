package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.work.Job
import com.emilioeh.voicenotes.work.RecordingService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, host: @Composable () -> Unit, onRecord: () -> Unit, onImport: () -> Unit) {
    val recordings by vm.core.store.recordings.collectAsStateWithLifecycle()
    val version by vm.core.store.version.collectAsStateWithLifecycle()
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val recorder by RecordingService.state.collectAsStateWithLifecycle()

    val hasWhisper = vm.core.models.installedOf(ModelKind.WHISPER).isNotEmpty()
    val hasLlm = vm.core.models.installedOf(ModelKind.LLM).isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Voice Notes") },
                actions = {
                    IconButton(onClick = onImport) { IconRes(R.drawable.ic_upload, "Import audio") }
                    IconButton(onClick = { vm.navigate(Screen.Models()) }) { IconRes(R.drawable.ic_models, "Models and settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { if (recorder.active) vm.navigate(Screen.Recorder) else onRecord() },
                icon = { IconRes(R.drawable.ic_mic, null) },
                text = { Text(if (recorder.active) "Recording…" else "Record") },
            )
        },
        snackbarHost = host,
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (importing) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (!hasWhisper || !hasLlm) {
                item(key = "setup") {
                    SetupCard(hasWhisper, hasLlm) { tab -> vm.navigate(Screen.Models(tab)) }
                }
            }
            if (recordings.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No recordings yet", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Tap Record, import a file, or share audio to Voice Notes from another app such as your BOYA recorder's app.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(onClick = onImport) { Text("Import audio") }
                    }
                }
            }
            items(recordings, key = { it.id }) { r ->
                val status = remember(r.id, version, installed) { vm.core.store.status(r.id) }
                val busy = current?.job?.recordingId == r.id
                val queued = queue.any { it.recordingId == r.id }
                RecordingRow(
                    r = r,
                    subtitle = buildString {
                        append(formatDate(r.createdAt))
                        if (r.durationMs > 0) append(" · ").append(formatDuration(r.durationMs))
                    },
                    badge = when {
                        busy -> current?.phase ?: "Working"
                        queued -> "Waiting"
                        status.outputs.contains(OutputType.SUMMARY) -> "Summarized"
                        status.hasTranscript -> "Transcribed"
                        else -> null
                    },
                    onClick = { vm.navigate(Screen.Detail(r.id)) },
                )
            }
        }
    }
}

@Composable
private fun SetupCard(hasWhisper: Boolean, hasLlm: Boolean, open: (Int) -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Get set up", style = MaterialTheme.typography.titleMedium)
            Text(
                "Everything runs on your phone. Download a speech model to make transcripts and a summary model for summaries and to-dos. Downloads need Wi-Fi or data once.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasWhisper) OutlinedButton(onClick = { open(0) }) { Text("Speech model") }
                if (!hasLlm) OutlinedButton(onClick = { open(1) }) { Text("Summary model") }
            }
        }
    }
}

@Composable
private fun RecordingRow(r: Recording, subtitle: String, badge: String?, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconRes(if (r.source == "recorded") R.drawable.ic_mic else R.drawable.ic_upload, null)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (badge != null) {
                Box(Modifier.padding(start = 8.dp)) {
                    Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
