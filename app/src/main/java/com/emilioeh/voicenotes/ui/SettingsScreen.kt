package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.ai.WhisperNative
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.listen.Voices
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.SpeechEngine
import com.emilioeh.voicenotes.usb.NotraImport
import kotlin.math.roundToInt

/** The pages of Settings. The first six are on the list; the others open from one of them. */
enum class SettingsPart(val title: String, val icon: Int) {
    LOOK("Look", R.drawable.ic_look),
    RECORDING("Recording", R.drawable.ic_mic),
    LISTENING("Listening", R.drawable.ic_headphones),
    FOLDER("Your folder", R.drawable.ic_folder),
    MODELS("Models", R.drawable.ic_download),
    ADVANCED("Advanced", R.drawable.ic_tune),
    PEOPLE("Voices it knows", R.drawable.ic_mic),
    NOTRA("BOYA Notra", R.drawable.ic_mic),
    OTHER_MODELS("Try other models", R.drawable.ic_download);

    companion object { val listed = listOf(LOOK, RECORDING, LISTENING, FOLDER, MODELS, ADVANCED) }
}

/** Settings: one short list, each row saying how it's set now and opening its own page. */
@Composable
fun SettingsScreen(vm: AppViewModel, host: @Composable () -> Unit) = SettingsFrame(vm, "Settings", host) {
    val colors = LocalLook.current.speakers
    SettingsGroup {
        SettingsPart.listed.forEachIndexed { i, p ->
            if (i > 0) RowLine()
            SettingRow(p.title, nowOf(vm, p), "settings-" + p.name.lowercase(), onClick = { vm.navigate(Screen.SettingsPage(p)) }, start = { IconSpot(p.icon, colors[i % colors.size]) })
        }
    }
}

/** How a page is set now, in a few words. */
@Composable
private fun nowOf(vm: AppViewModel, p: SettingsPart): String? {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    return when (p) {
        SettingsPart.LOOK -> s.theme.label
        SettingsPart.RECORDING -> (if (s.liveText) "Live text on" else "Live text off") + (if (s.autoProcess) ", notes made automatically" else ", notes when you ask")
        SettingsPart.LISTENING -> {
            val l by vm.core.listener.state.collectAsStateWithLifecycle()
            val added by vm.core.shelf.added.collectAsStateWithLifecycle()
            val tones by vm.core.listener.tones.collectAsStateWithLifecycle()
            val name = remember(l.voice, added) { Voices.byId(l.voice)?.name }
            listOfNotNull(name?.let { it + if (tones) ", with feeling" else "" }, s.sleepTimer.takeIf { it != 0 }?.let { "sleep timer " + sleepLabel(it).lowercase() }).joinToString(", ")
        }
        SettingsPart.FOLDER -> {
            val m by vm.core.mirror.state.collectAsStateWithLifecycle()
            when {
                s.storageUri == null -> "Not saving to a folder yet"
                m.error != null -> "Not everything is saved"
                m.working -> "Saving"
                else -> "Everything is saved by itself"
            }
        }
        SettingsPart.MODELS -> modelsNow(vm)
        SettingsPart.ADVANCED -> "Fine tuning and fixing"
        else -> null
    }
}

@Composable
fun SettingsPageScreen(vm: AppViewModel, page: SettingsPart, at: ModelKind?, host: @Composable () -> Unit, actions: AppActions) =
    SettingsFrame(vm, page.title, host) {
        when (page) {
            SettingsPart.LOOK -> LookPage(vm)
            SettingsPart.RECORDING -> RecordingPage(vm)
            SettingsPart.LISTENING -> ListeningPage(vm)
            SettingsPart.FOLDER -> FolderPage(vm, actions)
            SettingsPart.MODELS -> ModelsPage(vm, at)
            SettingsPart.ADVANCED -> AdvancedPage(vm)
            SettingsPart.PEOPLE -> PeoplePage(vm)
            SettingsPart.NOTRA -> NotraPage(vm, actions)
            SettingsPart.OTHER_MODELS -> OtherModelsPage(vm, at)
        }
    }

