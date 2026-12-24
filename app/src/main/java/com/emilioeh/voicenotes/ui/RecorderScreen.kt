package com.emilioeh.voicenotes.ui

import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.audio.EarbudsMic
import com.emilioeh.voicenotes.data.LiveTags
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.models.ModelManager.Companion.formatBytes
import com.emilioeh.voicenotes.work.LiveSession
import com.emilioeh.voicenotes.work.LiveState
import com.emilioeh.voicenotes.work.RecorderUiState
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The recorder, built for recording (Emilio's own layout): the time, big, with a red dot while it
 * records; the rainbow bars showing what the mic hears; the mic in use right under them, a tap to
 * switch; a few lines of the words as you talk, older ones fading out at the top; and three
 * buttons: the big red Pause where Record was on Home, Mark on the left and Stop on the right
 * (held for a moment, so a bump doesn't end the recording). Unfolded, the words get the right
 * half. Recording goes on when this screen closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecorderScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val s by RecordingService.state.collectAsStateWithLifecycle()
    val live by LiveSession.state.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val energy by animateFloatAsState(
        if (s.paused || !s.active) 0f else kotlin.math.sqrt(s.level.coerceIn(0f, 1f)),
        spring(dampingRatio = 0.6f, stiffness = 200f), label = "energy",
    )

    Box(Modifier.fillMaxSize().background(look.canvas)) {
        GlowBackdrop(
            look.speakers,
            energy = { 0.25f + 0.6f * energy },
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (look.dark) 0.75f else 0.6f },
        )
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = barColors(),
                    title = {
                        Column {
                            Text(if (s.paused) "Paused" else "Recording", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "Keeps going if you leave",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    },
                    navigationIcon = { BackButton { vm.back() } },
                )
            },
            snackbarHost = host,
        ) { pad ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
                val wide = maxWidth >= 600.dp
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.weight(0.5f).fillMaxHeight().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            Clock(s, 84.sp)
                            Voice(Modifier.height(140.dp))
                            MicAndStatus(s, live)
                            RecordButtons(s)
                        }
                        Box(Modifier.weight(0.5f).fillMaxHeight().padding(end = 16.dp)) { Words(vm, s, live, big = true) }
                    }
                } else {
                    val short = maxHeight < 640.dp
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(4.dp))
                        Clock(s, if (short) 60.sp else 76.sp)
                        Spacer(Modifier.height(12.dp))
                        Voice(Modifier.height(if (short) 64.dp else 108.dp).readableWidth())
                        Spacer(Modifier.height(14.dp))
                        MicAndStatus(s, live)
                        Box(Modifier.weight(1f).fillMaxWidth().readableWidth()) { Words(vm, s, live, big = false) }
                        RecordButtons(s, Modifier.readableWidth().padding(bottom = 20.dp, top = 8.dp))
                    }
                }
            }
        }
    }
}

/** How long sound can go on with no words heard before the screen says so. */
private const val NO_WORDS_MS = 20_000L
/** New words that arrive together glide in over about this long. */
private const val WORD_GLIDE_MS = 240L
/** How long Stop is held to end the recording. */
private const val HOLD_MS = 700

// ------------------------------------------------------------------ time, voice and mic

/** The time so far, big, with a red dot that pulses while recording (grey and still when paused). */
@Composable
private fun Clock(s: RecorderUiState, size: TextUnit) {
    val pulse by rememberInfiniteTransition(label = "rec").animateFloat(
        1f, 0.35f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "recDot",
    )
    val recording = s.active && !s.paused
    val red = recRed()
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Box(
            Modifier.size(14.dp).graphicsLayer { alpha = if (recording) pulse else 1f }
                .background(if (recording) red else grey, CircleShape)
                .testTag("record-dot"),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            formatDuration(s.elapsedMs),
            style = MaterialTheme.typography.displayLarge.copy(fontSize = size, lineHeight = size * 1.05f),
            maxLines = 1,
            modifier = Modifier.testTag("record-time"),
        )
        Spacer(Modifier.width(28.dp))
    }
}

@Composable
private fun recRed(): Color = if (LocalLook.current.dark) Color(0xFFFF5A5A) else Color(0xFFE23A3A)

