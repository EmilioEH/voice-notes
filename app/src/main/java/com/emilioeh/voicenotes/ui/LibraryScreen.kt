package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.Entry
import com.emilioeh.voicenotes.data.Folder
import com.emilioeh.voicenotes.data.Library
import com.emilioeh.voicenotes.data.ListFilter
import com.emilioeh.voicenotes.data.ListQuery
import com.emilioeh.voicenotes.data.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the lists on these pages are made from, kept up to date while the page shows. */
private class ListData(
    val folders: List<Folder>,
    /** Null while the list is being put together. */
    val entries: List<Entry>?,
    val looks: Map<String, FolderLook>,
    /** How many things sit in each folder, and how many folders. */
    val items: Map<String, Int>,
    val inside: Map<String, Int>,
    val unfiled: Int,
    val today: java.time.LocalDate,
    val badge: (Entry) -> String?,
)

@Composable
private fun listData(vm: AppViewModel, folderId: String?, query: ListQuery, page: String): ListData {
    val store = vm.core.store
    val recordings by store.recordings.collectAsStateWithLifecycle()
    val version by store.version.collectAsStateWithLifecycle()
    val folders by vm.core.folders.folders.collectAsStateWithLifecycle()
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val current by vm.core.jobs.current.collectAsStateWithLifecycle()
    val queue by vm.core.jobs.queue.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // What the page showed last only fits if it was for the same search and filters.
    remember { if (vm.kept["query:$page"] != query) vm.kept.remove("entries:$page") }
    val entries by produceKept<List<Entry>?>(vm, "entries:$page", null, recordings, version, folders, reads, query, folderId) {
        vm.kept["query:$page"] = query
        withContext(Dispatchers.Default) { Library.entries(store, recordings, reads, folders, folderId, query) }
    }
    val looks = remember(folders) { FolderLooks.of(context, folders.sortedBy { it.createdAt }.map { it.id }) }
    val homes = remember(recordings, reads) { recordings.map { it.folderId } + reads.map { it.folderId } }
    val items = remember(homes) { homes.filterNotNull().groupingBy { it }.eachCount() }
    val inside = remember(folders) { folders.mapNotNull { it.parentId }.groupingBy { it }.eachCount() }
    val unfiled = remember(homes, folders) { val ids = folders.map { it.id }.toSet(); homes.count { it == null || it !in ids } }
    return ListData(folders, entries, looks, items, inside, unfiled, rememberToday(version)) { e ->
        if (e !is Entry.Rec) null
        else if (current?.job?.recordingId == e.id) current?.phase?.substringBefore(" ·")?.lowercase() ?: "working"
        else if (queue.any { it.recordingId == e.id }) "waiting"
        else if (!e.item.status.hasTranscript) "no transcript yet"
        else null
    }
}

/** Everything: the folders as tiles, then every recording and piece to listen to. */
@Composable
fun LibraryScreen(vm: AppViewModel, actions: AppActions) {
    val key = "library"
    val queries by vm.queries.collectAsStateWithLifecycle()
    val query = queries[key] ?: ListQuery()
    val d = listData(vm, null, query, key)
    val ideas by vm.core.folderIdeas.ideas.collectAsStateWithLifecycle()
    val newFolders by vm.core.folderIdeas.newFolders.collectAsStateWithLifecycle()
    val menus = rememberItemMenus(vm)
    var ideaSheet by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var allFolders by rememberSaveable { mutableStateOf(false) }
    val two = LocalFrame.current.two
    val ids = remember(d.folders) { d.folders.map { it.id }.toSet() }
    val here = d.folders.filter { it.parentId == null || it.parentId !in ids }

    HomePage(
        "library-list",
        top = { PageTop("Library") { HomeTools(vm, actions) } },
        topScrolls = true,
        left = {
            // Folded, the first few folders, so the list below is near; unfolded there's room for all.
            val short = !two && !allFolders && here.size > 4
            item(key = "folders-head") {
                HomeHead("Folders", action = if (!two && here.size > 4) (if (allFolders) "Show fewer" else "See all ${here.size}") else null, actionTag = "folders-all") { allFolders = !allFolders }
            }
            folderTiles(if (short) here.take(3) else here, d, vm) {
                NewFolderTile(ideas = newFolders.size) { if (newFolders.isNotEmpty()) ideaSheet = true else newFolder = true }
            }
        },
        right = {
            item(key = "chips") { Chips(query, d.unfiled) { vm.setQuery(key, it) } }
            // With two or more folder ideas, one tap files them all (with Undo).
            val ideaCount = ideas.size
            item(key = "sort") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SortButton(query) { vm.setQuery(key, it) }
                    Spacer(Modifier.weight(1f))
                    if (ideaCount >= 2) LinkText("Move all $ideaCount", "move-all", { vm.acceptAllIdeas() })
                }
            }
            entryList(vm, d, query, menus, where = true, idea = { ideaFor(vm, d, ideas, it) }) {
                if (query.narrowed) Empty("Nothing here", if (query.unfiled && query.filters.isEmpty()) "Everything is in a folder." else null)
                else Empty(
                    "No recordings yet", "Tap the round button to record, import a file, or share audio to Vox Motif from another app such as your BOYA recorder's app.",
                    "Import audio",
                ) { actions.onImport(null) }
            }
        },
    )

    if (ideaSheet) NewFolderIdeasSheet(vm, newFolders, onDismiss = { ideaSheet = false }, onEmptyFolder = { ideaSheet = false; newFolder = true })
    if (newFolder) NameDialog(title = "New folder", initial = "", confirm = "Create", onDismiss = { newFolder = false }) { name ->
        newFolder = false
        vm.createFolder(name)
    }
}

