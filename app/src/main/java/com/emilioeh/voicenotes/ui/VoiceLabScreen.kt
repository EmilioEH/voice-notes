package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.ai.VoiceSpecs
import com.emilioeh.voicenotes.ai.VoiceTake
import com.emilioeh.voicenotes.ai.prettyVoiceName
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.ModelManager.Companion.formatBytes
import kotlin.math.roundToInt

private enum class Passage(val label: String) { STORY("Story"), MEETING("Meeting notes"), OWN("Your text") }

/** Compare on-device read-aloud voices on the same passage. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceLabScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val mm = vm.core.models
    val lab = vm.core.voiceLab
    val all by mm.models.collectAsStateWithLifecycle()
    val installed by mm.installed.collectAsStateWithLifecycle()
    val downloads by mm.downloads.collectAsStateWithLifecycle()
    val st by lab.state.collectAsStateWithLifecycle()

    val voices = remember(all) { VoiceSpecs.all.mapNotNull { s -> all.firstOrNull { it.id == s.modelId && it.kind == ModelKind.VOICE } } }
    var selectedId by remember { mutableStateOf(voices.firstOrNull()?.id) }
    val m = voices.firstOrNull { it.id == selectedId }
    val spec = m?.let { VoiceSpecs.of(it.id) }
    val presets = remember { mutableStateMapOf<String, String>() }
    var speed by remember { mutableFloatStateOf(1f) }
    var tagged by remember { mutableStateOf(true) }
    var scripted by remember { mutableStateOf(false) }
    var showScript by remember { mutableStateOf(false) }
    var passage by remember { mutableStateOf(Passage.STORY) }
    var ownText by remember { mutableStateOf("") }
    var storyText by remember { mutableStateOf(STORY) }
    var meetingText by remember { mutableStateOf(MEETING) }
    var startError by remember { mutableStateOf<String?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val licensePrefs = remember { ctx.getSharedPreferences("model_licenses", android.content.Context.MODE_PRIVATE) }
    var licenseFor by remember { mutableStateOf<com.emilioeh.voicenotes.models.ModelInfo?>(null) }
    val beginDownload: (com.emilioeh.voicenotes.models.ModelInfo) -> Unit = { v ->
        mm.clearFailure(v)
        startError = runCatching { mm.download(v) }.getOrElse { "The download couldn't start: ${it.message ?: it.javaClass.simpleName}" }
    }
    // A model with a license downloads only after the user accepts it here, themselves.
    val startDownload: (com.emilioeh.voicenotes.models.ModelInfo) -> Unit = { v ->
        if (v.license != null && !licensePrefs.getBoolean(v.id, false)) licenseFor = v else beginDownload(v)
    }
    licenseFor?.let { v ->
        val lic = v.license!!
        val uri = androidx.compose.ui.platform.LocalUriHandler.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { licenseFor = null },
            title = { Text(lic.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(lic.summary, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { uri.openUri(lic.url) }) { Text("Read the full license") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    licensePrefs.edit().putBoolean(v.id, true).apply()
                    licenseFor = null
                    beginDownload(v)
                }) { Text("I accept, download") }
            },
            dismissButton = { TextButton(onClick = { licenseFor = null }) { Text("Cancel") } },
        )
    }

    val isInstalled = m != null && m.id in installed
    val progress = m?.let { downloads[it.id] }
    val loaded = m != null && st.loadedId == m.id

    // Load the chosen voice once its files are on the phone.
    LaunchedEffect(m?.id, isInstalled) { if (m != null && isInstalled) lab.load(m) }
    // Keep the screen on while a voice downloads, so the phone doesn't sleep mid-download.
    val view = androidx.compose.ui.platform.LocalView.current
    val downloading = downloads.values.any { it.failed == null }
    // Also while a slow voice makes a reading ahead of time, so the phone doesn't sleep mid-way.
    val keepOn = downloading || (st.reading && spec?.ahead == true)
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    // Leaving the lab frees the voice's memory. Folding or unfolding the phone (or rotating it)
    // rebuilds the screen too; that isn't leaving, so the voice and the reading carry on.
    val activity = remember(view) {
        var c = view.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        c as? android.app.Activity
    }
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) lab.unload() } }

    val useTags = spec?.tags == true && tagged
    // A cloning voice (Qwen3-TTS) copies one of the readings made by the other voices.
    val copySources = st.takes.filter { it.modelId != m?.id }
    val copyChoice = m?.let { mm0 -> presets[mm0.id]?.takeIf { id -> id == "" || copySources.any { it.id.toString() == id } } }
        ?: copySources.firstOrNull { it.modelId == "kokoro-82m" }?.id?.toString() ?: copySources.firstOrNull()?.id?.toString() ?: ""
    val readPreset = when {
        m == null -> ""
        st.clonesVoice -> copyChoice
        else -> presets[m.id]?.takeIf { it in st.voices } ?: defaultPreset(m.id, st.voices)
    }
    val text = when (passage) {
        Passage.STORY -> if (useTags) storyTagged(storyText) else storyText
        Passage.MEETING -> meetingText
        Passage.OWN -> ownText
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Voice lab") }, navigationIcon = { BackButton { vm.back() } }) },
        snackbarHost = host,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Hear how each voice reads the same text. Everything runs on this phone, with no cloud voices. Each voice is downloaded once, the first time you pick it.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                voices.forEach { v ->
                    FilterChip(selected = v.id == selectedId, onClick = { selectedId = v.id }, label = { Text(v.name) })
                }
            }

            if (m != null && spec != null) {
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(m.name, style = MaterialTheme.typography.titleMedium)
                        Text(m.description, style = MaterialTheme.typography.bodySmall)
                        Text(formatBytes(m.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        when {
                            progress?.failed != null -> {
                                Text(progress.failed, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                Button(onClick = { startDownload(m) }) { Text("Try again") }
                            }
                            progress != null -> {
                                val f = progress.fraction
                                if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                                else LinearProgressIndicator(Modifier.fillMaxWidth())
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("${formatBytes(progress.downloaded)} of ${formatBytes(progress.total)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { mm.cancelDownload(m) }) { Text("Cancel") }
                                }
                                Text(
                                    progress.note ?: "Keep this screen open until it finishes. If it stops, tap Download again and it picks up where it left off.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            !isInstalled -> {
                                Button(onClick = { startDownload(m) }) { Text("Download ${formatBytes(m.sizeBytes)}") }
                                m.license?.let { Text("You'll see the ${it.name} first, to accept before it downloads.", style = MaterialTheme.typography.bodySmall) }
                                startError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            }
                            st.loading -> {
                                Text("Loading the voice. The first time can take a little while.", style = MaterialTheme.typography.bodySmall)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            loaded -> Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Ready" + (st.loadSeconds?.let { " (loaded in ${"%.1f".format(it)} s)" } ?: ""),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { lab.unload(); mm.delete(m) }) { Text("Delete download") }
                            }
                            else -> Row(verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = { lab.load(m) }) { Text("Load voice") }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { mm.delete(m) }) { Text("Delete download") }
                            }
                        }
                    }
                }

                if (loaded && st.clonesVoice) {
                    CopyPicker(copySources, copyChoice) { presets[m.id] = it }
                }
                if (loaded && st.voices.isNotEmpty()) {
                    val current = presets[m.id]?.takeIf { it in st.voices } ?: defaultPreset(m.id, st.voices)
                    PresetPicker(st.voices, current) { presets[m.id] = it }
                }
                if (spec.speedControl) {
                    Text("Speed: ${"%.2f".format(speed)}×", style = MaterialTheme.typography.titleSmall)
                    Slider(value = speed, onValueChange = { speed = (it * 20).roundToInt() / 20f }, valueRange = 0.75f..1.4f, steps = 12)
                }
                if (spec.script) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Script step", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Your summary model first marks each sentence's tone, pace and pause. The voice then reads each sentence at its own speed, mixes in a little of a matching voice, and pauses where marked. Turn it off to hear the same passage plain.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = scripted, onCheckedChange = { scripted = it })
                    }
                }
                if (spec.tags) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Act out tags", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Reads the tagged version of the story, with [laugh], [sigh] and [chuckle]. In your own text you can use: $TAG_LIST.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = tagged, onCheckedChange = { tagged = it })
                    }
                }
            }
            HorizontalDivider()

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Passage.entries.forEach { p -> FilterChip(selected = passage == p, onClick = { passage = p }, label = { Text(p.label) }) }
            }
            if (passage == Passage.STORY && useTags) {
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Turn off Act out tags to edit the story.", style = MaterialTheme.typography.labelSmall)
            } else {
                OutlinedTextField(
                    value = text,
                    onValueChange = { v ->
                        when (passage) {
                            Passage.STORY -> storyText = v
                            Passage.MEETING -> meetingText = v
                            Passage.OWN -> ownText = v
                        }
                    },
                    placeholder = { Text("Paste or type anything to hear it read") },
                    minLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (st.reading) {
                    Button(onClick = { lab.stop() }) { Text("Stop") }
                } else {
                    Button(
                        enabled = loaded && text.isNotBlank(),
                        onClick = {
                            if (m != null) lab.read(m, text, readPreset, speed, useTags, scripted = spec?.script == true && scripted)
                        },
                    ) { Text(if (spec?.ahead == true) "Make the reading" else "Read aloud") }
                }
                st.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (st.reading && st.pieces > 0) {
                LinearProgressIndicator(progress = { st.piece.toFloat() / st.pieces }, modifier = Modifier.fillMaxWidth())
            }
            if (st.script.isNotEmpty() && spec?.script == true) {
                TextButton(onClick = { showScript = !showScript }) {
                    Text(if (showScript) "Hide the script" else "Show the script (${st.script.size} sentences)")
                }
                if (showScript) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        st.script.forEachIndexed { i, line ->
                            Column {
                                Text(
                                    "${i + 1}. ${line.summary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (st.reading && st.piece == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(line.text, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            st.error?.let { e ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { lab.clearError() }) { Text("Dismiss") }
                    }
                }
            }

            if (st.takes.isNotEmpty()) {
                HorizontalDivider()
                Text("Your readings", style = MaterialTheme.typography.titleMedium)
                st.takes.forEach { t ->
                    TakeCard(t, playing = st.playingTake == t.id, onPlay = { lab.play(t) }, onStop = { lab.stop() })
                }
            }

            HorizontalDivider()
            Text("What to listen for", style = MaterialTheme.typography.titleSmall)
            Text(
                "Does it sound like a person reading, or a machine? Listen to the dialogue, the question at the end, the pauses after commas, and how it says the numbers and dates in Meeting notes. Then check the numbers on each reading: above 1× means it makes speech faster than it plays, so it could read a long article without stopping.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PresetPicker(voices: List<String>, current: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Voice", style = MaterialTheme.typography.titleSmall)
        Box {
            OutlinedButton(onClick = { open = true }) { Text(prettyPreset(current)) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                voices.forEach { v ->
                    DropdownMenuItem(text = { Text(prettyPreset(v)) }, onClick = { onPick(v); open = false })
                }
            }
        }
    }
}

@Composable
private fun CopyPicker(sources: List<VoiceTake>, current: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label: (VoiceTake) -> String = { "${it.voiceName} · ${prettyPreset(it.preset)} (${"%.0f".format(it.audioSeconds)} s)" }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Voice to copy", style = MaterialTheme.typography.titleSmall)
        Text(
            if (sources.isEmpty()) "This model has no voices of its own. Make a reading with another voice first (Kokoro or Phonon, say), then come back: it copies the voice from the first 20 seconds of that reading."
            else "This model has no voices of its own: it copies the voice from the first 20 seconds of one of your readings.",
            style = MaterialTheme.typography.bodySmall,
        )
        Box {
            OutlinedButton(onClick = { open = true }) {
                Text(sources.firstOrNull { it.id.toString() == current }?.let(label) ?: "None (a random voice)")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                sources.forEach { t -> DropdownMenuItem(text = { Text(label(t)) }, onClick = { onPick(t.id.toString()); open = false }) }
                DropdownMenuItem(text = { Text("None (a random voice)") }, onClick = { onPick(""); open = false })
            }
        }
    }
}

@Composable
private fun TakeCard(t: VoiceTake, playing: Boolean, onPlay: () -> Unit, onStop: () -> Unit) {
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${t.voiceName} · ${prettyPreset(t.preset)}" + (if (t.speed != 1f) " · ${"%.2f".format(t.speed)}×" else "") + (if (t.tagged) " · tags" else "") + (if (t.scripted) " · script" else ""),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text("“${t.passage}…”", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (playing) TextButton(onClick = onStop) { Text("Stop") } else TextButton(onClick = onPlay) { Text("Play") }
            }
            Text(
                "First sound after ${"%.1f".format(t.firstAudioSeconds)} s · ${"%.0f".format(t.audioSeconds)} s of speech made in ${"%.0f".format(t.generateSeconds)} s · ${"%.2f".format(t.speedFactor)}× real time",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun prettyPreset(v: String) = prettyVoiceName(v)

private fun defaultPreset(modelId: String, voices: List<String>): String = when (modelId) {
    "zonos3-mini" -> voices.firstOrNull { it.startsWith("Savannah_en") } ?: voices.firstOrNull { "_en" in it } ?: voices.firstOrNull()
    "kokoro-82m" -> voices.firstOrNull { it == "af_heart" } ?: voices.firstOrNull()
    "phonon-31m" -> voices.firstOrNull { it == "Zoey" } ?: voices.firstOrNull()
    else -> voices.firstOrNull()
} ?: ""

private const val TAG_LIST = "[laugh], [chuckle], [sigh], [gasp], [cough], [clear throat], [sniff], [groan], [shush], [whispering], [happy], [sarcastic], [surprised], [angry], [fear], [crying], [dramatic], [narration]"

private const val STORY = """The rain had been falling since dawn, soft and steady, the kind that makes a city sound far away. Maya stood at the window with her coffee going cold, watching the street fill with umbrellas.

Her phone buzzed. It was her brother. "Are you really doing this today?" he asked.

"I am," she said. "The movers come at nine, and the keys are already in my bag."

He laughed. "You said that last spring. And the spring before."

"This time is different." She paused, surprised by how much she meant it. "Hey... thank you. For everything this year. I don't think I could have done it without you."

For a moment he didn't say anything. Then, quietly: "Go. Get your apartment. Call me when you're in."

She set the cup down, picked up her keys, and opened the door. The air smelled like wet leaves and new beginnings.

Would the day go the way she hoped? Maybe not. But for the first time in months, she was ready to find out."""

/** The story with Chatterbox's sound tags added at a few spots; edits to the story carry over. */
private fun storyTagged(s: String): String = s
    .replace("He laughed. \"", "He laughed. [laugh] \"")
    .replace("\"Hey... thank you.", "[sigh] \"Hey... thank you.")
    .replace("\"Go. Get your apartment.", "[chuckle] \"Go. Get your apartment.")

private const val MEETING = """Here's the recap from Tuesday's planning meeting. Priya will send the revised budget by Friday, December 19th. The total came in at $48,250, about 12% under last quarter.

Dev asked whether the launch could move up to January 6th. The team agreed to decide next Monday at 10:30 AM.

Three to-dos: book the venue, confirm the caterer for 40 people, and update the slide deck before the client call on the 22nd."""