/** The rainbow bars: what the mic hears right now, with quiet dots trailing off. */
@Composable
private fun Voice(modifier: Modifier) {
    DotsVoice(
        { val c = RecordingService.state.value; if (c.paused || !c.active) 0f else kotlin.math.sqrt(c.level.coerceIn(0f, 1f)) },
        modifier.fillMaxWidth().padding(horizontal = 24.dp),
    )
}

/**
 * The mic in use, right under the bars that show what it hears: a tap lists the mics that can
 * record (the phone, and earbuds or a car when one is connected). Under it, a line when something
 * needs a look: paused, or sound with no words in it for a while.
 */
@Composable
private fun MicAndStatus(s: RecorderUiState, live: LiveState) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var other by remember { mutableStateOf<String?>(null) }
    val current = s.mic.ifEmpty { EarbudsMic.PHONE }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            val source = remember { MutableInteractionSource() }
            Surface(
                onClick = {
                    other = ctx.getSystemService(AudioManager::class.java)?.let { EarbudsMic.available(it) }
                    open = true
                },
                interactionSource = source,
                enabled = s.active,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.squish(source).testTag("record-mic")
                    .semantics { contentDescription = "Recording from $current. Tap to switch the microphone." },
            ) {
                Row(Modifier.padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_mic), null,
                        tint = if (LocalLook.current.dark) NightGlow.Mint else Confetti.Mint, modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(current, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
                    Spacer(Modifier.width(6.dp))
                    Chevron(open)
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Text(
                    "Record from",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                for (c in listOfNotNull(EarbudsMic.PHONE, other)) {
                    DropdownMenuItem(
                        text = { Text(c) },
                        leadingIcon = { IconRes(R.drawable.ic_mic, null, Modifier.size(20.dp)) },
                        trailingIcon = { if (c == current) Text("✓", style = MaterialTheme.typography.titleMedium) },
                        onClick = {
                            open = false
                            if (c != current) {
                                RecordingService.send(
                                    ctx, RecordingService.ACTION_MIC,
                                    text = if (c == EarbudsMic.PHONE) RecordingService.MIC_PHONE else RecordingService.MIC_EARBUDS,
                                )
                            }
                        },
                        modifier = Modifier.testTag("mic-choice"),
                    )
                }
                if (other == null) {
                    Text(
                        "Connect earbuds to record from them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 240.dp),
                    )
                }
            }
        }
        // Sound with no words in it for a while: the mic may be covered, far away or the wrong one.
        val loudness = remember { FloatArray(50) }
        var loud by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            var i = 0
            while (true) {
                val cur = RecordingService.state.value
                loudness[i++ % loudness.size] = if (cur.paused) 0f else cur.level
                loud = loudness.average() > 0.05
                delay(100)
            }
        }
        val noWords = live.words && !live.loading && s.active && !s.paused && loud &&
            s.elapsedMs - maxOf(live.lastWordAtMs, 0L) > NO_WORDS_MS
        val status = when {
            s.paused -> "Paused. Nothing is recorded until you resume."
            noWords -> "I can hear sound but no words. Try moving closer, or switch the mic."
            live.behind -> "Live text is running behind on this phone. It catches up, and the next recording uses a lighter version."
            live.error != null -> live.error
            else -> null
        }
        AnimatedVisibility(status != null) {
            Text(
                status ?: "",
                style = MaterialTheme.typography.bodyMedium,
                color = if (noWords) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp, start = 24.dp, end = 24.dp).testTag("record-status"),
            )
        }
    }
}

