package com.emilioeh.voicenotes.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.emilioeh.voicenotes.R
import kotlinx.coroutines.delay

/** One way in from the + menu. */
data class AddChoice(val label: String, val icon: Int, val tag: String, val onClick: () -> Unit)

/**
 * The + button and the ways in it opens: they spring up above it, one after another, and the +
 * turns into a ×. Tapping one, the × or outside closes it.
 */
@Composable
fun AddMenu(open: Boolean, onOpenChange: (Boolean) -> Unit, choices: List<AddChoice>, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        choices.forEachIndexed { i, c ->
            // The one nearest the + comes first.
            val order = choices.size - 1 - i
            var shown by remember { mutableStateOf(false) }
            LaunchedEffect(open) {
                if (open) { delay(order * 35L); shown = true } else shown = false
            }
            AnimatedVisibility(
                visible = shown,
                enter = fadeIn(tween(120)) + slideInVertically(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)) { it } +
                    scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy), initialScale = 0.6f),
                exit = fadeOut(tween(90)) + slideOutVertically(tween(120)) { it / 2 } + scaleOut(tween(120), targetScale = 0.8f),
            ) {
                ChoicePill(c, accent = LocalLook.current.speakers.let { it[i % it.size] }) { onOpenChange(false); c.onClick() }
            }
        }
        AddButton(open) { onOpenChange(!open) }
    }
}

@Composable
private fun ChoicePill(c: AddChoice, accent: Color, onClick: () -> Unit) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (look.dark) 0.dp else 4.dp,
        modifier = Modifier.squish(source).heightIn(min = 56.dp).testTag(c.tag),
    ) {
        Row(Modifier.padding(start = 10.dp, end = 22.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = accent, contentColor = onColor(accent), modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) { IconRes(c.icon, null, Modifier.size(22.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Text(c.label, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** The round +, in the look's main action color; it turns a quarter and a half into a × when open. */
@Composable
fun AddButton(open: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    val turn by animateFloatAsState(if (open) 135f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow), label = "turn")
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = look.action,
        contentColor = look.onAction,
        modifier = Modifier.squish(source).shadow(if (look.dark) 0.dp else 6.dp, CircleShape).size(76.dp)
            .testTag("add").semantics { contentDescription = if (open) "Close" else "Add" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(36.dp).rotate(turn))
        }
    }
}

/**
 * The + in the top bar: a filled circle in the main action color, bigger than the other top bar
 * buttons, that opens Paste link, Paste text and Upload file.
 */
@Composable
fun TopAddButton(choices: List<AddChoice>) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    var open by remember { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 135f else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow), label = "turn")
    Box {
        Surface(
            onClick = { open = !open },
            interactionSource = source,
            shape = CircleShape,
            color = look.action,
            contentColor = look.onAction,
            modifier = Modifier.squish(source).padding(horizontal = 4.dp).size(52.dp)
                .testTag("add").semantics { contentDescription = if (open) "Close" else "Add" },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(30.dp).rotate(turn))
            }
        }
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            choices.forEachIndexed { i, c ->
                val accent = look.speakers[(i + 1) % look.speakers.size]
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(c.label, style = MaterialTheme.typography.titleMedium) },
                    leadingIcon = {
                        Surface(shape = CircleShape, color = accent, contentColor = onColor(accent), modifier = Modifier.size(40.dp)) {
                            Box(contentAlignment = Alignment.Center) { IconRes(c.icon, null, Modifier.size(22.dp)) }
                        }
                    },
                    onClick = { open = false; c.onClick() },
                    modifier = Modifier.heightIn(min = 60.dp).padding(end = 12.dp).testTag(c.tag),
                )
            }
        }
    }
}

/** What's on the clipboard now, if it's text. */
private fun clipboardText(context: Context): String? = runCatching {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

/** Paste a link to a web page, PDF or EPUB. It fills in a link that's already copied. */
@Composable
fun PasteLinkDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember {
        mutableStateOf(clipboardText(ctx)?.let { Regex("https?://\\S+").find(it)?.value }.orEmpty())
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { IconRes(R.drawable.ic_link, null) },
        title = { Text("Paste a link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("A web page, PDF or EPUB. It's saved to To listen.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = { Text("https://") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("paste-link-field"),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(text.trim()) }, enabled = text.isNotBlank(), modifier = Modifier.testTag("paste-link-add")) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Paste text to listen to, with an optional title. It fills in text that's already copied. */
@Composable
fun PasteTextDialog(onDismiss: () -> Unit, onAdd: (text: String, title: String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(clipboardText(ctx).orEmpty()) }
    var title by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { IconRes(R.drawable.ic_paste, null) },
        title = { Text("Paste text") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("Title (optional)") },
                    modifier = Modifier.fillMaxWidth().testTag("paste-text-title"),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Text to listen to") },
                    minLines = 4,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth().testTag("paste-text-field"),
                )
                Text(
                    "${text.split(Regex("\\s+")).count { it.isNotBlank() }} words",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(text, title.trim()) }, enabled = text.isNotBlank(), modifier = Modifier.testTag("paste-text-add")) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
