package com.emilioeh.voicenotes.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.usb.NotraImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where copies are saved, and the BOYA Notra set-up. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(vm: AppViewModel, host: @Composable () -> Unit, actions: AppActions) {
    val ctx = LocalContext.current
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val mirror by vm.core.mirror.state.collectAsStateWithLifecycle()
    val firstLook by vm.notraFirstLook.collectAsStateWithLifecycle()
    val notraBusy by vm.notraBusy.collectAsStateWithLifecycle()
    var usbReport by remember { mutableStateOf<String?>(null) }
    var confirmStop by remember { mutableStateOf(false) }

    val storageName by produceState<String?>(null, settings.storageUri) {
        value = settings.storageUri?.let { uri -> withContext(Dispatchers.IO) { treeName(ctx, uri) } }
    }
    val notraName by produceState<String?>(null, settings.notraUri, notraBusy) {
        value = settings.notraUri?.let { uri -> withContext(Dispatchers.IO) { treeName(ctx, uri) } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text("Storage and BOYA Notra") },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).readableWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Where your files are saved", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Voice Notes always keeps its own working copy inside the app. Pick a folder and it also saves a copy of each recording there: the audio, the transcript as a text file, summaries and to-dos as notes, and a spreadsheet of transcript runs. You can open them in My Files.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (settings.storageUri == null) {
                        Button(onClick = actions.pickStorageFolder) { Text("Choose a folder") }
                    } else {
                        Text(
                            "Saving copies to: " + (storageName ?: "a folder you can't reach right now"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        when {
                            mirror.working && mirror.total > 0 -> {
                                LinearProgressIndicator(
                                    progress = { mirror.done.toFloat() / mirror.total },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text("Copying ${mirror.done} of ${mirror.total}", style = MaterialTheme.typography.bodySmall)
                            }
                            mirror.working -> Text("Copying…", style = MaterialTheme.typography.bodySmall)
                            mirror.error != null -> Text(
                                "Last copy had a problem: ${mirror.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            mirror.lastSyncAt > 0 -> Text("Up to date", style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = actions.pickStorageFolder) { Text("Change folder") }
                            OutlinedButton(onClick = { vm.core.mirror.syncAll() }, enabled = !mirror.working) { Text("Copy all again") }
                        }
                        TextButton(onClick = { confirmStop = true }) { Text("Stop saving copies") }
                    }
                }
            }

            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("BOYA Notra", style = MaterialTheme.typography.titleMedium)
                    if (settings.notraUri == null) {
                        Text(
                            "Plug the Notra into your phone with a USB-C cable and put it in USB drive mode (its light blinks green). Then tap below and pick the Notra in the list. You only do this once.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = actions.pickNotraFolder) { Text("Choose the Notra") }
                    } else {
                        Text(
                            "Set up: " + (notraName ?: "Notra (unplugged)"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "When you plug it in, Android asks whether to open Voice Notes. Tick Always and tap OK. New recordings then come into the BOYA Notra folder by themselves.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Transcribe new recordings automatically", modifier = Modifier.weight(1f))
                            Switch(
                                checked = settings.notraAutoTranscribe,
                                onCheckedChange = { on -> vm.core.settings.update { copy(notraAutoTranscribe = on) } },
                            )
                        }
                        if (notraBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.importFromNotra(pluggedIn = false) }, enabled = !notraBusy) { Text("Check now") }
                            OutlinedButton(onClick = actions.pickNotraFolder) { Text("Pick again") }
                        }
                        TextButton(onClick = { vm.forgetNotra() }) { Text("Forget the Notra") }
                    }
                }
            }

            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("USB check", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Shows what your phone sees over USB right now. Plug in the Notra first. Handy if it doesn't show up.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = { usbReport = NotraImport.usbReport(ctx) }) { Text("Show USB devices") }
                    usbReport?.let { report ->
                        SelectionContainer {
                            Text(report, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                        TextButton(onClick = { copyToClipboard(ctx, "USB check", report) }) { Text("Copy") }
                    }
                }
            }
        }
    }

    firstLook?.let { look ->
        AlertDialog(
            onDismissRequest = { vm.answerNotraFirstLook(importAll = false) },
            title = { Text("The Notra has ${look.count} recording${if (look.count == 1) "" else "s"}") },
            text = {
                Text(
                    "Bring them all in now" +
                        (if (settings.notraAutoTranscribe) " and transcribe them" else "") +
                        ", or only bring in recordings you make from now on?"
                )
            },
            confirmButton = { TextButton(onClick = { vm.answerNotraFirstLook(importAll = true) }) { Text("Bring in all") } },
            dismissButton = { TextButton(onClick = { vm.answerNotraFirstLook(importAll = false) }) { Text("Only new ones") } },
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop saving copies?") },
            text = { Text("Copies already in the folder stay there. New recordings will only be kept inside the app.") },
            confirmButton = { TextButton(onClick = { confirmStop = false; vm.setStorageFolder(null) }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Cancel") } },
        )
    }
}

private fun treeName(ctx: android.content.Context, uri: String): String? = runCatching {
    DocumentFile.fromTreeUri(ctx, Uri.parse(uri))?.takeIf { it.exists() }?.name
}.getOrNull()