@Composable
private fun Chevron(up: Boolean) {
    val c = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(14.dp)) {
        val w = size.width
        val h = size.height
        val y0 = if (up) h * 0.65f else h * 0.35f
        val y1 = if (up) h * 0.35f else h * 0.65f
        drawLine(c, Offset(w * 0.15f, y0), Offset(w * 0.5f, y1), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(c, Offset(w * 0.5f, y1), Offset(w * 0.85f, y0), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    }
}

// ------------------------------------------------------------------ the words so far

/**
 * The words as you talk: one paragraph per speaker turn (a short pause doesn't cut it), the
 * speaker's name when it changes, words worth a check underlined, a to-do or decision tag, and the
 * newest word faded until it settles. Older lines fade out at the top. It follows the newest words;
 * after you scroll it waits a few seconds, and "Back to now" brings it back.
 */
@Composable
private fun Words(vm: AppViewModel, s: RecorderUiState, live: LiveState, big: Boolean) {
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val downloads by vm.core.models.downloads.collectAsStateWithLifecycle()
    val liveModel = remember { vm.core.models.byId(ModelCatalog.LIVE_ID) }
    val hasModel = liveModel != null && (liveModel.id in installed || ModelCatalog.LIVE_FALLBACK_ID in installed)

    if (!live.words && live.lines.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                !settings.liveText -> RecHint("Live text is off. Turn it on in Models and settings to see your words as you talk.")
                !hasModel && liveModel != null -> Panel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("See your words as you talk", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "A one-time download of about ${formatBytes(liveModel.sizeBytes)}. It runs on your phone and starts with your next recording.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val p = downloads[liveModel.id]
                        if (p != null && p.failed == null) {
                            val frac = if (p.total > 0) p.downloaded.toFloat() / p.total else 0f
                            LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                            Text("Downloading… ${(frac * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                        } else {
                            Button(onClick = { vm.core.models.download(liveModel)?.let { vm.message(it) } }, modifier = Modifier.testTag("get-live-text")) {
                                Text("Download live text")
                            }
                        }
                    }
                }
                hasModel -> RecHint("Live text starts with your next recording.")
                else -> RecHint("Keeps recording with the screen off. Your marks are saved with the recording.")
            }
        }
        return
    }

    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var touchedAt by remember { mutableLongStateOf(0L) }
    val rows = remember(live.lines, live.tail, s.bookmarks, s.notes) { rowsOf(live, s) }
    LaunchedEffect(rows.size, rows.lastOrNull()?.text, live.tail) {
        if (rows.isEmpty()) return@LaunchedEffect
        val wait = 4_000 - (System.currentTimeMillis() - touchedAt)
        if (wait > 0) delay(wait)
        list.animateScrollToItem(rows.size - 1, scrollOffset = Int.MAX_VALUE / 2)
    }
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touchedAt = System.currentTimeMillis()
            }
        },
    ) {
        if (rows.isEmpty()) {
            RecHint(
                if (live.loading) "Getting live text ready…" else "Your words show up here as you talk.",
                Modifier.align(Alignment.Center).padding(20.dp),
            )
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag("live-text")
                // Older lines fade out at the top, over whatever is behind them (the glow).
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val edge = size.height * if (big) 0.12f else 0.32f
                    drawRect(
                        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.25f), 1f to Color.Black, startY = 0f, endY = edge),
                        size = Size(size.width, edge),
                        blendMode = BlendMode.DstIn,
                    )
                },
            contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = if (big) 24.dp else 36.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(rows, key = { it.key }) { r -> LiveLineRow(r, big) }
        }
        AnimatedVisibility(
            visible = !atEnd && rows.isNotEmpty(),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
        ) {
            val look = LocalLook.current
            Surface(
                onClick = { touchedAt = 0L; scope.launch { list.animateScrollToItem(rows.size - 1, scrollOffset = Int.MAX_VALUE / 2) } },
                shape = CircleShape,
                color = look.action,
                contentColor = look.onAction,
                modifier = Modifier.testTag("back-to-now"),
            ) {
                Text("Back to now", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }
    }
}

/** One row of the live text: a speaker's name, a paragraph or a marked moment. */
internal data class LiveRow(
    val key: String,
    val kind: Kind,
    val text: String = "",
    val speaker: Int = -1,
    val tag: LiveTags.Tag? = null,
    val unsure: List<IntRange> = emptyList(),
    val atMs: Long = 0,
    /** The newest word, faded, after the last paragraph. */
    val tail: String = "",
) {
    enum class Kind { SPEAKER, LINE, NOW, MARK }
}

