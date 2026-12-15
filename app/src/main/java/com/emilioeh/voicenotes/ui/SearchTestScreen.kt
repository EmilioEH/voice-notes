package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.data.ChunkPart
import com.emilioeh.voicenotes.data.KnowledgeIndex
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.models.ModelManager
import kotlinx.coroutines.launch

/**
 * A test screen for the knowledge index: search every recording, note and saved reading by
 * meaning. Ask, search and folder suggestions will build on the same index.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchTestScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val app = vm.core
    val k = app.knowledge
    val status by k.status.collectAsStateWithLifecycle()
    val installed by app.models.installed.collectAsStateWithLifecycle()
    val downloads by app.models.downloads.collectAsStateWithLifecycle()
    val folders by app.folders.folders.collectAsStateWithLifecycle()
    val model = remember { app.models.byId(ModelCatalog.SEARCH_ID) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    // Starts from the last search, so coming back from a result shows it as it was.
    val kept = remember { vm.searchMemory }
    var query by remember { mutableStateOf(kept.query) }
    var folderId by remember { mutableStateOf(kept.folderId) }
    var results by remember { mutableStateOf(kept.results) }
    var searching by remember { mutableStateOf(false) }
    var took by remember { mutableStateOf(kept.took) }
    val listState = rememberLazyListState(kept.index, kept.offset)
    DisposableEffect(Unit) {
        onDispose {
            vm.searchMemory = SearchMemory(query, folderId, results, took, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }

    LaunchedEffect(installed) { k.refreshStatus() }

    fun runSearch() {
        if (query.isBlank()) return
        keyboard?.hide()
        searching = true
        scope.launch {
            val t0 = System.currentTimeMillis()
            results = runCatching { k.search(query, k.scopeFor(null, folderId), limit = 15) }.getOrElse {
                vm.message("Search failed: ${it.message}")
                emptyList()
            }
            took = System.currentTimeMillis() - t0
            searching = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text("Search everything (test)") },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad).readableWidth().testTag("searchTest"),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Type a question or a few words. The app looks through your recordings, notes and saved reading for passages that mean the same thing, even in other words. It all happens on your phone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val dl = model?.let { downloads[it.id] }
                        when {
                            model == null -> Text("The search model is missing from this build.")
                            model.id !in installed && dl != null && dl.failed == null -> {
                                Text("Downloading the search model… ${ModelManager.formatBytes(dl.downloaded)} of ${ModelManager.formatBytes(model.sizeBytes)}")
                                dl.fraction?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth()) }
                                    ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            model.id !in installed -> {
                                Text("Search needs its model first: ${ModelManager.formatBytes(model.sizeBytes)}, downloaded once from Hugging Face.")
                                dl?.failed?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                Button(onClick = {
                                    app.models.clearFailure(model)
                                    app.models.download(model)?.let { vm.message(it) }
                                }) { Text("Download search model") }
                            }
                            else -> IndexStatus(status) {
                                scope.launch { k.indexPending() }
                            }
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search") },
                    placeholder = { Text("What did we decide about…") },
                    singleLine = true,
                    enabled = model?.id in installed,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                    modifier = Modifier.fillMaxWidth().testTag("searchBox"),
                )
            }

            if (folders.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Look in this folder first", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = folderId == null, onClick = { folderId = null; if (results != null) runSearch() }, label = { Text("Everywhere") })
                        folders.filter { it.parentId == null }.forEach { f ->
                            FilterChip(selected = folderId == f.id, onClick = { folderId = f.id; if (results != null) runSearch() }, label = { Text(f.name) })
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = { runSearch() },
                    enabled = query.isNotBlank() && !searching && model?.id in installed,
                    modifier = Modifier.testTag("searchGo"),
                ) { Text(if (searching) "Searching…" else "Search") }
            }

            val list = results
            if (list != null) {
                if (list.isEmpty()) item {
                    Text(
                        if (status.indexed == 0) "Nothing is indexed yet, so there's nothing to search." else "No passages found.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    item {
                        Text(
                            "${list.size} passages, best first (${took} ms)",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    list.forEach { f ->
                        item {
                            ResultCard(f) {
                                val c = f.hit.chunk
                                val jump = Jump(atMs = c.startMs, section = c.section, block = c.block, text = c.text)
                                f.recordingId?.let { vm.navigate(Screen.Detail(it, jump)) }
                                f.readId?.let { vm.navigate(Screen.Reading(it, jump)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IndexStatus(s: KnowledgeIndex.Status, onIndexNow: () -> Unit) {
    val total = s.total
    Text(
        when {
            total == 0 -> "Nothing to index yet: recordings join once they have a transcript."
            else -> "${s.indexed} of $total ${if (total == 1) "item is" else "items are"} ready to search (${s.passages} passages)."
        },
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag("indexStatus"),
    )
    if (s.running) {
        Text("Adding “${s.current ?: "…"}”", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(
            progress = { if (total > 0) s.indexed.toFloat() / total else 0f },
            modifier = Modifier.fillMaxWidth(),
        )
    } else if (s.waiting > 0) {
        Text(
            "The other ${s.waiting} ${if (s.waiting == 1) "is" else "are"} added the next time your phone charges. You can add them now instead; it works the phone hard for a while.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onIndexNow, modifier = Modifier.testTag("indexNow")) { Text("Add them now") }
    }
    s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun ResultCard(f: KnowledgeIndex.Found, onOpen: () -> Unit) {
    val c = f.hit.chunk
    val where = buildList {
        add(if (f.recordingId != null) "Recording" else "Reading")
        when (c.part) {
            ChunkPart.TRANSCRIPT -> if (c.startMs >= 0) add("at ${formatDuration(c.startMs)}")
            ChunkPart.NOTES -> add(c.section ?: "Notes")
            ChunkPart.TEXT -> if (c.page > 0) add("page ${c.page}")
        }
        f.folderName?.let { add(it) }
    }.joinToString(" · ")
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen).testTag("searchResult")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(f.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("$where · match ${(f.hit.score * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
            Text(c.text, style = MaterialTheme.typography.bodyMedium, maxLines = 7, overflow = TextOverflow.Ellipsis)
        }
    }
}
