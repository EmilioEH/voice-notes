package com.emilioeh.voicenotes.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R

/** A saved web page as a clean reading page: the words that will be read aloud, nothing else. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingScreen(vm: AppViewModel, id: String, host: @Composable () -> Unit) {
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val read = reads.firstOrNull { it.id == id }
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    if (read == null) {
        Scaffold(topBar = { TopAppBar(colors = barColors(), title = {}, navigationIcon = { BackButton { vm.back() } }) }) { pad ->
            Text("This page was deleted.", Modifier.padding(pad).padding(16.dp))
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(read.site.ifBlank { "To listen" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton { vm.back() } },
                actions = {
                    Box {
                        OverflowButton { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (read.url.startsWith("http")) {
                                DropdownMenuItem(text = { Text("Open the original page") }, onClick = {
                                    menu = false
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(read.url))) }
                                })
                            }
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; confirmDelete = true })
                        }
                    }
                },
            )
        },
        snackbarHost = host,
    ) { pad ->
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val side = readableSide(maxWidth, 20.dp)
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("reading"),
                contentPadding = PaddingValues(side, 8.dp, side, 128.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "title") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(read.title, style = MaterialTheme.typography.headlineMedium)
                        Text(
                            listOf(read.site, "about ${read.minutes} min to listen").filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (read.moments.isNotEmpty()) {
                    item(key = "moments-head") {
                        Text("Your moments", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 4.dp))
                    }
                    items(read.moments.sortedBy { it.sentence }, key = { "m-" + it.id }) { m ->
                        MomentCard(
                            m,
                            onListen = { vm.listenFrom(read.id, m.sentence) },
                            onNote = m.noteId?.let { n -> { vm.navigate(Screen.Detail(n)) } },
                            onRemove = { vm.core.reads.deleteMoment(read.id, m.id) },
                        )
                    }
                    item(key = "text-head") {
                        Text("The text", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                itemsIndexed(read.blocks, key = { i, _ -> i }) { _, b ->
                    if (b.heading) {
                        Text(b.text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                    } else {
                        Text(b.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            ActionPill(
                text = if (read.position > 0) "Keep listening" else "Listen",
                icon = R.drawable.ic_headphones,
                onClick = { vm.navigate(Screen.Focus(read.id)) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).testTag("listen"),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (read.url.startsWith("http")) "Delete this page?" else "Delete this from To listen?") },
            text = {
                Text(
                    if (read.url.startsWith("http")) "It goes from your list to listen to, with its moments. The original page on the web isn't touched."
                    else "It goes from your list to listen to, with its moments. The original file isn't touched. Voice notes you recorded stay in your recordings.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteRead(read.id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun MomentCard(m: com.emilioeh.voicenotes.listen.Moment, onListen: () -> Unit, onNote: (() -> Unit)?, onRemove: () -> Unit) {
    androidx.compose.material3.Card(
        modifier = Modifier.fillMaxWidth().testTag("moment"),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(m.text, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.AssistChip(onClick = onListen, label = { Text("Listen from here") })
                if (onNote != null) {
                    androidx.compose.material3.AssistChip(onClick = onNote, label = { Text("Your note") }, modifier = Modifier.testTag("moment-note"))
                }
                TextButton(onClick = onRemove) { Text("Remove") }
            }
        }
    }
}
