package com.emilioeh.voicenotes.ui

import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Home
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FabPosition
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.emilioeh.voicenotes.data.Loop
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.Person
import androidx.compose.material3.FilterChip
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
    val toListen by vm.core.reads.reads.collectAsStateWithLifecycle()
    val fetching by vm.fetching.collectAsStateWithLifecycle()

    val ideas by vm.core.folderIdeas.ideas.collectAsStateWithLifecycle()
    val newFolders by vm.core.folderIdeas.newFolders.collectAsStateWithLifecycle()
    var folderIdeas by remember { mutableStateOf(false) }
    // The folder an item on Home seems to belong in, by its full path; only on Home and not while searching.
    val ideaName: (String) -> String? = { k ->
        ideas[k]?.takeIf { folderId == null }?.folderId?.let { fid -> folders.firstOrNull { it.id == fid }?.let { vm.core.folders.path(fid).joinToString(" › ") { f -> f.name } } }
    }

    val key = folderId ?: "home"
    val query = queries[key] ?: ListQuery()
    val folder = folders.firstOrNull { it.id == folderId }
    val isHome = folderId == null
    // New folder ideas show behind a dot on New folder, on Home only.
    val ideasDot = isHome && newFolders.isNotEmpty()

    val listItems by produceState<List<ListItem>?>(null, recordings, version, folders, query, folderId) {
        value = withContext(Dispatchers.Default) { Library.items(store, recordings, folders, folderId, query) }
    }
    // Who talks in each note, for the names on each row.
    val people by produceState<Map<String, List<Person>>>(emptyMap(), listItems, version) {
        val list = listItems ?: return@produceState
        value = withContext(Dispatchers.Default) { list.associate { it.recording.id to NoteItems.people(store, it.recording.id) } }
    }
    // What's still owed across every note.
    val openLoops by produceState<List<Loop>>(emptyList(), recordings, version) {
        value = withContext(Dispatchers.Default) { NoteItems.loops(store).filter { it.doneAt == null } }
    }

    val hasWhisper = remember(installed) { vm.core.models.installedOf(ModelKind.WHISPER).isNotEmpty() }
    val hasLlm = remember(installed) { vm.core.models.installedOf(ModelKind.LLM).isNotEmpty() }

    var menu by remember { mutableStateOf(false) }
    var pasteLink by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var renameFolder by remember { mutableStateOf(false) }
    var deleteFolder by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<String?>(null) }
    var movingRead by remember { mutableStateOf<String?>(null) }
    var deletingRead by remember { mutableStateOf<String?>(null) }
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
                colors = barColors(),
                title = {
                    Text(
                        folder?.name ?: "Vox Motif",
                        style = if (isHome) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (!isHome) BackButton { vm.back() }
                },
                actions = {
                    // The + for bringing things in to listen to: bigger and filled, so it stands out from the menu.
                    TopAddButton(
                        listOf(
                            AddChoice("Paste link", R.drawable.ic_link, "add-link") { pasteLink = true },
                            AddChoice("Paste text", R.drawable.ic_paste, "add-text") { pasteText = true },
                            AddChoice("Upload file", R.drawable.ic_upload, "add-file") { actions.onImport(folderId) },
                        ),
                    )
                    Box {
                        OverflowButton { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(if (isHome) "New folder" else "New folder inside") }, onClick = { menu = false; newFolder = true })
                            if (isHome) {
                                if (vm.core.settings.current.notraUri != null) {
                                    DropdownMenuItem(text = { Text("Bring in Notra recordings") }, onClick = {
                                        menu = false
                                        vm.importFromNotra(pluggedIn = false)
                                    })
                                }
                                DropdownMenuItem(
                                    text = { Text("Search everything (test)") },
                                    onClick = { menu = false; vm.navigate(Screen.SearchTest) },
                                    modifier = Modifier.testTag("menuSearchTest"),
                                )
                                // Storage and BOYA Notra live in Settings, so there's one way in to each.
                                DropdownMenuItem(text = { Text("Models and settings") }, onClick = { menu = false; vm.navigate(Screen.Models()) })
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
            // One floating button: Record. While a recording runs, it shows the time and opens the recorder.
            RecordPill(
                recording = recorder.active,
                elapsedMs = recorder.elapsedMs,
                onClick = { if (recorder.active) vm.navigate(Screen.Recorder) else actions.onRecord(folderId) },
            )
        },
        floatingActionButtonPosition = FabPosition.Center,
        snackbarHost = host,
    ) { pad ->
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
        val side = readableSide(maxWidth)
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("home-list"),
            contentPadding = PaddingValues(side, 8.dp, side, 128.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (importing || notraBusy || fetching) item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (isHome && (!hasWhisper || !hasLlm)) {
                item(key = "setup") {
                    SetupCard(hasWhisper, hasLlm) { tab -> vm.navigate(Screen.Models(tab)) }
                }
            }
            item(key = "crumb") {
                FolderCrumb(
                    path = remember(folders, folderId) { vm.core.folders.path(folderId) },
                    onOpen = { vm.openFolder(it) },
                    onNewFolder = { if (ideasDot) folderIdeas = true else newFolder = true },
                    dot = ideasDot,
                )
            }
            item(key = "search") {
                SearchControls(
                    query = query,
                    placeholder = if (isHome) "Search everything" else "Search in ${folder?.name ?: "this folder"}",
                    focus = focus,
                    onChange = { vm.setQuery(key, it) },
                )
            }

            if (isHome && !query.narrowed && openLoops.isNotEmpty()) {
                item(key = "loops") {
                    OpenLoopsCard(
                        loops = openLoops,
                        onOpenAll = { vm.navigate(Screen.Loops) },
                        onOpenNote = { vm.navigate(Screen.Detail(it)) },
                        onTick = { l -> store.setTick(l.recording.id, l.item.key, true) },
                    )
                }
            }

            val showFolders = !query.narrowed
            val ids = folders.map { it.id }.toSet()
            // The folders at this level: on home, those not inside another; in a folder, the ones inside it.
            val here = folders.filter { if (isHome) it.parentId == null || it.parentId !in ids else it.parentId == folderId }
            if (showFolders && here.isNotEmpty()) {
                item(key = "folders-head") {
                    SectionHead(if (isHome) "Folders" else "Folders inside", action = "New folder", dot = ideasDot) {
                        if (ideasDot) folderIdeas = true else newFolder = true
                    }
                }
                items(here, key = { "f-" + it.id }) { f ->
                    val count = recordings.count { it.folderId == f.id } + toListen.count { it.folderId == f.id } + folders.count { it.parentId == f.id }
                    FolderRow(f, count = count) { vm.openFolder(f.id) }
                }
            }

            val list = listItems
            val reads = Library.reads(toListen, folders, folderId, query)
            if (list != null) {
                // Recordings and things to listen to share one list, in the chosen order.
                val mixed: List<Any> = (list + reads).let { all ->
                    fun made(x: Any) = if (x is ListItem) x.recording.createdAt else (x as com.emilioeh.voicenotes.listen.Read).createdAt
                    fun length(x: Any) = if (x is ListItem) x.recording.durationMs else (x as com.emilioeh.voicenotes.listen.Read).words * 400L
                    fun name(x: Any) = (if (x is ListItem) x.recording.title else (x as com.emilioeh.voicenotes.listen.Read).title).lowercase()
                    when (query.sort) {
                        SortOrder.NEWEST -> all.sortedByDescending { made(it) }
                        SortOrder.OLDEST -> all.sortedBy { made(it) }
                        SortOrder.LONGEST -> all.sortedByDescending { length(it) }
                        SortOrder.SHORTEST -> all.sortedBy { length(it) }
                        SortOrder.NAME -> all.sortedBy { name(it) }
                    }
                }
                if (showFolders && here.isNotEmpty() && mixed.isNotEmpty()) {
                    // On Home, when two or more items have a folder idea, one tap files them all (with Undo).
                    val ideasHere = if (isHome) mixed.count { ideaName(if (it is ListItem) "rec:" + it.recording.id else "read:" + (it as com.emilioeh.voicenotes.listen.Read).id) != null } else 0
                    item(key = "unfiled-head") {
                        if (ideasHere >= 2) SectionHead("Not in a folder", action = "Move all $ideasHere") { vm.acceptAllIdeas() }
                        else SectionHead(if (isHome) "Not in a folder" else "In ${folder?.name ?: "this folder"}")
                    }
                }
                if (query.narrowed) {
                    item(key = "count") {
                        Text(
                            "${mixed.size} item${if (mixed.size == 1) "" else "s"}" + if (isHome && reads.isEmpty() && list.isNotEmpty()) " across all folders" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (mixed.isEmpty()) {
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
                val byDay = !query.narrowed && (query.sort == SortOrder.NEWEST || query.sort == SortOrder.OLDEST)
                var lastDay: String? = null
                mixed.forEach { any ->
                    val made = if (any is ListItem) any.recording.createdAt else (any as com.emilioeh.voicenotes.listen.Read).createdAt
                    val rowKey = if (any is ListItem) any.recording.id else "r-" + (any as com.emilioeh.voicenotes.listen.Read).id
                    if (byDay) {
                        val day = dayLabel(made)
                        if (day != lastDay) {
                            lastDay = day
                            item(key = "day-$day-$rowKey") { DayHead(day) }
                        }
                    }
                    if (any is com.emilioeh.voicenotes.listen.Read) {
                        item(key = rowKey) {
                            ReadRow(
                                any,
                                showFolder = query.narrowed && isHome,
                                folderName = folders.firstOrNull { it.id == any.folderId }?.name,
                                onClick = { vm.navigate(Screen.Focus(any.id)) },
                                onMove = { movingRead = any.id },
                                onDelete = { deletingRead = any.id },
                                idea = ideaName("read:" + any.id),
                                onIdeaMove = { vm.acceptIdea("read:" + any.id) },
                                onIdeaNo = { vm.declineIdea("read:" + any.id) },
                            )
                        }
                        return@forEach
                    }
                    val entry = any as ListItem
                    item(key = entry.recording.id) {
                    val item = entry
                    val r = item.recording
                    val busy = current?.job?.recordingId == r.id
                    val queued = queue.any { it.recordingId == r.id }
                    RecordingRow(
                        item = item,
                        showFolder = isHome && query.narrowed,
                        badge = when {
                            busy -> current?.phase?.substringBefore(" ·") ?: "Working"
                            queued -> "Waiting"
                            item.status.hasTranscript -> null
                            else -> "No transcript yet"
                        },
                        people = people[r.id].orEmpty(),
                        onClick = { vm.navigate(Screen.Detail(r.id)) },
                        onMove = { moving = r.id },
                        onDelete = { deleting = r.id },
                        idea = ideaName("rec:" + r.id),
                        onIdeaMove = { vm.acceptIdea("rec:" + r.id) },
                        onIdeaNo = { vm.declineIdea("rec:" + r.id) },
                    )
                    }
                }
            }
        }
        }
    }

    if (pasteLink) {
        PasteLinkDialog(onDismiss = { pasteLink = false }) { link -> pasteLink = false; vm.importLink(link, folderId) }
    }
    if (pasteText) {
        PasteTextDialog(onDismiss = { pasteText = false }) { text, title -> pasteText = false; vm.importText(text, title, folderId) }
    }
    if (folderIdeas) {
        NewFolderIdeasSheet(
            vm, newFolders, onDismiss = { folderIdeas = false },
            onEmptyFolder = { folderIdeas = false; newFolder = true },
        )
    }
    if (newFolder) {
        NameDialog(title = "New folder", initial = "", confirm = "Create", onDismiss = { newFolder = false }) { name ->
            newFolder = false
            vm.createFolder(name, folderId)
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
            text = {
                val up = vm.core.folders.get(folder.parentId)?.name
                Text("Nothing in it is deleted. Its recordings, things to listen to and folders move up to ${up ?: "Home"}.")
            },
            confirmButton = { TextButton(onClick = { deleteFolder = false; vm.deleteFolder(folder.id) }) { Text("Delete folder") } },
            dismissButton = { TextButton(onClick = { deleteFolder = false }) { Text("Cancel") } },
        )
    }
    moving?.let { id ->
        MoveToFolderDialog(
            vm = vm,
            currentFolderId = recordings.firstOrNull { it.id == id }?.folderId,
            onDismiss = { moving = null },
            itemKey = "rec:$id",
        ) { target ->
            moving = null
            vm.moveToFolder(id, target)
        }
    }
    movingRead?.let { id ->
        MoveToFolderDialog(
            vm = vm,
            currentFolderId = toListen.firstOrNull { it.id == id }?.folderId,
            onDismiss = { movingRead = null },
            itemKey = "read:$id",
        ) { target ->
            movingRead = null
            vm.moveReadToFolder(id, target)
        }
    }
    deletingRead?.let { id ->
        val r = toListen.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { deletingRead = null },
            title = { Text("Delete ${r?.title ?: "this"}?") },
            text = { Text("It goes from your list, with its moments. The original page or file isn't touched. Voice notes you recorded stay.") },
            confirmButton = { TextButton(onClick = { deletingRead = null; vm.deleteRead(id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletingRead = null }) { Text("Cancel") } },
        )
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
            shape = CircleShape,
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                unfocusedBorderColor = Color.Transparent,
            ),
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
                FilterChip(selected = false, onClick = { sortOpen = true }, label = { Text(query.sort.label + "  ▾") })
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
    ListFilter.RECORDINGS -> setOf(ListFilter.LISTENING, ListFilter.NOT_FINISHED)
    ListFilter.LISTENING, ListFilter.NOT_FINISHED -> Library.recordingOnly
    ListFilter.TRANSCRIBED -> setOf(ListFilter.NOT_TRANSCRIBED, ListFilter.LISTENING, ListFilter.NOT_FINISHED)
    ListFilter.SUMMARIZED -> setOf(ListFilter.NOT_TRANSCRIBED, ListFilter.LISTENING, ListFilter.NOT_FINISHED)
    ListFilter.NOT_TRANSCRIBED -> setOf(ListFilter.TRANSCRIBED, ListFilter.SUMMARIZED, ListFilter.LISTENING, ListFilter.NOT_FINISHED)
    ListFilter.RECORDED -> setOf(ListFilter.IMPORTED, ListFilter.LISTENING, ListFilter.NOT_FINISHED)
    ListFilter.IMPORTED -> setOf(ListFilter.RECORDED, ListFilter.LISTENING, ListFilter.NOT_FINISHED)
}

@Composable
private fun SectionHead(text: String, action: String? = null, dot: Boolean = false, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) {
            Text(action)
            if (dot) { Spacer(Modifier.width(6.dp)); IdeaDot() }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ReadRow(
    r: com.emilioeh.voicenotes.listen.Read,
    showFolder: Boolean,
    folderName: String?,
    onClick: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    idea: String? = null,
    onIdeaMove: () -> Unit = {},
    onIdeaNo: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Card(
            modifier = Modifier.fillMaxWidth().clip(CardDefaults.shape)
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }).testTag("read-row"),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconRes(R.drawable.ic_headphones, null)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val left = if (r.sentences > 0 && r.position > 0) " · ${(100 * r.position / r.sentences).coerceIn(1, 99)}% heard" else ""
                    Text(
                        listOfNotNull(folderName?.takeIf { showFolder }, r.site, "${r.minutes} min").filter { it.isNotBlank() }.joinToString(" · ") + left,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (idea != null) FolderIdeaChip(idea, onIdeaMove, onIdeaNo)
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; onMove() })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
        }
    }
}

