package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.Entry
import com.emilioeh.voicenotes.data.Today
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The item whose Move or Delete box is open, for the rows on a page. Keys are "rec:<id>" and "read:<id>". */
class ItemMenus {
    var moving by mutableStateOf<String?>(null)
    var deleting by mutableStateOf<String?>(null)
}

/** The Move to folder and Delete boxes for a page's rows. */
@Composable
fun rememberItemMenus(vm: AppViewModel): ItemMenus {
    val m = remember { ItemMenus() }
    val store = vm.core.store
    val reads = vm.core.reads
    m.moving?.let { key ->
        val id = key.substringAfter(':')
        val rec = key.startsWith("rec:")
        MoveToFolderDialog(
            vm = vm,
            currentFolderId = if (rec) store.get(id)?.folderId else reads.get(id)?.folderId,
            onDismiss = { m.moving = null },
            itemKey = key,
        ) { target ->
            m.moving = null
            if (rec) vm.moveToFolder(id, target) else vm.moveReadToFolder(id, target)
        }
    }
    m.deleting?.let { key ->
        val id = key.substringAfter(':')
        val rec = key.startsWith("rec:")
        val title = (if (rec) store.get(id)?.title else reads.get(id)?.title) ?: "this"
        AlertDialog(
            onDismissRequest = { m.deleting = null },
            title = { Text("Delete $title?") },
            text = {
                Text(
                    if (rec) "The audio, transcript and summaries will be removed. This can't be undone."
                    else "It goes from your list, with its moments. The original page or file isn't touched. Voice notes you recorded stay.",
                )
            },
            confirmButton = { TextButton(onClick = { m.deleting = null; if (rec) vm.deleteRecording(id) else vm.deleteRead(id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { m.deleting = null }) { Text("Cancel") } },
        )
    }
    return m
}

/**
 * One recording or piece in a list: a tap opens it, holding it offers Move to folder and Delete.
 * [folderName] adds which folder it's in, [day] the day it's from, and [idea] the folder it seems to
 * belong in, one tap away.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryRow(
    vm: AppViewModel,
    e: Entry,
    menus: ItemMenus,
    folderName: String? = null,
    day: String? = null,
    badge: String? = null,
    idea: String? = null,
) {
    val ink = homeInk
    var menu by remember { mutableStateOf(false) }
    val piece = e is Entry.Piece
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(if (piece) MaterialTheme.colorScheme.tertiaryContainer else ink.panel)
                .combinedClickable(
                    onClick = { vm.navigate(if (piece) Screen.Focus(e.id) else Screen.Detail(e.id)) },
                    onLongClick = { menu = true },
                )
                .testTag(if (piece) "read-row" else "rec-row")
                .padding(horizontal = 14.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                when (e) {
                    is Entry.Piece -> IconRes(R.drawable.ic_headphones, null, Modifier.size(26.dp))
                    is Entry.Rec -> NoteGlyph(
                        NoteKind.of(e.people.size, imported = e.item.recording.source != "recorded"),
                        speakerColor(e.people.firstOrNull()?.speaker ?: 0), 40.dp,
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(e.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val about = when (e) {
                    is Entry.Piece -> listOf(e.standing)
                    is Entry.Rec -> listOfNotNull(
                        listOfNotNull(day, timeOf(e.createdAt)).joinToString(if (day == "Yesterday") " " else ", "),
                        e.item.recording.durationMs.takeIf { it > 0 }?.let { Today.lengthText(it) },
                        e.who,
                    )
                } + listOfNotNull(folderName?.let { "in $it" }, badge)
                Text(about.joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                (e as? Entry.Rec)?.item?.snippet?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                if (idea != null) FolderIdeaChip(idea, { vm.acceptIdea(e.key) }, { vm.declineIdea(e.key) })
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; menus.moving = e.key })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; menus.deleting = e.key })
        }
    }
}

/** "Today", "Yesterday", "Thursday, Dec 10" or "Dec 10, 2025". */
fun dayLabel(ms: Long, today: LocalDate = LocalDate.now()): String {
    val day = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEEE, MMM d" else "MMM d, yyyy", Locale.getDefault()))
    }
}

/** Reads the day off the phone. A test can put another one here. */
internal var phoneDay: () -> LocalDate = { LocalDate.now() }

/** The day it is, read again when [key] changes and each time the app comes back to the screen, so a page left open overnight is right in the morning. */
@Composable
fun rememberToday(key: Any?): LocalDate {
    var day by remember { mutableStateOf(phoneDay()) }
    LaunchedEffect(key) { day = phoneDay() }
    LifecycleResumeEffect(Unit) {
        day = phoneDay()
        onPauseOrDispose { }
    }
    return day
}

fun timeOf(ms: Long): String =
    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))

/** A dialog with one text box, for naming a folder. */
@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text("Folder name") }, modifier = Modifier.testTag("folder-name"))
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Pick a folder for a recording, or take it out of any folder, or make a new folder. */
@Composable
fun MoveToFolderDialog(vm: AppViewModel, currentFolderId: String?, onDismiss: () -> Unit, itemKey: String? = null, onPick: (String?) -> Unit) {
    val folders by vm.core.folders.folders.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    // A name for a new folder that fits this item, from the app's subject words.
    val suggested by produceState<String?>(null, itemKey) { value = itemKey?.let { vm.core.folderIdeas.suggestName(it) } }
    if (creating) {
        NameDialog(title = "New folder", initial = suggested.orEmpty(), confirm = "Create and move", onDismiss = { creating = false }) { name ->
            creating = false
            onPick(vm.createFolder(name))
        }
        return
    }
    // Every folder by its full path, so a subfolder reads "Work › Clients".
    val named = remember(folders) {
        folders.map { f -> f.id to vm.core.folders.path(f.id).joinToString(" › ") { it.name } }.sortedBy { it.second.lowercase() }
    }
    // The folders this item fits best go first.
    val best = remember(folders, itemKey) { itemKey?.let { vm.core.folderIdeas.bestFits(it) }.orEmpty().filter { it != currentFolderId } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to folder") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (currentFolderId != null) {
                    TextButton(onClick = { onPick(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("No folder", modifier = Modifier.fillMaxWidth())
                    }
                }
                if (best.isNotEmpty()) {
                    Text("Best fits", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp, top = 4.dp))
                    best.forEach { id ->
                        val name = named.firstOrNull { it.first == id }?.second ?: return@forEach
                        TextButton(onClick = { onPick(id) }, modifier = Modifier.fillMaxWidth().testTag("best-fit")) {
                            Text(name, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    Text("All folders", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp, top = 8.dp))
                }
                named.forEach { (id, name) ->
                    TextButton(onClick = { onPick(id) }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (id == currentFolderId) "✓ " else "") + name, modifier = Modifier.fillMaxWidth())
                    }
                }
                TextButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().testTag("new-folder-row")) {
                    Text(suggested?.let { "New folder: $it…" } ?: "New folder…", modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
