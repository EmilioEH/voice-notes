package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.Kept
import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Span

/*
 * Picking words in the text to read, and what can be done with them: listen from there, highlight them, note
 * something about them, or ask about them.
 */

/** Words picked in the text: new ones, or a highlight that's there already. */
internal data class Pick(val span: Span, val markId: String? = null)

/** What the picked words can do. It takes the place of the Listen button while something is picked. */
@Composable
internal fun PickBar(kept: Moment?, onListen: () -> Unit, onHighlight: () -> Unit, onNote: () -> Unit, onAsk: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Surface(shape = RoundedCornerShape(30.dp), color = look.action, contentColor = look.onAction, shadowElevation = 8.dp, modifier = modifier.widthIn(max = 376.dp).testTag("pick-bar")) {
        Row(Modifier.padding(6.dp)) {
            val each = Modifier.weight(1f)
            PickButton(R.drawable.ic_headphones, "Listen", "listen", each, onListen)
            if (kept == null) PickButton(R.drawable.ic_highlight, "Highlight", "pick-highlight", each, onHighlight)
            else PickButton(R.drawable.ic_unhighlight, "Remove", "pick-remove", each, onHighlight)
            PickButton(R.drawable.ic_note, if (kept != null && kept.hasNote) "Your note" else "Note", "pick-note", each, onNote)
            PickButton(R.drawable.ic_question, "Ask", "pick-ask", each, onAsk)
        }
    }
}

internal val Moment.hasNote: Boolean get() = note != null || recordings.isNotEmpty()

@Composable
private fun PickButton(icon: Int, label: String, tag: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(vertical = 8.dp).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        IconRes(icon, null, Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
    }
}

