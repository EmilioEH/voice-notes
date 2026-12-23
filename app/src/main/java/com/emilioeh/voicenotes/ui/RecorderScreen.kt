package com.emilioeh.voicenotes.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.audio.EarbudsMic
import com.emilioeh.voicenotes.data.LiveTags
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.models.ModelManager.Companion.formatBytes
import com.emilioeh.voicenotes.work.LiveLine
import com.emilioeh.voicenotes.work.LiveSession
import com.emilioeh.voicenotes.work.LiveState
import com.emilioeh.voicenotes.work.RecorderUiState
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The recorder, laid out like the listening player but pointed at the mic: the bars are your
 * voice, the big word is the last one said, and the panel shows the words as you talk (the
 * finished transcript a piece at a time, the live draft after it). The round target at bottom
 * left switches to focus mode: bars, word and big buttons only, for walking or driving.
 * Recording goes on when this screen closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecorderScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val s by RecordingService.state.collectAsStateWithLifecycle()
    val live by LiveSession.state.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val prefs = remember { ctx.getSharedPreferences("record", Context.MODE_PRIVATE) }
    val haptics = LocalHapticFeedback.current

    // Opens on the transcript the first time, then the way it was left.
    var focus by rememberSaveable { mutableStateOf(prefs.getBoolean(PREF_FOCUS, false)) }
    val wave = remember { Animatable(1f) }
    var waveFrom by remember { mutableStateOf(Offset.Zero) }
    var waveIn by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    fun setFocus(on: Boolean) {
        if (on == focus) return
        focus = on
        prefs.edit().putBoolean(PREF_FOCUS, on).apply()
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        waveIn = on
        scope.launch { wave.snapTo(0f); wave.animateTo(1f, tween(if (on) 900 else 600, easing = FastOutSlowInEasing)) }
    }
    BackHandler(enabled = focus) { setFocus(false) }

    var outlineOpen by remember { mutableStateOf(false) }
    var noteOpen by remember { mutableStateOf(false) }
    val f by animateFloatAsState(if (focus) 1f else 0f, tween(650, easing = FastOutSlowInEasing), label = "focus")
    val energy by animateFloatAsState(
        if (s.paused || !s.active) 0f else kotlin.math.sqrt(s.level.coerceIn(0f, 1f)),
        spring(dampingRatio = 0.6f, stiffness = 200f), label = "energy",
    )
    val accent = look.speakers.first()
    val focusCanvas = lerp(look.canvas, accent, if (look.dark) 0.16f else 0.12f)
    val roomy = LocalConfiguration.current.screenWidthDp >= 360

    Box(Modifier.fillMaxSize().background(lerp(look.canvas, focusCanvas, f))) {
        GlowBackdrop(
            look.speakers,
            energy = { 0.2f + 0.8f * energy * (0.4f + 0.6f * f) },
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = (if (look.dark) 0.55f else 0.35f) + 0.45f * f },
        )
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = barColors(),
                    title = { Text(if (s.paused) "Paused" else "Recording", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { BackButton { if (focus) setFocus(false) else vm.back() } },
                    actions = { RecordOutlinePill(live, s, big = f, words = roomy) { outlineOpen = true } },
                )
            },
            snackbarHost = host,
        ) { pad ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
                val wide = maxWidth >= 600.dp && maxWidth > maxHeight
                if (wide) {
                    val half = maxWidth / 2
                    Row(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            RecordHeader(s, live, f, Modifier.weight(1f).widthIn(max = 640.dp))
                            RecordControls(s, live, f, focus, { setFocus(!focus) }, { waveFrom = it }, { noteOpen = true }, Modifier.widthIn(max = 560.dp))
                        }
                        AnimatedVisibility(
                            visible = !focus,
                            enter = fadeIn(tween(400)) + expandHorizontally(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)),
                            exit = fadeOut(tween(250)) + shrinkHorizontally(tween(450, easing = FastOutSlowInEasing)),
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
                                modifier = Modifier.width(half).fillMaxHeight(),
                            ) { LivePane(vm, s, live) }
                        }
                    }
                } else {
                    val textHeight = maxHeight * 0.42f
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        RecordHeader(s, live, f, Modifier.weight(1f).readableWidth())
                        val panel = MaterialTheme.colorScheme.surfaceContainer
                        Surface(
                            color = panel.copy(alpha = panel.alpha * (1f - f)),
                            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                AnimatedVisibility(
                                    visible = !focus,
                                    enter = fadeIn(tween(350, delayMillis = 150)) + expandVertically(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)),
                                    exit = fadeOut(tween(200)) + shrinkVertically(tween(450, easing = FastOutSlowInEasing)),
                                ) {
                                    Box(Modifier.fillMaxWidth().height(textHeight).readableWidth()) { LivePane(vm, s, live) }
                                }
                                RecordControls(s, live, f, focus, { setFocus(!focus) }, { waveFrom = it }, { noteOpen = true }, Modifier.readableWidth())
                            }
                        }
                    }
                }
            }
        }
        FocusWave(wave.value, waveFrom, waveIn, accent)
    }
    if (outlineOpen) RecordOutlineSheet(s, live, onDismiss = { outlineOpen = false })
    if (noteOpen) NoteDialog(onDismiss = { noteOpen = false }) { text ->
        noteOpen = false
        RecordingService.send(ctx, RecordingService.ACTION_NOTE, text = text)
    }
}

