package com.emilioeh.voicenotes.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.Listener
import com.emilioeh.voicenotes.listen.VoiceShelf
import com.emilioeh.voicenotes.listen.Voices
import kotlinx.coroutines.launch

/**
 * The rest of the maker's voices by language, each to be heard before it's added, and a way in for a voice
 * from a file. Shown in place of the list of voices, in the same sheet.
 */
@Composable
internal fun MoreVoices(listener: Listener, there: Boolean, onBack: () -> Unit) {
    val s by listener.state.collectAsStateWithLifecycle()
    val shop by listener.shelf.shop.collectAsStateWithLifecycle()
    val added by listener.shelf.added.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    /** The voice being added, and what went wrong with the last one. */
    var busy by remember { mutableStateOf<String?>(null) }
    var why by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf<Voices.Voice?>(null) }
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { listener.shelf.browse() }

    fun take(uri: Uri) {
        busy = FILE; why = null; listener.stopTrying()
        scope.launch {
            try { listener.voiceFrom(uri).let { (v, no) -> naming = v; why = no } } finally { busy = null }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::take) }
    val handed by pickedForTest.collectAsStateWithLifecycle()
    LaunchedEffect(handed) { handed?.let { pickedForTest.value = null; take(it) } }

    naming?.let { v ->
        NameVoice(listener, "Name this voice", v, "Add", onBack = { listener.stopTrying(); naming = null }) { name ->
            listener.stopTrying(); listener.keepVoice(v, name); naming = null; onBack()
        }
        return
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).testTag("more-voices")) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.testTag("more-back")) { BackButton(onBack) }
            Text("Add voices", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).semantics { heading() })
        }
        Text(
            if (there && VoiceShelf.ENGLISH_ONLY) "New English voices from the same maker show up here. Play one to hear it, then add it." else if (there) "Made for other languages, but they read English too. Play one to hear it, then add it." else "Download the reading voice first, and you can hear and add these.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        (why ?: s.error)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("voice-trouble"))
        }
        if (shop.languages.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                var at = 1 // after the row for a file
                shop.languages.forEach { (language, voices) ->
                    val target = at
                    at += voices.size + 1
                    TabPill(language, selected = list.firstVisibleItemIndex in target until at, tag = "language-$language", modifier = Modifier, side = 20.dp) {
                        scope.launch { list.scrollToItem(target) }
                    }
                }
            }
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f).testTag("more-list"), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp)) {
            item(key = FILE) {
                Surface(
                    onClick = { pick.launch(arrayOf("*/*")) }, enabled = there && busy == null, shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("voice-file"),
                ) {
                    Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (busy == FILE) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp) else IconRes(R.drawable.ic_upload, null, Modifier.size(24.dp))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (busy == FILE) "Checking the voice" else "Add one from a file", style = MaterialTheme.typography.titleMedium)
                            Text("A Phonon voice you made or saved", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            shop.languages.forEach { (language, voices) ->
                item(key = "language $language") {
                    Text(language, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp).semantics { heading() })
                }
                items(voices, key = { it.id }) { v ->
                    ShopRow(
                        v, talking = v.id == s.trying, canTalk = there, added = added.any { it.id == v.id }, busy = busy == v.id, free = busy == null,
                        onTry = { why = null; listener.tryVoice(v) },
                        onAdd = { busy = v.id; why = null; scope.launch { try { why = listener.addVoice(v) } finally { busy = null } } },
                        onRemove = { listener.removeVoice(v.id) },
                    )
                }
            }
            item(key = "note") {
                Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (shop.loading && shop.languages.isEmpty()) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                        Text("Getting the list")
                    }
                    if (!shop.loading && shop.note == null && shop.languages.isEmpty()) Text("No new voices right now. Check again another day.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    shop.note?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).testTag("list-note"))
                        TextButton(onClick = { scope.launch { listener.shelf.browse() } }, modifier = Modifier.testTag("list-again")) { Text("Try again") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShopRow(v: Voices.Voice, talking: Boolean, canTalk: Boolean, added: Boolean, busy: Boolean, free: Boolean, onTry: () -> Unit, onAdd: () -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp).testTag("shop-${v.name}"), verticalAlignment = Alignment.CenterVertically) {
        HearButton(v, talking, canTalk, onTry)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(v.name, style = MaterialTheme.typography.titleMedium)
            Text(v.line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        when {
            busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp) }
            added -> TextButton(onClick = onRemove, modifier = Modifier.heightIn(min = 48.dp).testTag("remove-${v.name}")) { Text("Remove") }
            else -> FilledTonalButton(onClick = onAdd, enabled = canTalk && free, modifier = Modifier.heightIn(min = 48.dp).testTag("add-${v.name}")) { Text("Add") }
        }
    }
}

/** Rename or remove a voice the person added. */
@Composable
internal fun AddedMenu(listener: Listener, v: Voices.Voice, onRename: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("more-${v.name}")) { Icon(Icons.Filled.MoreVert, "Rename or remove ${v.name}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Rename") }, onClick = { open = false; onRename() }, modifier = Modifier.testTag("menu-rename"))
            DropdownMenuItem(text = { Text("Remove") }, onClick = { open = false; removing = true }, modifier = Modifier.testTag("menu-remove"))
        }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove ${v.name}?") },
        text = { Text(if (v.id.startsWith("own-")) "To add it again, you’ll need its file." else "You can add it again from Add voices.") },
        confirmButton = { TextButton(onClick = { removing = false; listener.removeVoice(v.id) }, modifier = Modifier.testTag("remove-yes")) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
    )
}

/** A name for a new voice, or a new one for an added voice. In the sheet itself, so the keyboard has room. */
@Composable
internal fun NameVoice(listener: Listener, title: String, v: Voices.Voice, yes: String, onBack: () -> Unit, onName: (String) -> Unit) {
    val s by listener.state.collectAsStateWithLifecycle()
    var text by rememberSaveable(v.id) { mutableStateOf(v.name) }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HearButton(v, talking = v.id == s.trying, canTalk = true) { listener.tryVoice(v) }
            Text(v.line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(text, { text = it.take(40) }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth().testTag("voice-name"))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            FilledTonalButton(onClick = { onName(text) }, enabled = text.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp).testTag("voice-name-ok")) { Text(yes) }
        }
    }
}

private const val FILE = "file"

/** A file as if it had been picked: the phone's own picker can't be worked by the tests. */
internal val pickedForTest = kotlinx.coroutines.flow.MutableStateFlow<Uri?>(null)
