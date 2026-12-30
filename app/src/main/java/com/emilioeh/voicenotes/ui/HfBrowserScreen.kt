package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.emilioeh.voicenotes.models.HuggingFace
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.ModelManager.Companion.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HfBrowserScreen(vm: AppViewModel, kind: ModelKind, host: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf(if (kind == ModelKind.WHISPER) "whisper.cpp" else "Instruct GGUF") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf<List<HuggingFace.Repo>>(emptyList()) }
    var openRepo by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<HuggingFace.RepoFile>>(emptyList()) }

    fun search() {
        scope.launch {
            loading = true; error = null; openRepo = null
            runCatching { withContext(Dispatchers.IO) { HuggingFace.search(query, kind) } }
                .onSuccess { repos = it }
                .onFailure { error = "Search failed: ${it.message}" }
            loading = false
        }
    }

    fun open(repo: String) {
        scope.launch {
            loading = true; error = null; openRepo = repo; files = emptyList()
            runCatching { withContext(Dispatchers.IO) { HuggingFace.files(repo, kind) } }
                .onSuccess { files = it }
                .onFailure { error = "Couldn't list files: ${it.message}" }
            loading = false
        }
    }

    LaunchedEffect(Unit) { if (repos.isEmpty()) search() }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(if (kind == ModelKind.WHISPER) "Speech models" else "Summary models") },
                navigationIcon = {
                    BackButton { if (openRepo != null) openRepo = null else vm.back() }
                },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (openRepo == null) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search Hugging Face") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    modifier = Modifier.fillMaxWidth().padding(16.dp, 8.dp),
                )
            } else {
                Text(openRepo!!, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp, 8.dp))
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (openRepo == null) {
                    item {
                        Text(
                            if (kind == ModelKind.WHISPER) "Look for repos with ggml .bin files made for whisper.cpp."
                            else "Look for GGUF models. Pick a file around Q4_K_M and under about 5 GB so it fits in your phone's memory.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(repos, key = { it.id }) { r ->
                        Card(Modifier.fillMaxWidth().clickable { open(r.id) }) {
                            Column(Modifier.padding(16.dp)) {
                                Text(r.id, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${r.downloads} downloads · ${r.likes} likes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    if (!loading && files.isEmpty() && error == null) {
                        item { Text("No files this app can use in this repo.") }
                    }
                    items(files, key = { it.path }) { f ->
                        val tooBig = kind == ModelKind.LLM && f.size > 6_000_000_000L
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.path, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        formatBytes(f.size) + if (tooBig) " · probably too big for your phone" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (tooBig) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Button(onClick = {
                                    val m = vm.core.models.addCustom(kind, openRepo!!, f.path, f.size)
                                    val err = vm.core.models.download(m)
                                    vm.message(err ?: "Downloading ${m.name}. It's under Models, in Settings.")
                                }) { Text("Get") }
                            }
                        }
                    }
                }
            }
        }
    }
}
