package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R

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
 * A small pill on a row on Home: tap to move the item into the folder it fits, or the cross to keep it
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