/** The folder an item with no folder seems to belong in, by its full path. */
private fun ideaFor(vm: AppViewModel, d: ListData, ideas: Map<String, com.emilioeh.voicenotes.data.FolderIdea>, e: Entry): String? {
    val to = ideas[e.key]?.folderId ?: return null
    if (e.folderId != null && d.folders.any { it.id == e.folderId }) return null
    if (d.folders.none { it.id == to }) return null
    return vm.core.folders.path(to).joinToString(" › ") { it.name }
}

/** One folder: the folders inside it, then what's in it. */
@Composable
fun FolderScreen(vm: AppViewModel, folderId: String, actions: AppActions) {
    val queries by vm.queries.collectAsStateWithLifecycle()
    val query = queries[folderId] ?: ListQuery()
    val d = listData(vm, folderId, query, folderId)
    val folder = d.folders.firstOrNull { it.id == folderId }
    if (folder == null) {
        LaunchedEffect(Unit) { vm.leave { it == Screen.FolderView(folderId) } }
        return
    }
    val menus = rememberItemMenus(vm)
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val inside = d.folders.filter { it.parentId == folderId }
    val list: LazyListScope.() -> Unit = {
        item(key = "sort") { SortButton(query) { vm.setQuery(folderId, it) } }
        entryList(vm, d, query, menus, where = false) {
            if (query.narrowed) Empty("Nothing here")
            else Empty("This folder is empty", "Record or import here, or hold something elsewhere and pick Move to folder.")
        }
    }
    val tiles: LazyListScope.() -> Unit = {
        if (inside.isNotEmpty()) {
            item(key = "folders-head") { HomeHead("Folders inside") }
            folderTiles(inside, d, vm)
        }
    }
    HomePage(
        "folder-list",
        top = {
            PageTop(folder.name, onBack = { vm.back() }) {
                HomeTools(vm, actions, folderId) { close ->
                    DropdownMenuItem(text = { Text("Rename folder") }, onClick = { close(); rename = true })
                    DropdownMenuItem(text = { Text("Delete folder") }, onClick = { close(); delete = true })
                }
            }
        },
        left = if (inside.isEmpty()) list else tiles,
        right = if (inside.isEmpty()) null else list,
    )
    if (rename) NameDialog(title = "Rename folder", initial = folder.name, confirm = "Save", onDismiss = { rename = false }) { name ->
        rename = false
        vm.renameFolder(folder.id, name)
    }
    if (delete) AlertDialog(
        onDismissRequest = { delete = false },
        title = { Text("Delete the folder ${folder.name}?") },
        text = {
            val up = vm.core.folders.get(folder.parentId)?.name
            Text("Nothing in it is deleted. Its recordings, things to listen to and folders " + if (up != null) "move up to $up." else "stay in your Library, without this folder.")
        },
        confirmButton = { TextButton(onClick = { delete = false; vm.deleteFolder(folder.id) }) { Text("Delete folder") } },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("Cancel") } },
    )
}