// ------------------------------------------------------------------ look

@Composable
private fun LookPage(vm: AppViewModel) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    SettingsGroup {
        Column(Modifier.selectableGroup()) {
            Theme.entries.forEachIndexed { i, t ->
                if (i > 0) RowLine()
                Row(
                    Modifier.fillMaxWidth().selectable(t == s.theme, role = Role.RadioButton) { vm.core.settings.update { copy(theme = t) } }
                        .heightIn(min = 76.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag("theme-" + t.key),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemeSwatch(t)
                    Spacer(Modifier.width(14.dp))
                    RowWords(
                        t.label,
                        when (t) {
                            Theme.PHONE -> "Light or dark, whichever your phone is on"
                            Theme.LIGHT -> "Cream and bright colors"
                            Theme.DARK -> "Night colors with the drifting glow"
                            Theme.OLED -> "True black, no glow"
                        },
                        Modifier.weight(1f),
                    )
                    RadioButton(selected = t == s.theme, onClick = null, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}

/** A small picture of a theme: its background with a few voice bars on it. */
@Composable
private fun ThemeSwatch(t: Theme) {
    val shape = RoundedCornerShape(16.dp)
    Canvas(Modifier.size(64.dp, 52.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)) {
        val light = listOf(Confetti.Coral, Confetti.Sunshine, Confetti.Violet, Confetti.Mint, Confetti.Sky)
        val night = listOf(NightGlow.Peach, NightGlow.Rose, NightGlow.Lavender, NightGlow.Mint, NightGlow.Sky)
        when (t) {
            Theme.LIGHT -> bars(Confetti.Cream, light)
            Theme.DARK -> bars(NightGlow.Night, night, glow = true)
            Theme.OLED -> bars(Color.Black, night)
            Theme.PHONE -> {
                bars(Confetti.Cream, light)
                clipRect(left = size.width / 2) { bars(NightGlow.Night, night, glow = true) }
            }
        }
    }
}

private fun DrawScope.bars(ground: Color, colors: List<Color>, glow: Boolean = false) {
    drawRect(ground)
    if (glow) listOf(Offset(size.width * 0.1f, 0f) to NightGlow.Lavender, Offset(size.width, size.height) to NightGlow.Mint).forEach { (at, c) ->
        drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.45f), Color.Transparent), at, size.width * 0.6f), size.width * 0.6f, at)
    }
    val w = 5.dp.toPx()
    val gap = 4.dp.toPx()
    val left = (size.width - 5 * w - 4 * gap) / 2
    listOf(0.28f, 0.58f, 0.42f, 0.66f, 0.34f).forEachIndexed { i, h ->
        drawRoundRect(colors[i], Offset(left + i * (w + gap), size.height * (1 - h) / 2), Size(w, size.height * h), CornerRadius(w / 2))
    }
}

// ------------------------------------------------------------------ recording

@Composable
private fun RecordingPage(vm: AppViewModel) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    val set = vm.core.settings
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val speech = remember(installed, s) { vm.core.models.selected(ModelKind.WHISPER) }

    SettingsGroup("While you record") {
        SwitchRow(
            "Live text",
            "Shows your words as you talk, and has the transcript ready when you stop." +
                if (speech?.engine == SpeechEngine.WHISPER_CPP) " It needs Parakeet to turn speech into text. You can pick that under Models." else "",
            s.liveText, "live-text-switch",
        ) { c -> set.update { copy(liveText = c) } }
        if (s.liveText) NeedsModel(vm, ModelKind.LIVE)
    }
    SettingsGroup("When you stop") {
        SwitchRow("Make notes automatically", "The transcript, a summary, to-dos and a title, without asking.", s.autoProcess, "auto-notes-switch") { c -> set.update { copy(autoProcess = c) } }
        RowLine()
        SwitchRow("Say who said what", "Labels each person in the transcript. You can name them on each recording.", s.speakerLabels, "speakers-switch") { c -> set.update { copy(speakerLabels = c) } }
        if (s.speakerLabels) NeedsModel(vm, ModelKind.SPEAKER)
        RowLine()
        ChipsRow(
            "People who usually talk", null,
            listOf(0 to "App decides") + (2..6).map { it to "$it" }, s.speakerCount, "people-count",
        ) { n -> set.update { copy(speakerCount = n) } }
        RowLine()
        val people = remember { vm.core.voiceprints.all().size }
        SettingRow(
            "Voices it knows",
            when (people) { 0 -> "Nobody yet"; 1 -> "1 person"; else -> "$people people" },
            "settings-people", onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.PEOPLE)) },
        )
    }
    SettingsGroup("Where it comes from") {
        LanguageRow(vm, speech?.engine == SpeechEngine.SHERPA_NEMO)
        RowLine()
        SettingRow(
            "BOYA Notra", if (s.notraUri == null) "Bring in its recordings over USB" else "Set up",
            "settings-notra", onClick = { vm.navigate(Screen.SettingsPage(SettingsPart.NOTRA)) },
        )
    }
}

