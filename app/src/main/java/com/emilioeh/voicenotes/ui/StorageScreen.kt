package com.emilioeh.voicenotes.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.storage.StorageMirror
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun Intro(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp))

/** Your folder: where everything is saved, and how that's going. */
@Composable
internal fun FolderPage(vm: AppViewModel, actions: AppActions) {
    val ctx = LocalContext.current
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val mirror by vm.core.mirror.state.collectAsStateWithLifecycle()
    var confirmStop by remember { mutableStateOf(false) }
    val name by produceState<String?>(null, settings.storageUri) {
        value = settings.storageUri?.let { uri -> withContext(Dispatchers.IO) { treeName(ctx, uri) } }
    }
    Intro(
        "Vox Motif saves everything to a folder you pick, by itself, as it changes: recordings, transcripts, notes, ticked to-dos, insights, folders, voices, listening pieces and settings. Pick the same folder on a new phone or after a fresh install and it all comes back.",
    )
    if (settings.storageUri == null) {
        Button(onClick = actions.pickStorageFolder) { Text("Choose a folder") }
        return
    }
    SettingsGroup {
        SettingRow(
            "Where it saves", name?.let { "$it, in “${StorageMirror.HOME}”" } ?: "A folder you can’t reach right now", "folder-change",
            onClick = actions.pickStorageFolder,
        ) { Text("Change", style = MaterialTheme.typography.labelLarge, color = homeInk.accent) }
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val arriving = mirror.arriving
            when {
                arriving != null -> {
                    if (arriving.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { arriving.done.toFloat() / arriving.total }, modifier = Modifier.fillMaxWidth())
                    Text("Looking in your folder", style = MaterialTheme.typography.bodyMedium)
                }
                mirror.working && mirror.total > 0 -> {
                    LinearProgressIndicator(progress = { mirror.done.toFloat() / mirror.total }, modifier = Modifier.fillMaxWidth())
                    Text("Saving ${mirror.done} of ${mirror.total}", style = MaterialTheme.typography.bodyMedium)
                }
                mirror.working -> Text("Saving…", style = MaterialTheme.typography.bodyMedium)
                mirror.error != null -> Text("Not everything is saved. ${mirror.error}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                mirror.lastSyncAt > 0 -> Text("Everything is saved", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("all-saved"))
            }
            mirror.arrived?.let { a ->
                (if (a.nothing) listOf("Nothing new was found.") else arrivedLines(a)).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    SettingsGroup {
        SettingRow("Save all again", "Writes every file once more, if something in the folder looks wrong", "folder-again", onClick = { vm.core.mirror.saveAgain() }, arrow = false, enabled = !mirror.working)
        RowLine()
        SettingRow("Bring in from the older app", "Recordings the older Vox Motif has saved since", "folder-older", onClick = { vm.core.mirror.lookForOld() }, arrow = false, enabled = mirror.arriving == null)
        RowLine()
        SettingRow("Stop saving", "New things stay only inside the app", "folder-stop", onClick = { confirmStop = true }, arrow = false, danger = true)
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop saving?") },
            text = { Text("What’s already in the folder stays there. Anything new or changed is only kept inside the app.") },
            confirmButton = { TextButton(onClick = { confirmStop = false; vm.setStorageFolder(null) }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Cancel") } },
        )
    }
}

/** The BOYA Notra: setting it up once, and bringing in what's on it. */
@Composable
internal fun NotraPage(vm: AppViewModel, actions: AppActions) {
    val ctx = LocalContext.current
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val firstLook by vm.notraFirstLook.collectAsStateWithLifecycle()
    val busy by vm.notraBusy.collectAsStateWithLifecycle()
    val name by produceState<String?>(null, settings.notraUri, busy) {
        value = settings.notraUri?.let { uri -> withContext(Dispatchers.IO) { treeName(ctx, uri) } }
    }
    if (settings.notraUri == null) {
        Intro("Plug the Notra into your phone with a USB-C cable and put it in USB drive mode (its light blinks green). Then tap below and pick the Notra in the list. You only do this once.")
        Button(onClick = actions.pickNotraFolder) { Text("Choose the Notra") }
    } else {
        Intro("When you plug it in, Android asks whether to open Vox Motif. Tick Always and tap OK. New recordings then come into the BOYA Notra folder by themselves.")
        SettingsGroup {
            SettingRow("Set up", name ?: "The Notra is unplugged", "notra-change", onClick = actions.pickNotraFolder) {
                Text("Pick again", style = MaterialTheme.typography.labelLarge, color = homeInk.accent)
            }
            RowLine()
            SwitchRow("Transcribe its recordings by themselves", null, settings.notraAutoTranscribe, "notra-switch") { on -> vm.core.settings.update { copy(notraAutoTranscribe = on) } }
            RowLine()
            SettingRow("Check for new recordings now", null, "notra-check", onClick = { vm.importFromNotra(pluggedIn = false) }, arrow = false, enabled = !busy)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            RowLine()
            SettingRow("Forget the Notra", null, "notra-forget", onClick = { vm.forgetNotra() }, arrow = false, danger = true)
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
                        ", or only bring in recordings you make from now on?",
                )
            },
            confirmButton = { TextButton(onClick = { vm.answerNotraFirstLook(importAll = true) }) { Text("Bring in all") } },
            dismissButton = { TextButton(onClick = { vm.answerNotraFirstLook(importAll = false) }) { Text("Only new ones") } },
        )
    }
}

private fun treeName(ctx: android.content.Context, uri: String): String? = runCatching {
    DocumentFile.fromTreeUri(ctx, Uri.parse(uri))?.takeIf { it.exists() }?.name
}.getOrNull()
