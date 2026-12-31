package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Listener
import com.emilioeh.voicenotes.listen.Said
import com.emilioeh.voicenotes.listen.Voices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A word on the page: its sentence, and its place in it. */
data class WordAt(val sentence: Int, val word: Int)

/**
 * How one word of the piece is said. A word with two sounds ("lead") gets a choice, for that place only; any
 * other word is spelled the way it sounds, and is said like that in the whole piece. The page never changes.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WordSheet(vm: AppViewModel, readId: String, sentences: List<String>, at: WordAt, onDismiss: () -> Unit) {
    val listener = vm.core.listener
    val s by listener.state.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val canTalk = listener.voiceModel?.id in installed
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val read = reads.firstOrNull { it.id == readId } ?: return
    val words = remember(at, readId) { sentences.getOrNull(at.sentence)?.let(ListenState::splitWords).orEmpty() }
    val word = words.getOrNull(at.word)?.let(Said::bare) ?: return
    val voice = Voices.byId(s.voice) ?: return
    val senses = Said.senses(word)
    DisposableEffect(Unit) { onDispose { listener.stopTrying() } }

    /** The word with a few around it, since that's how it's heard. */
    fun around(sound: String): String {
        val from = (at.word - 2).coerceAtLeast(0)
        return words.subList(from, minOf(words.size, at.word + 3)).withIndex()
            .joinToString(" ") { (k, w) -> if (from + k == at.word) Said.say(w, here = mapOf(0 to sound)) else w }.trimEnd(',', ';', ':', '.') + "."
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("word-sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("“$word”", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }.testTag("word-title"))
            s.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            if (senses != null) {
                val now = read.saidHere(at.sentence)[at.word] ?: (if (s.readId == readId) listener.workedOut(at.sentence) else emptyMap())[at.word]
                Text("It has two sounds. Pick the one that fits here.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                senses.forEach { sense ->
                    val on = sense.sound == now
                    var mine by remember { mutableStateOf(false) }
                    val talking = mine && s.trying != null
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).selectable(on, role = Role.RadioButton) {
                            vm.core.reads.setSaidAt(read.id, at.sentence, at.word, sense.sound); listener.wordsChanged(); onDismiss()
                        }.heightIn(min = 64.dp).testTag("sense-${sense.sound}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HearButton(voice, talking, canTalk = canTalk) { mine = true; listener.trySound(around(sense.sound)) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(sense.sound, style = MaterialTheme.typography.titleMedium)
                            Text(sense.meaning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (on) Icon(Icons.Default.Check, "Said like this", Modifier.size(20.dp))
                    }
                }
            } else {
                val mine = read.said[Said.key(word)]
                var text by rememberSaveable(at.sentence, at.word) { mutableStateOf(mine ?: Said.known(word) ?: "") }
                val sound = Said.tidy(text)
                Text("Spell it the way it should sound, like “ker-nul” for colonel. The page keeps its spelling.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    HearButton(voice, talking = s.trying != null, canTalk = canTalk) { listener.trySound(around(sound.ifEmpty { word })) }
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(text, { text = it.take(60) }, singleLine = true, label = { Text("Sounds like") }, modifier = Modifier.weight(1f).testTag("word-sound"))
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (mine != null) TextButton(onClick = { vm.core.reads.setSaid(read.id, word, null); listener.wordsChanged(); onDismiss() }, modifier = Modifier.heightIn(min = 48.dp).testTag("word-usual")) { Text("Say it the usual way") }
                    FilledTonalButton(
                        onClick = { vm.core.reads.setSaid(read.id, word, sound); listener.wordsChanged(); onDismiss() },
                        enabled = sound.isNotEmpty() && sound != mine, modifier = Modifier.heightIn(min = 48.dp).testTag("word-save"),
                    ) { Text("Use it in this piece") }
                }
            }
            Text(
                if (canTalk) "For another word, press and hold it in the text." else "To hear it, download the reading voice under Settings, Models.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** In a piece's menu: reading with feeling on or off, and how much of it is ready. */
@Composable
fun TonesMenuItem(vm: AppViewModel, onDone: () -> Unit) {
    val listener = vm.core.listener
    val on by listener.tones.collectAsStateWithLifecycle()
    val done by vm.core.aloud.version.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    if (remember(installed) { vm.core.jobs.aloudModel } == null) return
    val ahead by produceState<Int?>(null, done) { value = withContext(Dispatchers.Default) { listener.tonesAhead() } }
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 6.dp)) {
                Text("Read with feeling")
                ahead?.takeIf { on }?.let {
                    Text(if (it < 60) "Gets ready while your phone charges" else "Ready for the next ${lasts(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        trailingIcon = { if (on) Icon(Icons.Default.Check, null) },
        onClick = { onDone(); listener.setTones(!on) },
        modifier = Modifier.testTag("menu-tones").semantics { role = Role.Checkbox; toggleableState = ToggleableState(on) },
    )
}

internal fun lasts(seconds: Int): String = (seconds / 60).let { m -> if (m < 90) "$m min" else "${(m + 30) / 60} hours" }
