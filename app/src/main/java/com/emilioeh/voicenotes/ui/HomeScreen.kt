package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.Folder
import com.emilioeh.voicenotes.data.Library
import com.emilioeh.voicenotes.data.ListFilter
import com.emilioeh.voicenotes.data.ListItem
import com.emilioeh.voicenotes.data.ListQuery
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.SortOrder
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The home screen: folders, recordings that aren't in a folder, and a search over everything. */
@Composable
fun HomeScreen(vm: AppViewModel, host: @Composable () -> Unit, actions: AppActions) {
    RecordingListScreen(vm, folderId = null, host = host, actions = actions)
}

/** One folder's recordings, with a search over just that folder. */
@Composable
fun FolderScreen(vm: AppViewModel, folderId: String, host: @Composable () -> Unit, actions: AppActions) {
    val folders by vm.core.folders.folders.collectAsStateWithLifecycle()
    if (folders.none { it.id == folderId }) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    RecordingListScreen(vm, folderId = folderId, host = host, actions = actions)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingListScreen(vm: AppViewModel, folderId: String?, host: @Composable () -> Unit, actions: AppActions) {
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val folders by vm.core.folders.folders.collectAsStateWithLifecycle()
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val notraBusy by vm.notraBusy.collectAsStateWithLifecycle()
    val recorder by RecordingService.state.collectAsStateWithLifecycle()
    val queries by vm.queries.collectAsStateWithLifecycle()

    val key = folderId ?: "home"
    val query = queries[key] ?: ListQuery()
    val folder = folders.firstOrNull { it.id == folderId }
    val isHome = folderId == null

    val listItems by produceState<List<ListItem>?>(null, recordings, version, folders, query, folderId) {
        value = withContext(Dispatchers.Default) { Library.items(store, recordings, folders, folderId, query) }
    }

    val hasWhisper = remember(installed) { vm.core.models.installedOf(ModelKind.WHISPER).isNotEmpty() }
    val hasLlm = remember(installed) { vm.core.models.installedOf(ModelKind.LLM).isNotEmpty() }

    var menu by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var renameFolder by remember { mutableStateOf(false) }
    var deleteFolder by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }

    val focus = remember { FocusRequester() }
    val wantFocus by vm.focusSearch.collectAsStateWithLifecycle()
    LaunchedEffect(wantFocus) {
        if (wantFocus && isHome) {
            runCatching { focus.requestFocus() }
            vm.focusSearch.value = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(folder?.name ?: "Voice Notes", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (!isHome) TextButton(onClick = { vm.back() }) { Text("Back") }
                },
                actions = {
                    IconButton(onClick = { actions.onImport(folderId) }) { IconRes(R.drawable.ic_upload, "Import audio") }
                    if (isHome) {
                        IconButton(onClick = { vm.navigate(Screen.Models()) }) { IconRes(R.drawable.ic_models, "Models and settings") }
                    }
                    Box {
                        TextButton(onClick = { menu = true }) { Text("More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (isHome) {
                                DropdownMenuItem(text = { Text("New folder") }, onClick = { menu = false; newFolder = true })
                                DropdownMenuItem(text = { Text("Storage and BOYA Notra") }, onClick = { menu = false; vm.navigate(Screen.Storage) })
                                if (vm.core.settings.current.notraUri != null) {
                                    DropdownMenuItem(text = { Text("Bring in Notra recordings") }, onClick = {
                                        menu = false
                                        vm.importFromNotra(pluggedIn = false)
                                    })
                                }
                            } else {
                                DropdownMenuItem(text = { Text("Rename folder") }, onClick = { menu = false; renameFolder = true })
                                DropdownMenuItem(text = { Text("Delete folder") }, onClick = { menu = false; deleteFolder = true })
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { if (recorder.active) vm.navigate(Screen.Recorder) else actions.onRecord(folderId) },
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
            if (importing || notraBusy) item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (isHome && (!hasWhisper || !hasLlm)) {
                item(key = "setup") {
                    SetupCard(hasWhisper, hasLlm) { tab -> vm.navigate(Screen.Models(tab)) }
                }
            }
            item(key = "search") {
                SearchControls(
                    query = query,
                    placeholder = if (isHome) "Search all recordings" else "Search in ${folder?.name ?: "this folder"}",
                    focus = focus,
                    onChange = { vm.setQuery(key, it) },
                )
            }

            val showFolders = isHome && !query.narrowed
            if (showFolders && folders.isNotEmpty()) {
                item(key = "folders-head") { SectionHead("Folders", action = "New folder") { newFolder = true } }
                items(folders, key = { "f-" + it.id }) { f ->
                    FolderRow(f, count = recordings.count { it.folderId == f.id }) { vm.navigate(Screen.FolderView(f.id)) }
                }
            }

            val list = listItems
            if (list != null) {
                if (showFolders && folders.isNotEmpty() && list.isNotEmpty()) {
                    item(key = "unfiled-head") { SectionHead("Not in a folder") }
                }
                if (query.narrowed) {
                    item(key = "count") {
                        Text(
                            "${list.size} recording${if (list.size == 1) "" else "s"}" + if (isHome) " across all folders" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (list.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            narrowed = query.narrowed,
                            isHome = isHome,
                            anyRecordings = recordings.isNotEmpty(),
                            hasFolders = folders.isNotEmpty(),
                            onImport = { actions.onImport(folderId) },
                        )
                    }
                }
                items(list, key = { it.recording.id }) { item ->
                    val r = item.recording
                    val busy = current?.job?.recordingId == r.id
                    val queued = queue.any { it.recordingId == r.id }
                    RecordingRow(
                        item = item,
                        showFolder = isHome && query.narrowed,
                        badge = when {
                            busy -> current?.phase?.substringBefore(" ·") ?: "Working"
                            queued -> "Waiting"
                            item.status.outputs.contains(OutputType.SUMMARY) -> "Summarized"
                            item.status.hasTranscript -> "Transcribed"
                            else -> null
                        },
                        onClick = { vm.navigate(Screen.Detail(r.id)) },
                        onMove = { moving = r.id },
                        onDelete = { deleting = r.id },
                    )
                }
            }
        }
    }

    if (newFolder) {
        NameDialog(title = "New folder", initial = "", confirm = "Create", onDismiss = { newFolder = false }) { name ->
            newFolder = false
            vm.createFolder(name)
        }
    }
    if (renameFolder && folder != null) {
        NameDialog(title = "Rename folder", initial = folder.name, confirm = "Save", onDismiss = { renameFolder = false }) { name ->
            renameFolder = false
            vm.renameFolder(folder.id, name)
        }
    }
    if (deleteFolder && folder != null) {
        AlertDialog(
            onDismissRequest = { deleteFolder = false },
            title = { Text("Delete the folder ${folder.name}?") },
            text = { Text("The recordings in it stay. They move to the home screen, out of any folder.") },
            confirmButton = { TextButton(onClick = { deleteFolder = false; vm.deleteFolder(folder.id) }) { Text("Delete folder") } },
            dismissButton = { TextButton(onClick = { deleteFolder = false }) { Text("Cancel") } },
        )
    }
    moving?.let { id ->
        MoveToFolderDialog(
            vm = vm,
            currentFolderId = recordings.firstOrNull { it.id == id }?.folderId,
            onDismiss = { moving = null },
        ) { target ->
            moving = null
            vm.moveToFolder(id, target)
        }
    }
    deleting?.let { id ->
        val title = recordings.firstOrNull { it.id == id }?.title ?: "this recording"
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete $title?") },
            text = { Text("The audio, transcript and summaries will be removed. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = null; vm.deleteRecording(id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SearchControls(query: ListQuery, placeholder: String, focus: FocusRequester, onChange: (ListQuery) -> Unit) {
    val focusManager = LocalFocusManager.current
    var sortOpen by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = query.text,
            onValueChange = { onChange(query.copy(text = it)) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            singleLine = true,
            placeholder = { Text(placeholder) },
            leadingIcon = { IconRes(R.drawable.ic_search, null) },
            trailingIcon = {
                if (query.text.isNotEmpty()) TextButton(onClick = { onChange(query.copy(text = "")) }) { Text("Clear") }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                OutlinedButton(onClick = { sortOpen = true }) { Text(query.sort.label) }
                DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                    SortOrder.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text((if (s == query.sort) "✓ " else "") + s.label) },
                            onClick = { sortOpen = false; onChange(query.copy(sort = s)) },
                        )
                    }
                }
            }
            ListFilter.entries.forEach { f ->
                val on = f in query.filters
                FilterChip(
                    selected = on,
                    onClick = {
                        var next = if (on) query.filters - f else query.filters + f
                        // Opposites can't both be on.
                        if (!on) next = next - opposite(f)
                        onChange(query.copy(filters = next))
                    },
                    label = { Text(f.label) },
                )
            }
        }
    }
}

private fun opposite(f: ListFilter): Set<ListFilter> = when (f) {
    ListFilter.TRANSCRIBED -> setOf(ListFilter.NOT_TRANSCRIBED)
    ListFilter.SUMMARIZED -> setOf(ListFilter.NOT_TRANSCRIBED)
    ListFilter.NOT_TRANSCRIBED -> setOf(ListFilter.TRANSCRIBED, ListFilter.SUMMARIZED)
    ListFilter.RECORDED -> setOf(ListFilter.IMPORTED)
    ListFilter.IMPORTED -> setOf(ListFilter.RECORDED)
}

@Composable
private fun SectionHead(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun FolderRow(f: Folder, count: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconRes(R.drawable.ic_folder, null)
            Spacer(Modifier.width(16.dp))
            Text(f.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable
private fun EmptyState(narrowed: Boolean, isHome: Boolean, anyRecordings: Boolean, hasFolders: Boolean, onImport: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            narrowed -> Text("Nothing matches", style = MaterialTheme.typography.titleMedium)
            !isHome -> {
                Text("This folder is empty", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Record or import here, or hold a recording elsewhere and pick Move to folder.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            anyRecordings && hasFolders -> Text(
                "Every recording is in a folder.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordingRow(
    item: ListItem,
    showFolder: Boolean,
    badge: String?,
    onClick: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    val r = item.recording
    var menu by remember { mutableStateOf(false) }
    Box {
        Card(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu = true })) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconRes(if (r.source == "recorded") R.drawable.ic_mic else R.drawable.ic_upload, null)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(formatDate(r.createdAt))
                            if (r.durationMs > 0) append(" · ").append(formatDuration(r.durationMs))
                            if (showFolder && item.folderName != null) append(" · ").append(item.folderName)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    item.snippet?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (badge != null) {
                    Box(Modifier.padding(start = 8.dp)) {
                        Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; onMove() })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
        }
    }
}

/** A dialog with one text box, for naming a folder. */
@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text("Folder name") })
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Pick a folder for a recording, or take it out of any folder, or make a new folder. */
@Composable
fun MoveToFolderDialog(vm: AppViewModel, currentFolderId: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val folders by vm.core.folders.folders.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        NameDialog(title = "New folder", initial = "", confirm = "Create and move", onDismiss = { creating = false }) { name ->
            creating = false
            onPick(vm.createFolder(name))
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to folder") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                folders.forEach { f ->
                    TextButton(onClick = { onPick(f.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (f.id == currentFolderId) "✓ " else "") + f.name, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (currentFolderId != null) {
                    TextButton(onClick = { onPick(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Take out of the folder", modifier = Modifier.fillMaxWidth())
                    }
                }
                TextButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("New folder…", modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