/** Search by words in titles, transcripts, notes and pieces: everything, or one folder. */
@Composable
fun SearchScreen(vm: AppViewModel, folderId: String?) {
    val key = vm.searchKey(folderId)
    val queries by vm.queries.collectAsStateWithLifecycle()
    val query = queries[key] ?: ListQuery()
    val d = listData(vm, folderId, query, key)
    val menus = rememberItemMenus(vm)
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // The keyboard comes up on a fresh search, not when coming back to its results.
    LaunchedEffect(Unit) { if (query.text.isEmpty()) runCatching { focus.requestFocus() } }
    val name = d.folders.firstOrNull { it.id == folderId }?.name
    HomePage(
        "search-list",
        top = {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.offset(x = (-10).dp)) { BackButton { vm.back() } }
                OutlinedTextField(
                    value = query.text,
                    onValueChange = { vm.setQuery(key, query.copy(text = it)) },
                    modifier = Modifier.weight(1f).focusRequester(focus).testTag("search-field"),
                    singleLine = true,
                    placeholder = { Text(if (folderId == null) "Search everything" else "Search in ${name ?: "this folder"}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = CircleShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                    trailingIcon = { if (query.text.isNotEmpty()) TextButton(onClick = { vm.setQuery(key, query.copy(text = "")) }) { Text("Clear") } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                )
            }
        },
        left = {
            item(key = "sort") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SortButton(query) { vm.setQuery(key, it) }
                    Spacer(Modifier.weight(1f))
                    if (query.narrowed) d.entries?.let {
                        Text(
                            if (it.size == 1) "1 item" else "${it.size} items",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                }
            }
            entryList(vm, d, query, menus, where = folderId == null) { Empty("Nothing matches") }
        },
    )
}

// ------------------------------------------------------------------ the list

private fun LazyListScope.entryList(
    vm: AppViewModel,
    d: ListData,
    query: ListQuery,
    menus: ItemMenus,
    where: Boolean,
    idea: (Entry) -> String? = { null },
    empty: @Composable () -> Unit,
) {
    val list = d.entries ?: return
    if (list.isEmpty()) item(key = "empty") { empty() }
    val byDay = query.text.isBlank() && (query.sort == SortOrder.NEWEST || query.sort == SortOrder.OLDEST)
    var lastDay: String? = null
    list.forEach { e ->
        val day = dayLabel(e.createdAt, d.today)
        if (byDay && day != lastDay) {
            lastDay = day
            item(key = "day-$day") { HomeHead(day, size = 19) }
        }
        item(key = e.key) {
            EntryRow(
                vm, e, menus,
                folderName = if (where) d.folders.firstOrNull { it.id == e.folderId }?.name else null,
                day = day.takeIf { !byDay && it != "Today" },
                badge = d.badge(e),
                idea = idea(e),
            )
        }
    }
}

@Composable
private fun Empty(title: String, text: String? = null, button: String? = null, onButton: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(top = 28.dp, start = 12.dp, end = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (button != null) OutlinedButton(onClick = onButton) { Text(button) }
    }
}

/** All, Not in a folder, Recordings and Listening: one at a time. */
@Composable
private fun Chips(query: ListQuery, unfiled: Int, onChange: (ListQuery) -> Unit) {
    val kinds = setOf(ListFilter.RECORDINGS, ListFilter.LISTENING)
    val rest = query.filters - kinds
    val all = !query.unfiled && query.filters.none { it in kinds }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("All", all, "chip-all") { onChange(query.copy(filters = rest, unfiled = false)) }
        Chip("Not in a folder" + if (unfiled > 0) " $unfiled" else "", query.unfiled, "chip-unfiled") { onChange(query.copy(filters = rest, unfiled = true)) }
        Chip("Recordings", ListFilter.RECORDINGS in query.filters, "chip-recordings") {
            onChange(query.copy(filters = rest - ListFilter.NOT_FINISHED + ListFilter.RECORDINGS, unfiled = false))
        }
        Chip("Listening", ListFilter.LISTENING in query.filters, "chip-listening") {
            onChange(query.copy(filters = rest - Library.recordingOnly + ListFilter.LISTENING, unfiled = false))
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, tag: String, onClick: () -> Unit) {
    val ink = homeInk
    Box(
        Modifier.heightIn(min = 40.dp).clip(CircleShape)
            .then(if (on) Modifier.background(ink.selected) else Modifier.drawBehind {
                val w = 1.5.dp.toPx()
                drawRoundRect(ink.hair, androidx.compose.ui.geometry.Offset(w / 2, w / 2), androidx.compose.ui.geometry.Size(size.width - w, size.height - w), CornerRadius(size.height / 2), style = Stroke(w))
            })
            .clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.testTag(tag)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) ink.onSelected else MaterialTheme.colorScheme.onSurface, maxLines = 1) }
}