@Composable
private fun LanguageRow(vm: AppViewModel, hearsItself: Boolean) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val now = LANGUAGES.firstOrNull { it.first == s.language }?.second ?: s.language
    Box {
        SettingRow(
            "Spoken language",
            if (hearsItself) "$now. Only Whisper models use this; yours hears the language by itself." else now,
            "settings-language", onClick = { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LANGUAGES.forEach { (code, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; vm.core.settings.update { copy(language = code) } })
            }
        }
    }
}

/** People whose voice the app knows, from names the user gave. Each can be forgotten. */
@Composable
private fun PeoplePage(vm: AppViewModel) {
    var tick by remember { mutableIntStateOf(0) }
    val people = remember(tick) { vm.core.voiceprints.all().sortedBy { it.name.lowercase() } }
    Text(
        if (people.isEmpty()) "When you name a speaker, the app learns their voice and labels them in later recordings. It’s kept only on this phone."
        else "New recordings label these people by their voice. It’s kept only on this phone.",
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp),
    )
    if (people.isNotEmpty()) SettingsGroup {
        people.forEachIndexed { i, p ->
            if (i > 0) RowLine()
            SettingRow(p.name, if (p.recordings == 1) "Learned from 1 recording" else "Learned from ${p.recordings} recordings", "person-${p.name}") {
                TextButton(onClick = { vm.core.voiceprints.forget(p.name); tick++ }) { Text("Forget") }
            }
        }
    }
}

// ------------------------------------------------------------------ listening

@Composable
private fun ListeningPage(vm: AppViewModel) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    val l by vm.core.listener.state.collectAsStateWithLifecycle()
    val added by vm.core.shelf.added.collectAsStateWithLifecycle()
    val tones by vm.core.listener.tones.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val canFeel = remember(installed) { vm.core.jobs.aloudModel != null }
    val voice = remember(l.voice, added) { Voices.byId(l.voice) }
    var picking by remember { mutableStateOf(false) }
    SettingsGroup("Who reads to you") {
        NeedsModel(vm, ModelKind.VOICE, line = false)
        SettingRow(voice?.name ?: "Pick a voice", voice?.line, "pick-voice", onClick = { picking = true }, start = { VoiceDot(42.dp) }) {
            Text("Change", style = MaterialTheme.typography.labelLarge, color = homeInk.accent)
        }
        RowLine()
        SwitchRow(
            "Read with feeling",
            if (canFeel) "Works out how each line should sound while your phone charges." else "Needs Gemma 4 E2B. You can get it under Models.",
            tones, "tones-switch",
        ) { vm.core.listener.setTones(it) }
    }
    SettingsGroup("Headphones") {
        SettingRow("One tap", "Pauses, or goes on", "taps-one")
        RowLine()
        SettingRow("Two taps", "Highlight the line you just heard, with a soft tick", "taps-two")
        RowLine()
        SettingRow("Three taps", "Go back 15 seconds", "taps-three")
    }
    SettingsGroup("Falling asleep") {
        ChipsRow(
            "Usual sleep timer",
            "Starts by itself when you press play, and fades out slowly at the end. You can change it or turn it off in the player.",
            listOf(0 to "Off") + SleepChoices.map { it to sleepLabel(it) } + (Settings.SLEEP_CHAPTER to sleepLabel(Settings.SLEEP_CHAPTER)), s.sleepTimer, "usual-sleep",
        ) { n -> vm.core.settings.update { copy(sleepTimer = n) } }
    }
    if (picking) VoiceSheet(vm.core.listener) { picking = false }
}