internal fun rowsOf(live: LiveState, s: RecorderUiState): List<LiveRow> {
    val out = ArrayList<LiveRow>()
    val marks = s.bookmarks.sorted().toMutableList()
    val keys = HashSet<String>()
    fun add(r: LiveRow) {
        // Keys must be unique in the list; two lines can start at the same moment.
        var k = r.key
        var n = 1
        while (!keys.add(k)) k = r.key + "-" + n++
        out += r.copy(key = k)
    }
    var lastSpeaker = Int.MIN_VALUE
    fun marksBefore(t: Long) {
        while (marks.isNotEmpty() && marks.first() <= t) {
            val at = marks.removeAt(0)
            add(LiveRow("m$at", LiveRow.Kind.MARK, s.notes[at].orEmpty(), atMs = at))
        }
    }
    val lines = live.lines
    for ((i, l) in lines.withIndex()) {
        marksBefore(l.startMs)
        if (l.speaker >= 0 && l.speaker != lastSpeaker) add(LiveRow("s${l.startMs}", LiveRow.Kind.SPEAKER, speaker = l.speaker))
        if (l.speaker >= 0) lastSpeaker = l.speaker
        val last = i == lines.size - 1
        add(
            LiveRow(
                "l${l.startMs}", if (last) LiveRow.Kind.NOW else LiveRow.Kind.LINE,
                l.text, l.speaker, l.tag, l.unsure, l.startMs, tail = if (last) live.tail else "",
            ),
        )
    }
    if (lines.isEmpty() && live.tail.isNotBlank()) add(LiveRow("now", LiveRow.Kind.NOW, "", tail = live.tail))
    marksBefore(Long.MAX_VALUE)
    return out
}

@Composable
private fun LiveLineRow(r: LiveRow, big: Boolean) {
    val look = LocalLook.current
    when (r.kind) {
        LiveRow.Kind.SPEAKER -> Text(
            "Speaker ${r.speaker + 1}",
            style = MaterialTheme.typography.titleSmall,
            color = speakerColor(r.speaker),
            modifier = Modifier.padding(top = 6.dp).testTag("live-speaker"),
        )
        LiveRow.Kind.MARK -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("live-mark")) {
            val tint = if (look.dark) NightGlow.Peach else Confetti.Coral
            Icon(painterResource(R.drawable.ic_bookmark), "Marked moment", tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(formatDuration(r.atMs) + "  " + r.text.ifBlank { "Marked" }, style = MaterialTheme.typography.labelLarge, color = tint)
        }
        else -> {
            val ink = MaterialTheme.colorScheme.onSurface
            val faded = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
            val underline = look.action
            val full = if (r.tail.isBlank()) r.text else if (r.text.isEmpty()) r.tail else r.text + " " + r.tail
            // New words glide in one at a time, even when the model hands over a few at once. The
            // words still to come keep their place (drawn clear), so the lines don't jump.
            var shownLen by remember { mutableIntStateOf(full.length) }
            var fromLen by remember { mutableIntStateOf(full.length) }
            val fade = remember { Animatable(1f) }
            LaunchedEffect(full) {
                if (shownLen > full.length) shownLen = full.length
                while (shownLen < full.length) {
                    val next = full.indexOf(' ', shownLen + 1).let { if (it < 0) full.length else it }
                    val left = full.substring(shownLen).count { it == ' ' } + 1
                    delay((WORD_GLIDE_MS / left).coerceIn(30L, 90L))
                    fromLen = shownLen
                    shownLen = next
                    fade.snapTo(0f)
                    launch { fade.animateTo(1f, tween(180)) }
                }
                fromLen = shownLen
            }
            val tailAt = full.length - r.tail.length
            val text = buildAnnotatedString {
                append(full)
                for (u in r.unsure) {
                    if (u.first >= 0 && u.last < r.text.length && u.last >= u.first) {
                        addStyle(SpanStyle(textDecoration = TextDecoration.Underline, color = underline), u.first, u.last + 1)
                    }
                }
                if (r.tail.isNotBlank()) addStyle(SpanStyle(color = faded), tailAt, full.length)
                val upTo = shownLen.coerceIn(0, full.length)
                val from = fromLen.coerceIn(0, upTo)
                if (from < upTo && fade.value < 1f) {
                    val base = if (from >= tailAt && r.tail.isNotBlank()) faded else ink
                    addStyle(SpanStyle(color = base.copy(alpha = base.alpha * fade.value)), from, upTo)
                }
                if (upTo < full.length) addStyle(SpanStyle(color = Color.Transparent), upTo, full.length)
            }
            Column(Modifier.fillMaxWidth().testTag(if (r.kind == LiveRow.Kind.NOW) "live-now" else "live-line")) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = if (big) 20.sp else 19.sp, lineHeight = if (big) 30.sp else 28.sp),
                    color = ink,
                )
                r.tag?.let { TagChip(it, Modifier.padding(top = 6.dp)) }
            }
        }
    }
}

