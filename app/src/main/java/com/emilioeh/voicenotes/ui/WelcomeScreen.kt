package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.storage.StorageMirror

/**
 * What a new app asks first: the folder everything is saved to. If the folder already holds things
 * from before, they come in here, and this page says how that went.
 */
@Composable
fun WelcomeScreen(vm: AppViewModel, actions: AppActions, host: @Composable () -> Unit) {
    val s by vm.core.mirror.state.collectAsStateWithLifecycle()
    val done = { vm.core.mirror.seen(); vm.core.settings.update { copy(folderAsked = true) } }
    Surface(color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("welcome")) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.clip(RoundedCornerShape(26.dp))) { MotifCloth(cloth.take(6), columns = 6) }
                val arriving = s.arriving
                val arrived = s.arrived
                when {
                    arriving != null -> Coming(arriving)
                    arrived != null -> Came(arrived, s, actions, done)
                    else -> Ask(s, actions, done)
                }
            }
            Box(Modifier.align(Alignment.BottomCenter)) { host() }
        }
    }
}

@Composable
private fun Ask(s: StorageMirror.State, actions: AppActions, later: () -> Unit) {
    Text("Pick a folder for your library", style = homeTitle(30, 36), modifier = Modifier.padding(top = 8.dp))
    Text(
        "Vox Motif saves everything there by itself, as you go. On a new phone or after a fresh install, pick the same folder and it all comes back.",
        style = MaterialTheme.typography.bodyLarge,
    )
    Panel26 {
        Text("Moving from the older Vox Motif?", style = homeTitle(20, 25))
        Text(
            "Pick the folder it saves to. Your recordings come in with their words, notes and folders, and what it saved there stays as it is.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    s.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    BigButton("Pick a folder", "pick-folder", actions.pickStorageFolder)
    TextButton(onClick = later, modifier = Modifier.fillMaxWidth().testTag("folder-later")) { Text("Not now") }
}

@Composable
private fun Coming(a: StorageMirror.Arriving) {
    // The screen stays on: with it off, Android may stop the copying halfway (it goes on when the app is opened again).
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Text("Looking in your folder", style = homeTitle(30, 36), modifier = Modifier.padding(top = 8.dp).testTag("arriving"))
    Text(
        if (a.total == 0) "One moment." else "Bringing in ${a.done + 1} of ${a.total}. Keep the app open until it’s done.",
        style = MaterialTheme.typography.bodyLarge,
    )
    if (a.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { a.done.toFloat() / a.total }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun Came(a: StorageMirror.Arrived, s: StorageMirror.State, actions: AppActions, done: () -> Unit) {
    Text(
        if (a.back + a.old + a.pieces > 0) "Everything found is in" else if (a.failed + a.waiting > 0) "Some things couldn’t come in" else "Your folder is ready",
        style = homeTitle(30, 36), modifier = Modifier.padding(top = 8.dp).testTag("arrived"),
    )
    Panel26 {
        arrivedLines(a).forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
        if (a.nothing) Text("There was nothing from Vox Motif in it, so you start fresh. What you make is saved there from now on.", style = MaterialTheme.typography.bodyLarge)
    }
    if (a.old > 0) Text(
        "To-dos you had ticked show as open again. Insights are found again from your notes, and you can add listening pieces and name voices again.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    s.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    BigButton("Open Vox Motif", "folder-done", done)
    if (a.nothing || a.failed > 0) TextButton(onClick = actions.pickStorageFolder, modifier = Modifier.fillMaxWidth()) { Text("Pick another folder") }
}

/** What came in from a folder, a line for each kind. */
fun arrivedLines(a: StorageMirror.Arrived): List<String> {
    fun n(count: Int, one: String, many: String) = if (count == 1) "1 $one" else "$count $many"
    return listOfNotNull(
        a.back.takeIf { it > 0 }?.let { n(it, "recording", "recordings") + " brought back" },
        a.pieces.takeIf { it > 0 }?.let { n(it, "listening piece", "listening pieces") + " brought back" },
        a.old.takeIf { it > 0 }?.let { n(it, "recording", "recordings") + " from the older Vox Motif" },
        a.filled.takeIf { it > 0 }?.let { n(it, "recording", "recordings") + " got words and notes" },
        a.waiting.takeIf { it > 0 }?.let { n(it, "recording is", "recordings are") + " still being saved there. Look again in a few minutes: Settings, Your folder." },
        a.failed.takeIf { it > 0 }?.let { n(it, "item", "items") + " couldn’t be read. Nothing in the folder was changed, so you can try again." },
    )
}

@Composable
private fun Panel26(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(homeInk.panel).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun BigButton(label: String, tag: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = homeInk.record, contentColor = homeInk.onRecord, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag(tag)) {
        Box(Modifier.heightIn(min = 56.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.titleMedium) }
    }
}
