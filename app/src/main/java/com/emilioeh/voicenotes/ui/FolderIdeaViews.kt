package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.NewFolderIdea

/** The folder an item's idea points at, by its full path ("Health › Sleep"), or null when it has none. */
@Composable
fun folderIdeaName(vm: AppViewModel, key: String): String? {
    val ideas by vm.core.folderIdeas.ideas.collectAsStateWithLifecycle()
    val folders by vm.core.folders.folders.collectAsStateWithLifecycle()
    val idea = ideas[key] ?: return null
    if (folders.none { it.id == idea.folderId }) return null
    return vm.core.folders.path(idea.folderId).joinToString(" › ") { it.name }
}

/**
 * A small pill on a row in the Library: tap to move the item into the folder it fits, or the cross to keep it
 * where it is.
 */
@Composable
fun FolderIdeaChip(folderName: String, onMove: () -> Unit, onNo: () -> Unit) {
    val look = LocalLook.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        Surface(
            onClick = onMove,
            shape = CircleShape,
            color = look.action.copy(alpha = 0.16f),
            modifier = Modifier.testTag("idea-move"),
        ) {
            Row(Modifier.padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconRes(R.drawable.ic_folder, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Move to $folderName", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onNo, modifier = Modifier.size(36.dp).testTag("idea-no")) {
            Icon(Icons.Filled.Close, contentDescription = "Keep it here", modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * On a recording or a thing to listen to that isn't in a folder: the folder it fits, with Move, Other
 * folder (the folder picker, best fits first) and No.
 */
@Composable
fun FolderIdeaBanner(vm: AppViewModel, key: String, onOther: () -> Unit, modifier: Modifier = Modifier) {
    val name = folderIdeaName(vm, key) ?: return
    Panel(modifier.fillMaxWidth().testTag("idea-banner")) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconRes(R.drawable.ic_folder, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    "This looks like it belongs in $name.",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.declineIdea(key) }, modifier = Modifier.testTag("idea-banner-no")) { Text("No") }
                TextButton(onClick = onOther) { Text("Other folder") }
                FilledTonalButton(onClick = { vm.acceptIdea(key) }, modifier = Modifier.testTag("idea-banner-move")) { Text("Move") }
            }
        }
    }
}

/** A small dot that says there's something new to look at, like a folder idea. */
@Composable
fun IdeaDot(modifier: Modifier = Modifier) {
    Box(modifier.size(9.dp).background(MaterialTheme.colorScheme.error, CircleShape).testTag("idea-dot"))
}

/**
 * New folder ideas in a sheet: each with its name, why its items go together, and every item with a
 * checkbox and the passage that matches the others best (tap it to open the item there). Make folder
 * moves the ticked items into a new folder with that name. On Home, [onEmptyFolder] offers a plain
 * new folder too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewFolderIdeasSheet(vm: AppViewModel, ideas: List<NewFolderIdea>, onDismiss: () -> Unit, onEmptyFolder: (() -> Unit)? = null) {
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("new-folder-sheet")) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onEmptyFolder != null) {
                OutlinedButton(onClick = onEmptyFolder, modifier = Modifier.fillMaxWidth().testTag("empty-folder")) {
                    IconRes(R.drawable.ic_folder, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Make an empty folder")
                }
            }
            if (ideas.isNotEmpty()) {
                Text(if (ideas.size == 1) "Folder idea" else "Folder ideas", style = MaterialTheme.typography.titleLarge)
            }
            ideas.forEachIndexed { i, idea ->
                if (i > 0) HorizontalDivider()
                NewFolderIdeaBlock(vm, idea, onDone = { if (ideas.size == 1) onDismiss() }, onOpen = onDismiss)
            }
        }
    }
}

@Composable
private fun NewFolderIdeaBlock(vm: AppViewModel, idea: NewFolderIdea, onDone: () -> Unit, onOpen: () -> Unit) {
    val ticked = remember(idea.id) { mutableStateMapOf<String, Boolean>().apply { idea.keys.forEach { put(it, true) } } }
    var name by remember(idea.id, idea.name) { mutableStateOf(idea.name) }
    var naming by remember(idea.id) { mutableStateOf(false) }
    val chosen = idea.keys.filter { ticked[it] != false }
    fun make(n: String) {
        vm.acceptNewFolder(idea, n, chosen)
        onDone()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("new-folder-idea")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconRes(R.drawable.ic_folder, null, Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                name ?: "New folder",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).testTag("new-folder-name"),
            )
            TextButton(onClick = { naming = true }) { Text(if (name == null) "Name it" else "Rename") }
        }
        Text(
            idea.why ?: "These ${idea.keys.size} items seem to be about the same thing. The parts that match best are below.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        idea.keys.forEach { key ->
            val id = key.substringAfter(':')
            val isRec = key.startsWith("rec:")
            val title = if (isRec) vm.core.store.get(id)?.title else vm.core.reads.get(id)?.title
            val chunk = idea.excerpts[key]
            Row(verticalAlignment = Alignment.Top) {
                Checkbox(
                    checked = ticked[key] != false,
                    onCheckedChange = { ticked[key] = it },
                    modifier = Modifier.testTag("idea-item-check"),
                )
                Column(Modifier.weight(1f).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title ?: "Untitled", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (chunk != null) {
                        val at = if (isRec && chunk.startMs >= 0) "At ${clock(chunk.startMs)}: " else ""
                        Surface(
                            onClick = {
                                val jump = Jump(atMs = chunk.startMs, section = chunk.section, block = chunk.block, text = chunk.text)
                                onOpen()
                                vm.navigate(if (isRec) Screen.Detail(id, jump) else Screen.Reading(id, jump))
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth().testTag("idea-excerpt"),
                        ) {
                            Text(
                                at + "\u201C" + chunk.text.replace(Regex("\\s+"), " ").trim() + "\u201D",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.declineNewFolder(idea.id); onDone() }, modifier = Modifier.testTag("new-folder-no")) { Text("No") }
            FilledTonalButton(
                onClick = { name?.let { make(it) } ?: run { naming = true } },
                enabled = chosen.isNotEmpty(),
                modifier = Modifier.testTag("new-folder-make"),
            ) { Text("Make folder with ${chosen.size}") }
        }
    }
    if (naming) {
        NameDialog(title = "Folder name", initial = name.orEmpty(), confirm = "Save", onDismiss = { naming = false }) { n ->
            naming = false
            name = n.trim().ifBlank { name }
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