@Composable
private fun TagChip(tag: LiveTags.Tag, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    val c = if (tag == LiveTags.Tag.TODO) look.speakers[1 % look.speakers.size] else look.speakers[2 % look.speakers.size]
    Surface(
        shape = CircleShape, color = c.copy(alpha = 0.24f), contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.testTag("tag-${tag.name.lowercase()}"),
    ) {
        Text(tag.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
    }
}

// ------------------------------------------------------------------ the buttons

/** Mark on the left, the big red Pause in the middle (where Record was), Stop on the right. */
@Composable
private fun RecordButtons(s: RecorderUiState, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val look = LocalLook.current
    val big = 96.dp
    val small = 64.dp
    var hint by remember { mutableStateOf(false) }
    LaunchedEffect(hint) { if (hint) { delay(2_500); hint = false } }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Slot("Mark", big) {
            SmallRound(R.drawable.ic_bookmark, "Mark this moment", small, s.active, "record-mark") {
                RecordingService.send(ctx, RecordingService.ACTION_BOOKMARK)
            }
        }
        Slot(if (s.paused) "Resume" else "Pause", big) {
            RoundButton(
                if (s.paused) R.drawable.ic_play else R.drawable.ic_pause,
                if (s.paused) "Resume" else "Pause",
                big, if (s.paused) look.action else pauseRed(), Color.White, enabled = s.active, tag = "record-pause",
            ) { RecordingService.send(ctx, if (s.paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE) }
        }
        Slot(if (hint) "Keep holding" else "Hold to stop", big, warn = hint) {
            HoldToStop(small, s.active, onShortTap = { hint = true }) { RecordingService.send(ctx, RecordingService.ACTION_STOP) }
        }
    }
}

@Composable
private fun pauseRed(): Color = if (LocalLook.current.dark) Color(0xFFAE3640) else Color(0xFFD23C3E)

/**
 * A button over its label: the three share the row evenly, and all three labels sit on one line
 * whatever the button's size.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.Slot(label: String, height: Dp, warn: Boolean = false, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
        Box(Modifier.height(height), contentAlignment = Alignment.Center) { content() }
        Spacer(Modifier.height(8.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Stop, held for a moment: a ring fills while it's held, and the recording ends when it's full,
 * so a bump in a pocket doesn't end it. A short tap says to keep holding. Screen readers get a
 * plain Stop action.
 */
@Composable
private fun HoldToStop(size: Dp, enabled: Boolean, onShortTap: () -> Unit, onStop: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val ring = recRed()
    val bg = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (enabled) 1f else 0.5f)
    val ink = MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        Modifier.size(size + 10.dp)
            .testTag("record-stop")
            .semantics {
                contentDescription = "Stop and save. Hold to stop."
                if (enabled) onClick(label = "Stop and save") { onStop(); true }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    var done = false
                    val job = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                        done = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStop()
                    }
                    tryAwaitRelease()
                    if (!done) {
                        job.cancel()
                        scope.launch { progress.animateTo(0f, tween(200)) }
                        onShortTap()
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).background(bg, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_stop), null, tint = ink, modifier = Modifier.size(size * 0.4f))
        }
        Canvas(Modifier.size(size + 10.dp)) {
            val p = progress.value
            if (p > 0f) {
                val w = 3.dp.toPx()
                drawArc(
                    ring, -90f, 360f * p, useCenter = false,
                    topLeft = Offset(w / 2, w / 2), size = Size(this.size.width - w, this.size.height - w),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
private fun RecHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier.widthIn(max = 520.dp),
    )
}