/** The order of the list, and the finer filters: Not finished, Transcribed, Imported and the rest. */
@Composable
private fun SortButton(query: ListQuery, onChange: (ListQuery) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val finer = ListFilter.entries - setOf(ListFilter.RECORDINGS, ListFilter.LISTENING)
    val on = finer.filter { it in query.filters }
    Box {
        LinkText((listOf(query.sort.label) + on.map { it.label.lowercase() }).joinToString(", "), "sort", { open = true }, icon = R.drawable.ic_tune)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortOrder.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text((if (s == query.sort) "✓ " else "") + s.label) },
                    onClick = { open = false; onChange(query.copy(sort = s)) },
                )
            }
            HorizontalDivider(color = homeInk.hair)
            finer.forEach { f ->
                DropdownMenuItem(
                    text = { Text((if (f in query.filters) "✓ " else "") + f.label) },
                    onClick = {
                        open = false
                        // Opposites can't both be on.
                        onChange(query.copy(filters = if (f in query.filters) query.filters - f else query.filters + f - opposite(f)))
                    },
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

// ------------------------------------------------------------------ the tiles

/** Folder tiles, two to a row, with [last] after them. */
private fun LazyListScope.folderTiles(folders: List<Folder>, d: ListData, vm: AppViewModel, last: (@Composable () -> Unit)? = null) {
    val cells: List<Folder?> = folders + if (last != null) listOf(null) else emptyList()
    cells.chunked(2).forEach { pair ->
        item(key = "tiles-" + (pair[0]?.id ?: "new")) {
            val spots = LocalSpots.current
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { f ->
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        if (f == null) last?.invoke()
                        else FolderTile(f, d.looks[f.id] ?: FolderLooks.all[0], d.items[f.id] ?: 0, d.inside[f.id] ?: 0) { spots.tap("folder:" + f.id); vm.navigate(Screen.FolderView(f.id)) }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FolderTile(f: Folder, look: FolderLook, items: Int, inside: Int, onClick: () -> Unit) {
    val ink = homeInk
    val ground = if (ink.dark) ink.ground else ink.of(look.hue)
    // White reads well only on violet; the other bright colors take dark words.
    val words = if (!ink.dark && look.hue == Hue.VIOLET) Color.White else MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.fillMaxWidth().fillMaxHeight().heightIn(min = 124.dp).spot("folder:" + f.id).clip(RoundedCornerShape(24.dp)).background(ground)
            .clickable(role = Role.Button, onClick = onClick).testTag("folder-" + f.name),
    ) {
        MotifArt(look.motif, 76.dp, Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp))
        // The room under the count keeps it clear of the picture when a long name takes two lines.
        Column(Modifier.padding(start = 15.dp, end = 12.dp, top = 12.dp, bottom = 68.dp)) {
            Text(f.name, style = homeTitle(19, 23), color = words, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    if (items == 1) "1 item" else "$items items",
                    inside.takeIf { it > 0 }?.let { if (it == 1) "1 folder" else "$it folders" },
                ).joinToString(", "),
                style = MaterialTheme.typography.bodyMedium, color = words,
            )
        }
    }
}

/** The last tile: a new folder. A dot and a line say when the app has ideas for one. */
@Composable
private fun NewFolderTile(ideas: Int, onClick: () -> Unit) {
    val ink = homeInk
    Column(
        Modifier.fillMaxWidth().fillMaxHeight().heightIn(min = 124.dp).clip(RoundedCornerShape(24.dp))
            .drawBehind {
                val w = 2.dp.toPx()
                drawRoundRect(
                    ink.hair, androidx.compose.ui.geometry.Offset(w / 2, w / 2), androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                    CornerRadius(23.dp.toPx()), style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))),
                )
            }
            .clickable(role = Role.Button, onClick = onClick).testTag("new-folder").padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.Filled.Add, contentDescription = null, tint = ink.accent, modifier = Modifier.size(28.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("New folder", style = MaterialTheme.typography.titleMedium, color = ink.accent)
            if (ideas > 0) IdeaDot()
        }
        if (ideas > 0) Text(
            if (ideas == 1) "1 idea for you" else "$ideas ideas for you",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