private const val PREF_FOCUS = "focus_mode"

/** How long sound can go on with no words heard before the screen says so. */
private const val NO_WORDS_MS = 20_000L

// ------------------------------------------------------------------ header: your voice and the last word

@Composable
private fun RecordHeader(s: RecorderUiState, live: LiveState, f: Float, modifier: Modifier = Modifier) {
    // Sound with no words in it for a while: the mic may be covered, far away or on the wrong device.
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

    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        val room = maxHeight
        val wordMax = androidx.compose.ui.unit.lerp(MaterialTheme.typography.displayMedium.fontSize, 72.sp, f)
        val fitted = with(LocalDensity.current) { (room * 0.26f).toSp().value }
        val size = minOf(wordMax.value, maxOf(28f, fitted)).sp
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Spacer(Modifier.height(4.dp))
            DotsVoice(
                { val c = RecordingService.state.value; if (c.paused || !c.active) 0f else kotlin.math.sqrt(c.level.coerceIn(0f, 1f)) },
                Modifier.weight(1f).heightIn(min = 24.dp, max = lerpDp(132.dp, 180.dp, f)),
            )
            Spacer(Modifier.height(lerpDp(10.dp, 24.dp, f)))
            val word = live.lastWord.trim(',', '.', ';', ':', '!', '?', '"', '“', '”', '(', ')', '‘', '’')
            val base = MaterialTheme.typography.displayMedium
            if (live.words && word.isNotEmpty()) {
                PacerWord(
                    word,
                    style = base.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.SemiBold),
                    focusColor = LocalLook.current.action,
                    tick = lerpDp(16.dp, 24.dp, f),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                // No live words yet: the time, large, where the word would be.
                Text(
                    formatDuration(s.elapsedMs),
                    style = base.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.SemiBold),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth().testTag("record-time-big"),
                )
            }
            val status = when {
                s.paused -> "Paused. Nothing is recorded until you resume."
                noWords -> "I can hear sound but no words. Try moving closer, or check the earbuds."
                live.loading -> "Getting live text ready…"
                live.error != null -> live.error
                else -> null
            }
            AnimatedVisibility(status != null) {
                Text(
                    status ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (noWords) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("record-status"),
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

// ------------------------------------------------------------------ the words so far

/**
 * The transcript as it's written: finished lines (with speakers and words to check underlined),
 * then the draft for the last few seconds, then the line being heard, lit up. It follows the
 * newest line; after you scroll it waits a few seconds, and "Back to now" brings it back.
 */
@Composable
private fun LivePane(vm: AppViewModel, s: RecorderUiState, live: LiveState) {
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val installed by vm.core.models.installed.collectAsStateWithLifecycle()
    val downloads by vm.core.models.downloads.collectAsStateWithLifecycle()
    val liveModel = remember { vm.core.models.byId(ModelCatalog.LIVE_ID) }
    val hasModel = liveModel != null && liveModel.id in installed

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
                else -> RecHint("Keeps recording with the screen off. Marks show up in the transcript.")
            }
        }
        return
    }

    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var touchedAt by remember { mutableLongStateOf(0L) }
    val rows = remember(live.lines, live.current, s.bookmarks, s.notes) { rowsOf(live, s) }
    LaunchedEffect(rows.size, live.current) {
        if (rows.isEmpty()) return@LaunchedEffect
        val wait = 4_000 - (System.currentTimeMillis() - touchedAt)
        if (wait > 0) delay(wait)
        list.animateScrollToItem(rows.size - 1)
    }
    val atEnd by remember(rows.size) {
        derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: (rows.size - 1)) >= rows.size - 1 }
    }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touchedAt = System.currentTimeMillis()
            }
        },
    ) {
        val fade = MaterialTheme.colorScheme.surfaceContainer
        if (rows.isEmpty()) {
            RecHint(
                if (live.loading) "Getting live text ready…" else "Your words show up here as you talk.",
                Modifier.align(Alignment.Center).padding(20.dp),
            )
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag("live-text")
                .drawWithContent {
                    drawContent()
                    val edge = size.height * 0.18f
                    drawRect(Brush.verticalGradient(0f to fade, 1f to fade.copy(alpha = 0f), startY = 0f, endY = edge), size = Size(size.width, edge))
                },
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(rows, key = { it.key }) { r -> LiveLineRow(r) }
        }
        AnimatedVisibility(
            visible = !atEnd && rows.isNotEmpty(),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        ) {
            val look = LocalLook.current
            Surface(
                onClick = { touchedAt = 0L; scope.launch { list.animateScrollToItem(rows.size - 1) } },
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

/** One row of the live text: a speaker's name, a line, a marked moment or the line being heard. */
internal data class LiveRow(
    val key: String,
    val kind: Kind,
    val text: String = "",
    val speaker: Int = -1,
    val tag: LiveTags.Tag? = null,
    val unsure: List<IntRange> = emptyList(),
    val atMs: Long = 0,
) {
    enum class Kind { SPEAKER, LINE, DRAFT, NOW, MARK }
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
    for (l in live.lines) {
        marksBefore(l.startMs)
        if (!l.draft && l.speaker >= 0 && l.speaker != lastSpeaker) {
            add(LiveRow("s${l.startMs}", LiveRow.Kind.SPEAKER, speaker = l.speaker))
        }
        if (!l.draft) lastSpeaker = l.speaker
        add(
            LiveRow(
                (if (l.draft) "d" else "l") + l.startMs, if (l.draft) LiveRow.Kind.DRAFT else LiveRow.Kind.LINE,
                l.text, if (l.draft) -1 else l.speaker, l.tag, l.unsure, l.startMs,
            ),
        )
    }
    marksBefore(Long.MAX_VALUE)
    if (live.current.isNotBlank()) add(LiveRow("now", LiveRow.Kind.NOW, live.current, tag = LiveTags.tag(live.current)))
    return out
}

@Composable
private fun LiveLineRow(r: LiveRow) {
    val look = LocalLook.current
    when (r.kind) {
        LiveRow.Kind.SPEAKER -> Text(
            "Speaker ${r.speaker + 1}",
            style = MaterialTheme.typography.titleSmall,
            color = speakerColor(r.speaker),
            modifier = Modifier.padding(top = 8.dp),
        )
        LiveRow.Kind.MARK -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("live-mark")) {
            val tint = if (look.dark) NightGlow.Peach else Confetti.Coral
            androidx.compose.material3.Icon(
                androidx.compose.ui.res.painterResource(R.drawable.ic_bookmark), "Marked moment",
                tint = tint, modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                formatDuration(r.atMs) + "  " + r.text.ifBlank { "Marked moment" },
                style = MaterialTheme.typography.labelLarge,
                color = tint,
            )
        }
        else -> {
            val ink = MaterialTheme.colorScheme.onSurface
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val underline = look.action
            val text = remember(r.text, r.unsure, underline) {
                buildAnnotatedString {
                    append(r.text)
                    for (u in r.unsure) {
                        if (u.first >= 0 && u.last < r.text.length && u.last >= u.first) {
                            addStyle(SpanStyle(textDecoration = TextDecoration.Underline, color = underline), u.first, u.last + 1)
                        }
                    }
                }
            }
            val now = r.kind == LiveRow.Kind.NOW
            Row(
                Modifier.fillMaxWidth()
                    .background(if (now) look.highlight else Color.Transparent, RoundedCornerShape(12.dp))
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = if (now) 10.dp else 0.dp, vertical = if (now) 6.dp else 0.dp)
                    .testTag(if (now) "live-now" else if (r.kind == LiveRow.Kind.DRAFT) "live-draft" else "live-line"),
            ) {
                if (r.speaker >= 0) {
                    Box(Modifier.width(3.dp).fillMaxHeight().clip(CircleShape).background(speakerColor(r.speaker)))
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 29.sp),
                        // The draft is lighter until the transcript for it is written.
                        color = if (r.kind == LiveRow.Kind.DRAFT) muted else ink,
                    )
                    r.tag?.let { TagChip(it, Modifier.padding(top = 4.dp)) }
                }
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

// ------------------------------------------------------------------ the controls

/** Time so far with the marks on it, then focus, pause and stop, then note, voices and mark. */
@Composable
private fun RecordControls(
    s: RecorderUiState,
    live: LiveState,
    f: Float,
    focus: Boolean,
    onFocus: () -> Unit,
    onFocusCenter: (Offset) -> Unit,
    onNote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val look = LocalLook.current
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(10.dp))
        MarksBar(s.elapsedMs, s.bookmarks, lerpDp(6.dp, 12.dp, f))
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = MaterialTheme.typography.labelLarge
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Text(formatDuration(s.elapsedMs), style = label, color = muted, modifier = Modifier.weight(1f).testTag("record-time"))
            Text(
                when {
                    s.mic.isEmpty() -> ""
                    s.mic == EarbudsMic.PHONE -> "Phone mic"
                    else -> s.mic
                },
                style = label, color = muted, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1.4f).testTag("record-mic"),
            )
            Text(
                when (val n = s.bookmarks.size) { 0 -> ""; 1 -> "1 mark"; else -> "$n marks" },
                style = label, color = muted, textAlign = TextAlign.End, modifier = Modifier.weight(1f),
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(top = lerpDp(10.dp, 18.dp, f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Labeled("Focus", !focus) { FocusButton(focus, f, lerpDp(56.dp, 62.dp, f), onFocus, onFocusCenter) }
            RoundButton(
                if (s.paused) R.drawable.ic_play else R.drawable.ic_pause,
                if (s.paused) "Resume" else "Pause",
                lerpDp(84.dp, 108.dp, f), look.action, look.onAction, enabled = s.active, tag = "record-pause",
            ) { RecordingService.send(ctx, if (s.paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE) }
            Labeled("Stop", !focus) {
                SmallRound(R.drawable.ic_stop, "Stop and save", lerpDp(56.dp, 62.dp, f), s.active, "record-stop") {
                    RecordingService.send(ctx, RecordingService.ACTION_STOP)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = lerpDp(10.dp, 20.dp, f), bottom = lerpDp(12.dp, 28.dp, f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Labeled("Note", !focus) { SmallRound(R.drawable.ic_note, "Write a note at this moment", lerpDp(52.dp, 80.dp, f), s.active, "record-note") { onNote() } }
            AnimatedVisibility(!focus, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) { VoicesChip(live) }
            Labeled("Mark", !focus) {
                SmallRound(R.drawable.ic_bookmark, "Mark this moment", lerpDp(52.dp, 80.dp, f), s.active, "record-mark") {
                    RecordingService.send(ctx, RecordingService.ACTION_BOOKMARK)
                }
            }
        }
    }
}

/** The time so far as a full bar, with a dot for each marked moment. */
@Composable
private fun MarksBar(elapsedMs: Long, marks: List<Long>, thick: Dp) {
    val look = LocalLook.current
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val dot = if (look.dark) NightGlow.Peach else Confetti.Coral
    Canvas(Modifier.fillMaxWidth().height(28.dp).testTag("record-progress").semantics { contentDescription = "Time recorded, with your marks" }) {
        val h = thick.toPx()
        val y = size.height / 2 - h / 2
        drawRoundRect(track, Offset(0f, y), Size(size.width, h), CornerRadius(h / 2, h / 2))
        drawRoundRect(look.action.copy(alpha = 0.55f), Offset(0f, y), Size(size.width, h), CornerRadius(h / 2, h / 2))
        if (elapsedMs > 0) for (m in marks) {
            val x = (m.toFloat() / elapsedMs).coerceIn(0f, 1f) * size.width
            drawCircle(dot, radius = h * 0.9f, center = Offset(x.coerceIn(h, size.width - h), size.height / 2))
        }
    }
}

/** Who's been heard so far: a dot per voice. Speakers settle about half a minute behind the words. */
@Composable
private fun VoicesChip(live: LiveState) {
    val look = LocalLook.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.heightIn(min = 48.dp).testTag("voices-chip")
            .semantics { contentDescription = if (live.voices > 0) "${live.voices} voices so far" else "Voices" },
    ) {
        Row(Modifier.padding(start = 10.dp, end = 18.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val n = live.voices.coerceIn(0, 4)
            if (n == 0) {
                val sp = look.speakers
                Box(Modifier.size(26.dp).background(Brush.linearGradient(listOf(sp[2 % sp.size], sp[3 % sp.size], sp[0])), CircleShape))
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                    repeat(n) { k -> Box(Modifier.size(22.dp).background(look.speakers[k % look.speakers.size], CircleShape)) }
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                when (live.voices) { 0 -> "Voices"; 1 -> "1 voice"; else -> "${live.voices} voices" },
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/** Outline at top right: a live list of your marks, notes, to-dos and decisions so far. */
@Composable
private fun RecordOutlinePill(live: LiveState, s: RecorderUiState, big: Float, words: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val count = s.bookmarks.size + live.lines.count { it.tag != null }
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.squish(source).padding(end = 8.dp).testTag("record-outline")
            .semantics { contentDescription = "Outline: $count so far" },
    ) {
        Row(
            Modifier.padding(horizontal = if (words) lerpDp(12.dp, 16.dp, big) else lerpDp(10.dp, 12.dp, big), vertical = lerpDp(8.dp, 11.dp, big)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconRes(R.drawable.ic_chapters, null, Modifier.size(lerpDp(20.dp, 24.dp, big)))
            if (words) {
                Spacer(Modifier.width(6.dp))
                Text(if (count > 0) "Outline · $count" else "Outline", style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordOutlineSheet(s: RecorderUiState, live: LiveState, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("So far", style = MaterialTheme.typography.titleLarge)
            val todos = live.lines.filter { it.tag == LiveTags.Tag.TODO } +
                listOfNotNull(live.current.takeIf { LiveTags.tag(it) == LiveTags.Tag.TODO }?.let { LiveLine(s.elapsedMs, s.elapsedMs, it, draft = true) })
            val decisions = live.lines.filter { it.tag == LiveTags.Tag.DECISION }
            OutlineGroup("Marks and notes", s.bookmarks.sorted().map { at -> formatDuration(at) to (s.notes[at] ?: "Marked moment") })
            OutlineGroup("Sounds like a to-do", todos.map { formatDuration(it.startMs) to it.text })
            OutlineGroup("Sounds like a decision", decisions.map { formatDuration(it.startMs) to it.text })
            Text(
                "To-dos and decisions here are a first guess from the words. Your notes check them after you stop.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OutlineGroup(title: String, items: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (items.isEmpty()) {
            Text("None yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            items.forEach { (at, text) ->
                Row {
                    Text(at, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 52.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(text, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun NoteDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Note at this moment") },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                placeholder = { Text("A few words to find this moment later") },
                modifier = Modifier.fillMaxWidth().testTag("note-text"),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