// ------------------------------------------------------------------ advanced

@Composable
private fun AdvancedPage(vm: AppViewModel) {
    val s by vm.core.settings.values.collectAsStateWithLifecycle()
    val set = vm.core.settings
    val ctx = LocalContext.current
    val cores = Runtime.getRuntime().availableProcessors()
    var usb by remember { mutableStateOf<String?>(null) }

    SettingsGroup("Fine tuning") {
        SliderRow(
            "Processing threads: ${s.threads}", "More can be faster but makes the phone warmer. Yours has $cores cores, and ${set.defaultThreads} is a good start.",
            s.threads.toFloat(), 1f..cores.coerceAtLeast(2).toFloat(), (cores - 2).coerceAtLeast(0), "threads",
        ) { v -> set.update { copy(threads = v.roundToInt()) } }
        RowLine()
        ChipsRow(
            "Summary memory", "How much text the summary model reads at once. More uses more of the phone’s memory.",
            listOf(4096, 8192, 16384).map { it to "${it / 1024}K" }, s.contextSize, "context",
        ) { n -> set.update { copy(contextSize = n) } }
        RowLine()
        SliderRow(
            "Summary creativity: ${"%.1f".format(s.temperature)}", "Lower stays closer to what was said. 0.3 is a good start.",
            s.temperature, 0f..1f, 9, "creativity",
        ) { v -> set.update { copy(temperature = (v * 10).roundToInt() / 10f) } }
        RowLine()
        SwitchRow("Extra careful transcripts", "A little more accurate, and noticeably slower.", s.accurateTranscription, "careful-switch") { c -> set.update { copy(accurateTranscription = c) } }
    }
    SettingsGroup("Testing and fixing") {
        SettingRow("Compare speech models", "How fast each transcript was made, and how hard the phone worked", "settings-runs", onClick = { vm.navigate(Screen.Runs) })
        RowLine()
        SettingRow("Search test", "Search everything by meaning, with its scores", "menuSearchTest", onClick = { vm.navigate(Screen.SearchTest) })
        RowLine()
        SettingRow("USB check", "Shows what your phone sees over USB, for when the Notra doesn’t show up", "usb-check", onClick = { usb = NotraImport.usbReport(ctx) }, arrow = false)
        usb?.let { report ->
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                SelectionContainer { Text(report, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                TextButton(onClick = { copyToClipboard(ctx, "USB check", report); vm.message("Copied the USB check") }) { Text("Copy") }
            }
        }
        RowLine()
        SettingRow("Copy the engine log", "To send along when something goes wrong", "copy-log", arrow = false, onClick = {
            copyToClipboard(ctx, "Vox Motif diagnostics", CrashReporter.diagnostics(ctx))
            vm.message("Copied the engine log")
        })
    }
    val info = remember { runCatching { WhisperNative.nativeSystemInfo() }.getOrElse { "Engine not loaded: ${it.message}" } }
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty() }
    SettingsGroup("About") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Vox Motif $version".trim(), style = MaterialTheme.typography.titleMedium)
            Text(
                "Your recordings, notes and reading stay on this phone and in the folder you picked. It goes online to download models and voices, to open links you add, and to look up short general claims for fact checks.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Word meanings: Open English WordNet, made from Princeton WordNet, under CC BY 4.0. Shortened for the app.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Engine: $info", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SliderRow(title: String, text: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, tag: String, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        RowWords(title, text)
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps, modifier = Modifier.testTag(tag))
    }
}