/** The words something is about, on their own color: violet for picked, yellow for highlighted. */
@Composable
internal fun QuoteBox(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis,
        modifier = modifier.fillMaxWidth().background(color, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/** How the note sheet closed: with a note written, with nothing changed, or to record one. */
internal enum class NoteEnd { SAVED, LEFT, SAYING }

/**
 * A note about the picked words: typed, or said out loud, which records it like any voice note. Either way the
 * words are highlighted too. Closing the sheet keeps what was typed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteSheet(vm: AppViewModel, read: Read, pick: Pick, sentenceOf: (Span) -> Int, onDone: (NoteEnd) -> Unit) {
    val kept = read.moments.firstOrNull { it.id == pick.markId }
    val old = kept?.note.orEmpty()
    var text by rememberSaveable(pick.markId, pick.span.toString()) { mutableStateOf(old) }
    val recordings = kept?.recordings.orEmpty().mapNotNull { vm.core.store.get(it) }
    val changed = text.trim() != old
    fun save() { vm.writeNote(read.id, pick, text, sentenceOf); onDone(NoteEnd.SAVED) }
    ModalBottomSheet(
        onDismissRequest = { if (changed && text.isNotBlank()) save() else onDone(NoteEnd.LEFT) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("note-sheet"),
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (old.isNotEmpty() || recordings.isNotEmpty()) "Your note" else "Add a note", style = MaterialTheme.typography.headlineSmall)
            QuoteBox(Marks.text(read.blocks, pick.span), LocalLook.current.kept)
            recordings.forEach { r ->
                VoiceNoteRow(remember(r) { vm.saidIn(r.id) } ?: r.title) { if (changed && text.isNotBlank()) save() else onDone(NoteEnd.LEFT); vm.navigate(Screen.Detail(r.id)) }
            }
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (old.isEmpty() && recordings.isEmpty()) runCatching { focus.requestFocus() } }
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                placeholder = { Text("What does it make you think of?") },
                shape = RoundedCornerShape(18.dp), minLines = 3, maxLines = 8,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("note-text"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill("Say it", { vm.sayNote(read.id, pick, text, sentenceOf); onDone(NoteEnd.SAYING) }, Modifier.weight(1f).testTag("note-say"), icon = R.drawable.ic_mic, main = false, side = 12.dp)
                ActionPill("Save", ::save, Modifier.weight(1f).testTag("note-save"), enabled = changed, side = 12.dp)
            }
            if (kept == null) Text("Saving a note highlights the line too.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A voice note about a highlight: its first words, once they're written out. A tap opens the recording. */
@Composable
private fun VoiceNoteRow(words: String, onOpen: () -> Unit) {
    Surface(onClick = onOpen, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().testTag("note-recording")) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconRes(R.drawable.ic_mic, "Voice note", Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(words, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

/**
 * The piece's highlights, in the order they come in it. A tap goes to one; its menu has the note, copying and
 * removing. A removed one stays in the list with Undo until the list is closed.
 */
@Composable
internal fun HighlightList(vm: AppViewModel, read: Read, onGo: (Kept) -> Unit, onNote: (Kept) -> Unit) {
    // One marked long ago whose words can't be found any more still shows, as it was kept.
    val now = remember(read.moments, read.blocks) {
        val found = Marks.of(read.moments, read.blocks)
        found + (read.moments - found.map { it.moment }.toSet()).map { Kept(it, Span(0, 0, 0, 0)) }
    }
    val removed = remember { mutableStateListOf<Kept>() }
    val all = (now + removed.filter { r -> now.none { it.id == r.id } }).sortedWith(compareBy({ it.span.from }, { it.span.start }))
    if (all.isEmpty()) {
        Text(
            "Nothing highlighted yet. Tap a line in the text, then Highlight.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp).testTag("marks-empty"),
        )
        return
    }
    LazyColumn(Modifier.fillMaxWidth().testTag("marks-list"), contentPadding = PaddingValues(bottom = 32.dp)) {
        items(all, key = { it.id }) { k ->
            if (now.none { it.id == k.id }) RemovedRow(k) { vm.core.reads.get(read.id)?.let { r -> vm.core.reads.setMoments(read.id, r.moments + k.moment) }; removed.removeAll { it.id == k.id } }
            else HighlightRow(vm, k, onGo = { onGo(k) }, onNote = { onNote(k) }) {
                removed.removeAll { it.id == k.id }
                removed += k
                vm.core.reads.deleteMoment(read.id, k.id)
            }
        }
    }
}

@Composable
private fun HighlightRow(vm: AppViewModel, k: Kept, onGo: () -> Unit, onNote: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onGo).padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 12.dp).height(IntrinsicSize.Min).testTag("moment"), verticalAlignment = Alignment.Top) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(Confetti.Sunshine, CircleShape))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(k.moment.text, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
            k.moment.note?.let { NoteLine(R.drawable.ic_note, it) }
            k.moment.recordings.forEach { id ->
                val r = vm.core.store.get(id) ?: return@forEach
                NoteLine(R.drawable.ic_mic, remember(r) { vm.saidIn(id) } ?: r.title, Modifier.clickable { vm.navigate(Screen.Detail(id)) }.testTag("moment-note"))
            }
        }
        Box {
            OverflowButton { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (k.span.end > 0) DropdownMenuItem(text = { Text(if (k.moment.note != null) "Change your note" else "Write a note") }, onClick = { menu = false; onNote() }, modifier = Modifier.testTag("mark-note"))
                DropdownMenuItem(text = { Text("Copy the words") }, onClick = { menu = false; clipboard.setText(AnnotatedString(k.moment.text)) })
                DropdownMenuItem(text = { Text("Remove highlight") }, onClick = { menu = false; onRemove() }, modifier = Modifier.testTag("mark-remove"))
            }
        }
    }
}

@Composable
private fun NoteLine(icon: Int, text: String, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), if (icon == R.drawable.ic_mic) "Voice note" else "Note", Modifier.padding(top = 2.dp).size(16.dp), tint = muted)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RemovedRow(k: Kept, onUndo: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 4.dp, bottom = 4.dp).testTag("mark-removed"), verticalAlignment = Alignment.CenterVertically) {
        Text("Removed: ${k.moment.text}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextButton(onClick = onUndo, modifier = Modifier.testTag("mark-undo")) { Text("Undo") }
    }
}
