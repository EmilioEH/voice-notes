package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.Listener
import com.emilioeh.voicenotes.listen.Voices
import kotlinx.coroutines.launch

/**
 * Everyone who can read to you: your favorites first, then women, men and characters. The round button
 * lets a voice say who it is; tapping the row makes it the one that reads.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSheet(listener: Listener, onDismiss: () -> Unit) {
    val s by listener.state.collectAsStateWithLifecycle()
    val favorites by listener.favorites.collectAsStateWithLifecycle()
    val there by listener.voiceThere.collectAsStateWithLifecycle(false)
    val added by listener.shelf.added.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Voices.Voice?>(null) }
    // Where a voice sits doesn't change under your finger: a new favorite moves up the next time this opens.
    val top = remember { favorites }
    val groups = remember(added) {
        val all = added + Voices.all
        (listOf("Favorites" to all.filter { it.id in top }) + (listOf(Voices.Group.ADDED) + (Voices.Group.entries - Voices.Group.ADDED)).map { g -> g.label to all.filter { it.group == g } })
            .filter { it.second.isNotEmpty() }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { listener.stopTrying() } }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("voice-sheet")) {
        if (adding) {
            MoreVoices(listener, there) {
                listener.stopTrying(); listener.clearError(); adding = false
                // Back at the ones just added, not where the list was before.
                list.requestScrollToItem(groups.takeWhile { it.first != Voices.Group.ADDED.label }.takeIf { it.size < groups.size }?.sumOf { it.second.size + 1 } ?: 0)
            }
            return@ModalBottomSheet
        }
        renaming?.let { v ->
            NameVoice(listener, "Rename ${v.name}", v, "Save", onBack = { listener.stopTrying(); renaming = null }) { listener.stopTrying(); listener.shelf.rename(v.id, it); renaming = null }
            return@ModalBottomSheet
        }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${Voices.byId(s.voice)?.name} reads to you",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = { listener.stopTrying(); listener.clearError(); adding = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("voices-add")) { Text("Add voices") }
            }
            if (!there) Text(
                "Download the reading voice first, and you can hear each of them.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            s.error?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            // Straight to a group: the list is long.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                var at = 0
                groups.forEach { (label, voices) ->
                    val target = at
                    at += voices.size + 1
                    TabPill(label, selected = list.firstVisibleItemIndex in target until at, tag = "voices-" + label.lowercase(), modifier = Modifier, side = 20.dp) {
                        scope.launch { list.animateScrollToItem(target) }
                    }
                }
            }
            LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f).testTag("voice-list"), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp)) {
                groups.forEach { (label, voices) ->
                    item(key = label) {
                        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp).semantics { heading() })
                    }
                    items(voices, key = { label + it.id }) { v ->
                        VoiceRow(
                            v, chosen = v.id == s.voice, talking = v.id == s.trying, canTalk = there, favorite = v.id in favorites,
                            onTry = { listener.tryVoice(v) }, onPick = { listener.setVoice(v.id) }, onFavorite = { listener.setFavorite(v.id, it) },
                            menu = if (v.group == Voices.Group.ADDED && label != "Favorites") { { AddedMenu(listener, v) { listener.stopTrying(); renaming = v } } } else null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(
    v: Voices.Voice, chosen: Boolean, talking: Boolean, canTalk: Boolean, favorite: Boolean,
    onTry: () -> Unit, onPick: () -> Unit, onFavorite: (Boolean) -> Unit, menu: (@Composable () -> Unit)? = null,
) {
    val back by animateColorAsState(if (chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, label = "chosen")
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(back)
            .selectable(chosen, role = Role.RadioButton, onClick = onPick)
            .heightIn(min = 72.dp).padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp).testTag("voice-${v.name}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HearButton(v, talking, canTalk, onTry)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(v.name, style = MaterialTheme.typography.titleMedium)
                if (chosen) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.Check, "Reads to you", Modifier.size(18.dp))
                }
            }
            Text(v.line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconToggleButton(checked = favorite, onCheckedChange = onFavorite, modifier = Modifier.testTag("favorite-${v.name}")) {
            val label = if (favorite) "Take ${v.name} out of favorites" else "Make ${v.name} a favorite"
            if (favorite) Icon(Icons.Default.Star, label, tint = MaterialTheme.colorScheme.primary) else IconRes(R.drawable.ic_star_outline, label)
        }
        menu?.invoke()
    }
}

/** The round button that lets a voice say who it is. */
@Composable
internal fun HearButton(v: Voices.Voice, talking: Boolean, canTalk: Boolean, onTry: () -> Unit) {
    val look = LocalLook.current
    Surface(
        onClick = onTry, enabled = canTalk, shape = CircleShape,
        color = (if (talking) look.action else MaterialTheme.colorScheme.surfaceContainerHighest).copy(alpha = if (canTalk) 1f else 0.4f),
        contentColor = if (talking) look.onAction else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.size(48.dp).testTag("try-${v.name}").semantics { contentDescription = if (talking) "Stop ${v.name}" else "Hear ${v.name}" },
    ) { Box(contentAlignment = Alignment.Center) { IconRes(if (talking) R.drawable.ic_stop else R.drawable.ic_play, null, Modifier.size(22.dp)) } }
}

/** The colored dot that stands for the voice. */
@Composable
internal fun VoiceDot(size: Dp = 30.dp) {
    val sp = LocalLook.current.speakers
    Box(Modifier.size(size).background(Brush.linearGradient(listOf(sp[2 % sp.size], sp[3 % sp.size], sp[0])), CircleShape))
}