/**
 * Where you are, from Home down to this folder, each step tappable, and a button for a new folder
 * here. On home it's the Home step alone.
 */
@Composable
private fun FolderCrumb(path: List<Folder>, onOpen: (String?) -> Unit, onNewFolder: () -> Unit, dot: Boolean = false) {
    val look = LocalLook.current
    val scroll = rememberScrollState()
    LaunchedEffect(path.size) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().testTag("crumb"), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(scroll),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val steps = listOf<Folder?>(null) + path
            steps.forEachIndexed { i, f ->
                val last = i == steps.lastIndex
                if (i > 0) Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 2.dp))
                Surface(
                    onClick = { if (!last) onOpen(f?.id) },
                    shape = CircleShape,
                    color = if (last) look.action.copy(alpha = 0.16f) else Color.Transparent,
                    modifier = Modifier.testTag(if (f == null) "crumb-home" else "crumb-" + f.name),
                ) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (f == null) {
                            Icon(androidx.compose.material.icons.Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            f?.name ?: "Home",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (last) androidx.compose.ui.text.font.FontWeight.Bold else null,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        TextButton(onClick = onNewFolder, modifier = Modifier.testTag("new-folder")) {
            // A dot on the folder icon when the app has folder ideas.
            Box {
                IconRes(R.drawable.ic_folder, null, Modifier.size(18.dp))
                if (dot) IdeaDot(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp))
            }
            Spacer(Modifier.width(6.dp))
            Text("New folder")
        }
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
                    "Tap Record, import a file, or share audio to Vox Motif from another app such as your BOYA recorder's app.",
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
    people: List<Person>,
    onClick: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    idea: String? = null,
    onIdeaMove: () -> Unit = {},
    onIdeaNo: () -> Unit = {},
) {
    val r = item.recording
    var menu by remember { mutableStateOf(false) }
    val kind = NoteKind.of(people.size, imported = r.source != "recorded")
    val glyphColor = if (people.isNotEmpty()) speakerColor(people.first().speaker) else speakerColor(0)
    Box {
        Panel(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).combinedClickable(onClick = onClick, onLongClick = { menu = true })) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                NoteGlyph(kind, glyphColor, 40.dp, Modifier.padding(top = 2.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(r.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(timeOf(r.createdAt))
                            if (r.durationMs > 0) append(" · ").append(formatDuration(r.durationMs))
                            if (showFolder && item.folderName != null) append(" · ").append(item.folderName)
                            if (badge != null) append(" · ").append(badge)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (people.isNotEmpty()) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            people.take(4).forEach { p -> PersonChip(p.name, speakerColor(p.speaker), small = true) }
                            if (people.size > 4) FactChip("+${people.size - 4}")
                        }
                    }
                    item.snippet?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (idea != null) FolderIdeaChip(idea, onIdeaMove, onIdeaNo)
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; onMove() })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
        }
    }
}

@Composable
private fun DayHead(day: String) {
    Text(
        day,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp, start = 4.dp),
    )
}

/** "Today", "Yesterday", "Thursday, Dec 10" or "Dec 10, 2025". */
fun dayLabel(ms: Long): String {
    val cal = java.util.Calendar.getInstance()
    fun dayNum(c: java.util.Calendar) = c.get(java.util.Calendar.YEAR) * 1000 + c.get(java.util.Calendar.DAY_OF_YEAR)
    val today = dayNum(cal)
    val thisYear = cal.get(java.util.Calendar.YEAR)
    cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
    val yesterday = dayNum(cal)
    val c = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    return when (dayNum(c)) {
        today -> "Today"
        yesterday -> "Yesterday"
        else -> {
            val pattern = if (c.get(java.util.Calendar.YEAR) == thisYear) "EEEE, MMM d" else "MMM d, yyyy"
            java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(ms))
        }
    }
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
                        Text("Home", modifier = Modifier.fillMaxWidth())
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
