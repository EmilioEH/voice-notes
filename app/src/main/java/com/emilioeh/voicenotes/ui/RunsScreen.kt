package com.emilioeh.voicenotes.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.diag.TranscriptRun

/** Every transcription attempt, with speed and phone strain, to compare models. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunsScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val runs by vm.core.runs.runs.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text("Transcript runs") },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).readableWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Each time you make a transcript, its speed and how hard the phone worked are saved here. Share them as a spreadsheet file to compare models.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = runs.isNotEmpty(), onClick = {
                    val file = vm.core.runs.exportCsv()
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/csv")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, "Voice Notes transcript runs")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    ctx.startActivity(Intent.createChooser(send, "Share runs"))
                }) { Text("Share as spreadsheet") }
                TextButton(enabled = runs.isNotEmpty(), onClick = { confirmClear = true }) { Text("Clear") }
            }

            if (runs.isNotEmpty()) ModelSummary(runs)

            if (runs.isEmpty()) {
                Text(
                    "No runs yet. Make a transcript and it will show up here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            runs.forEach { RunCard(it) }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all runs?") },
            text = { Text("This deletes the saved measurements. Your recordings and transcripts stay.") },
            confirmButton = { TextButton(onClick = { vm.core.runs.clear(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

/** Averages per model across finished runs. */
@Composable
private fun ModelSummary(runs: List<TranscriptRun>) {
    val groups = runs.filter { it.outcome == "finished" }.groupBy { it.modelName }
    if (groups.isEmpty()) return
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("By model (finished runs)", style = MaterialTheme.typography.titleSmall)
            groups.forEach { (name, list) ->
                val speed = list.map { it.speed }.average()
                val battery = list.map { (it.batteryStart - it.batteryEnd).coerceAtLeast(0) }.average()
                val ratings = list.mapNotNull { it.rating }
                val edits = list.mapNotNull { it.editPercent }
                Text(
                    buildString {
                        append("$name: ${list.size} run${if (list.size == 1) "" else "s"}, ")
                        append("%.1fx real time on average".format(speed))
                        append(", %.1f%% battery per run".format(battery))
                        if (ratings.isNotEmpty()) append(", rated %.1f of 5".format(ratings.average()))
                        if (edits.isNotEmpty()) append(", you fixed %.0f%% of words".format(edits.average()))
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun RunCard(r: TranscriptRun) {
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(r.modelName, style = MaterialTheme.typography.titleSmall)
            Text(
                "${r.recordingTitle} · ${formatDate(r.startedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val outcome = when (r.outcome) {
                "finished" -> "Finished"
                "stopped" -> "Stopped"
                else -> "Failed" + (r.error?.let { ": $it" } ?: "")
            }
            Text(outcome, style = MaterialTheme.typography.bodySmall,
                color = if (r.outcome == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text(
                buildString {
                    append("Audio ${formatDuration(r.audioMs)}, transcribing took ${formatDuration(r.transcribeMs)}")
                    if (r.speed > 0) append(" (%.1fx real time)".format(r.speed))
                    append(". Loading the model took %.1f s, preparing audio %.1f s.".format(r.loadMs / 1000.0, r.prepMs / 1000.0))
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                buildString {
                    append("Memory ${r.peakMemoryMb} MB. ")
                    if (r.batteryStart >= 0 && r.batteryEnd >= 0) append("Battery ${r.batteryStart}% to ${r.batteryEnd}%. ")
                    append("Temperature %.0f to %.0f °C, heat level %s. ".format(r.tempStartC, r.tempEndC, TranscriptRun.thermalLabel(r.worstThermal)))
                    append("In the background ${r.backgroundPercent}% of the time.")
                    if (r.charging) append(" Charging.")
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                buildString {
                    append("${r.words} words, ${r.threads} threads")
                    r.languageDetected?.let { append(", language $it") }
                    if (r.diffModel != null && r.diffPercent != null)
                        append(". %.0f%% of words differ from %s".format(r.diffPercent, r.diffModel))
                    r.rating?.let { append(". Rated $it of 5") }
                    r.editPercent?.let { append(". You fixed %.0f%% of words".format(it)) }
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
