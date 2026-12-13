package com.emilioeh.voicenotes.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.ListenState
import kotlinx.coroutines.delay

/**
 * Focus mode: the voice drawn as moving bars, the word being said large right below, and big
 * buttons for back, play or pause, and forward. Listening goes on when this screen closes.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FocusScreen(vm: AppViewModel, id: String, host: @Composable () -> Unit) {
    val listener = vm.core.listener
    val s by listener.state.collectAsStateWithLifecycle()

    LaunchedEffect(id) {
        val fresh = listener.state.value.readId != id
        listener.open(id)
        if (fresh && !listener.state.value.needsVoice) listener.play()
    }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val wide = maxWidth > maxHeight && maxWidth >= 600.dp
            if (wide) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) { Voice(s) }
                    Spacer(Modifier.size(24.dp))
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) { Controls(vm, s) }
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).readableWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Voice(s)
                    Controls(vm, s)
                }
            }
        }
    }
}

/** The bars, the word being said and the sentence it's in. */
@Composable
private fun Voice(s: ListenState) {
    val look = LocalLook.current
    val bars = remember { mutableStateListOf<Float>().apply { repeat(BARS) { add(0f) } } }
    val state by rememberUpdatedState(s)
    LaunchedEffect(Unit) {
        while (true) {
            val v = if (state.playing && !state.waiting) state.level else 0f
            bars.removeAt(0)
            bars.add(v)
            delay(70)
        }
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val colors = look.speakers
    Canvas(
        Modifier.fillMaxWidth().widthIn(max = 520.dp).height(150.dp).testTag("voice")
            .semantics { contentDescription = "Voice" },
    ) {
        val n = bars.size
        val gap = size.width / n
        val w = gap * 0.55f
        val mid = size.height / 2
        for (i in 0 until n) {
            val v = bars[i]
            // Bars nearer the middle stand a little taller, so the shape reads as one voice.
            val shape = 0.55f + 0.45f * (1f - kotlin.math.abs(i - n / 2f) / (n / 2f))
            val h = (8.dp.toPx() + (size.height - 8.dp.toPx()) * v * shape).coerceAtMost(size.height)
            val t = i / (n - 1f) * (colors.size - 1)
            val c = if (colors.isEmpty()) ink else lerp(colors[t.toInt()], colors[minOf(colors.size - 1, t.toInt() + 1)], t - t.toInt())
            drawRoundRect(
                color = c.copy(alpha = if (v > 0f) 1f else 0.35f),
                topLeft = Offset(i * gap + (gap - w) / 2, mid - h / 2),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2, w / 2),
            )
        }
    }

    val words = s.words
    val word = words.getOrNull(s.word) ?: ""
    Text(
        word.trim(',', '.', ';', ':', '!', '?', '"', '“', '”', '(', ')'),
        style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.SemiBold),
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("word"),
    )
    val sentence = buildAnnotatedString {
        words.forEachIndexed { i, w ->
            if (i > 0) append(' ')
            if (i == s.word) withStyle(SpanStyle(background = look.highlight, fontWeight = FontWeight.SemiBold)) { append(w) }
            else append(w)
        }
    }
    Text(
        sentence,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("sentence"),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(vm: AppViewModel, s: ListenState) {
    val listener = vm.core.listener
    val look = LocalLook.current

    if (s.needsVoice) {
        Panel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Get the reading voice", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Pages are read by Kokoro, a voice that runs on your phone. It's a one-time download of about 270 MB.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val p = s.downloading
                if (p != null) {
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    Text("Downloading… ${(p * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                } else {
                    Button(onClick = { listener.downloadVoice() }, modifier = Modifier.testTag("get-voice")) { Text("Download Kokoro") }
                }
            }
        }
    }

    // Progress through the page.
    val total = s.sentences.size.coerceAtLeast(1)
    val progress by animateFloatAsState((s.sentence + 1f) / total, tween(400), label = "progress")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        val wordsLeft = s.sentences.drop(s.sentence).sumOf { ListenState.splitWords(it).size }
        val minLeft = (wordsLeft / (150f * s.speed)).toInt()
        Text(
            if (s.finished) "Finished" else "Sentence ${s.sentence + 1} of $total · about ${if (minLeft < 1) "under a minute" else "$minLeft min"} left",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    val status = when {
        s.error != null -> s.error
        s.preparing -> "Getting the page ready to read…"
        s.loadingVoice -> "Getting the voice ready…"
        s.playing && s.waiting -> "Making the next sentence…"
        else -> null
    }
    if (status != null) {
        Text(
            status,
            style = MaterialTheme.typography.bodyMedium,
            color = if (s.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("status"),
        )
    }

    // The three big buttons.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        RoundButton(R.drawable.ic_skip_back, "Back a sentence", 72.dp, MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurface, enabled = !s.needsVoice, tag = "back") { listener.back() }
        RoundButton(
            if (s.playing) R.drawable.ic_pause else R.drawable.ic_play,
            if (s.playing) "Pause" else "Play",
            104.dp, look.action, look.onAction, enabled = !s.needsVoice, tag = "play",
        ) { listener.toggle() }
        RoundButton(R.drawable.ic_skip_next, "Forward a sentence", 72.dp, MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurface, enabled = !s.needsVoice, tag = "forward") { listener.forward() }
    }

    // Keep what matters while listening. Asking comes in a later round.
    val ready = s.sentences.isNotEmpty()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ActionButton(R.drawable.ic_bookmark, "Mark moment", "Saves this passage", ready, "mark") { vm.markMoment() }
        ActionButton(R.drawable.ic_mic, "Record note", "Your thought on it", ready, "record-note") { vm.recordNote() }
        LaterButton(R.drawable.ic_question, "Ask a question", "Coming later")
    }

    // Voice and speed.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        var voiceMenu by remember { mutableStateOf(false) }
        Box {
            AssistChip(onClick = { voiceMenu = true }, label = { Text("Voice: ${voiceName(s.voice)}") }, enabled = s.voices.isNotEmpty())
            DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                s.voices.filter { it.take(3) in setOf("af_", "am_", "bf_", "bm_") }.forEach { v ->
                    DropdownMenuItem(text = { Text(voiceName(v)) }, onClick = { voiceMenu = false; listener.setVoice(v) })
                }
            }
        }
        val speeds = listOf(0.9f, 1f, 1.2f, 1.5f)
        AssistChip(
            onClick = { listener.setSpeed(speeds[(speeds.indexOfFirst { kotlin.math.abs(it - s.speed) < 0.01f } + 1) % speeds.size]) },
            label = { Text("Speed: ${"%.1f".format(s.speed).removeSuffix(".0")}x") },
            modifier = Modifier.testTag("speed"),
        )
    }
    s.scriptNote?.let {
        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun RoundButton(icon: Int, label: String, size: Dp, bg: Color, fg: Color, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        shape = CircleShape,
        color = bg.copy(alpha = if (enabled) 1f else 0.4f),
        contentColor = fg,
        modifier = Modifier.squish(source).size(size).testTag(tag).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) { IconRes(icon, null, Modifier.size(size * 0.42f)) }
    }
}

@Composable
private fun ActionButton(icon: Int, label: String, note: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            interactionSource = source,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (enabled) 1f else 0.5f),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.squish(source).size(64.dp).testTag(tag).semantics { contentDescription = label },
        ) { Box(contentAlignment = Alignment.Center) { IconRes(icon, null, Modifier.size(28.dp)) } }
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
        Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LaterButton(icon: Int, label: String, note: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = {},
            enabled = false,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
            contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
            modifier = Modifier.size(64.dp).semantics { contentDescription = "$label, $note" },
        ) { Box(contentAlignment = Alignment.Center) { IconRes(icon, null, Modifier.size(28.dp)) } }
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
        Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "af_heart" reads as "Heart (US woman)". */
private fun voiceName(v: String): String {
    val who = when (v.take(3)) {
        "af_" -> "US woman"; "am_" -> "US man"; "bf_" -> "UK woman"; "bm_" -> "UK man"; else -> null
    }
    val name = v.substringAfter('_').replaceFirstChar { it.uppercase() }
    return if (who != null) "$name ($who)" else v
}

private const val BARS = 28
