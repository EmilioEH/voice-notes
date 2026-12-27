package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.Read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Whether [read] is long and still waits for an answer about links. False until the links models are here. */
@Composable
fun asksForLinks(vm: AppViewModel, read: Read?): Boolean {
    val links = vm.core.connections
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val asks by produceState(false, read?.id, read?.links, read?.blocks?.size, installed) {
        value = read != null && links.modelsReady && withContext(Dispatchers.IO) { links.asksAbout(read) }
    }
    return asks && read != null && read.links == null
}

/**
 * A long piece: should the app look for links and check facts in it? Search has all of it either way. [named]
 * says which piece, where that isn't on the screen already.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinksQuestion(vm: AppViewModel, read: Read, modifier: Modifier = Modifier, named: Boolean = false) {
    // Solid, since in the player it lies over the voice's dots.
    val back = MaterialTheme.colorScheme.surfaceContainerHighest.compositeOver(LocalLook.current.canvas)
    Panel(modifier.fillMaxWidth().testTag("links-question"), color = back) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconRes(R.drawable.ic_link, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    if (named) "Look for links in \u201c${read.title}\u201d?" else "Look for links in this one?",
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
            }
            Text(
                "It\u2019s long, so linking its ideas and checking its facts is slow work while your phone charges. Search covers all of it either way.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { vm.answerLinks(read.id, false) }, modifier = Modifier.testTag("links-no")) { Text("Just search") }
                FilledTonalButton(onClick = { vm.answerLinks(read.id, true) }, modifier = Modifier.testTag("links-yes")) { Text("Look for links") }
            }
        }
    }
}

/** In a long piece's menu: links and fact checks, on or off, to change the answer later. */
@Composable
fun LinksMenuItem(vm: AppViewModel, id: String, onDone: () -> Unit) {
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val links = vm.core.connections
    val read = reads.firstOrNull { it.id == id } ?: return
    val on by produceState<Boolean?>(null, id, read.links, installed) {
        value = withContext(Dispatchers.IO) { if (links.modelsReady && links.isLong(read)) read.links ?: !links.asksAbout(read) else null }
    }
    val now = on ?: return
    DropdownMenuItem(
        text = { Text("Links and fact checks") },
        trailingIcon = { if (now) Icon(Icons.Default.Check, null) },
        onClick = { onDone(); vm.answerLinks(id, !now) },
        modifier = Modifier.testTag("menu-links").semantics { role = Role.Checkbox; toggleableState = ToggleableState(now) },
    )
}
