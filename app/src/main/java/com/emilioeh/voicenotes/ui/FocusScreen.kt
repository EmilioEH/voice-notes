package com.emilioeh.voicenotes.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Listener
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The listening player. Normally it shows the voice, the word being said and the text with the
 * sentence being read lit up; tap any sentence to go there. The round target button at the bottom
 * left switches to focus mode: the text goes away, the buttons grow, the voice selector hides and
 * the screen takes on its focus colors with a ripple from the button. Back or the same button
 * returns. Listening goes on when this screen closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FocusScreen(vm: AppViewModel, id: String, host: @Composable () -> Unit) {
    val listener = vm.core.listener
    val s by listener.state.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("listen", Context.MODE_PRIVATE) }
    val haptics = LocalHapticFeedback.current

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

    var focus by rememberSaveable { mutableStateOf(prefs.getBoolean(PREF_FOCUS, false)) }
    // The ripple that runs out from the target button when focus mode starts or ends.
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

    val f by animateFloatAsState(if (focus) 1f else 0f, tween(650, easing = FastOutSlowInEasing), label = "focus")
    val energy by animateFloatAsState(if (s.playing && !s.waiting) s.level else 0f, spring(dampingRatio = 0.6f, stiffness = 200f), label = "energy")

    val accent = look.speakers.first()
    val focusCanvas = lerp(look.canvas, accent, if (look.dark) 0.16f else 0.12f)

    Box(Modifier.fillMaxSize().background(lerp(look.canvas, focusCanvas, f))) {
        // Colored light drifts behind the voice; in focus it fills the screen and swells with the voice.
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
                    title = { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { BackButton { if (focus) setFocus(false) else vm.back() } },
                    actions = {
                        AskPill(big = f) { vm.message("Asking about what you hear comes in the next round, with folders.") }
                    },
                )
            },
            snackbarHost = host,
        ) { pad ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
                val wide = maxWidth >= 600.dp && maxWidth > maxHeight
                val pausedNav = !focus && !s.playing && s.sentences.isNotEmpty()
                val half = maxWidth / 2
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Header(listener, s, f, compact = false, modifier = Modifier.weight(1f).widthIn(max = 640.dp))
                            Controls(vm, s, f, focus, { setFocus(!focus) }, { waveFrom = it }, Modifier.widthIn(max = 560.dp))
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
                            ) { ReadingPane(listener, s, pausedNav) }
                        }
                    }
                } else {
                    val textHeight by animateDpAsState(
                        if (pausedNav) maxHeight * 0.50f else maxHeight * 0.34f,
                        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow), label = "textHeight",
                    )
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Header(listener, s, f, compact = pausedNav, modifier = Modifier.weight(1f).readableWidth())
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
                                    Box(Modifier.fillMaxWidth().height(textHeight).readableWidth()) { ReadingPane(listener, s, pausedNav) }
                                }
                                Controls(vm, s, f, focus, { setFocus(!focus) }, { waveFrom = it }, Modifier.readableWidth())
                            }
                        }
                    }
                }
            }
        }
        FocusWave(wave.value, waveFrom, waveIn, accent)
    }
}

private const val PREF_FOCUS = "focus_mode"

/** A burst of color from the target button: a filled circle and rings that run out and fade. */
@Composable
private fun FocusWave(t: Float, from: Offset, entering: Boolean, color: Color) {
    if (t >= 1f) return
    Canvas(Modifier.fillMaxSize()) {
        val far = listOf(Offset.Zero, Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height))
            .maxOf { hypot(it.x - from.x, it.y - from.y) }
        val r = far * (if (entering) t else 0.6f * t + 0.1f)
        val fade = 1f - t
        drawCircle(color.copy(alpha = (if (entering) 0.30f else 0.15f) * fade), radius = r, center = from)
        drawCircle(color.copy(alpha = 0.9f * fade), radius = r, center = from, style = Stroke(width = (10.dp.toPx() * fade).coerceAtLeast(1f)))
        if (entering) drawCircle(color.copy(alpha = 0.5f * fade), radius = r * 0.7f, center = from, style = Stroke(width = (4.dp.toPx() * fade).coerceAtLeast(1f)))
    }
}

// ------------------------------------------------------------------ header: voice and word

/** The voice as a row of dots that stretch with the sound, and the word being said, large, under it. */
@Composable
private fun Header(listener: Listener, s: ListenState, f: Float, compact: Boolean, modifier: Modifier = Modifier) {
    val c by animateFloatAsState(if (compact) 1f else 0f, tween(400), label = "compact")
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(8.dp))
        DotsVoice(s, height = lerpDp(lerpDp(72.dp, 168.dp, f), 40.dp, c))
        Spacer(Modifier.height(lerpDp(16.dp, 28.dp, f) * (1f - c)))
        val word = (s.words.getOrNull(s.word) ?: "").trim(',', '.', ';', ':', '!', '?', '"', '“', '”', '(', ')', '‘', '’')
        val base = MaterialTheme.typography.displayMedium
        val size = androidx.compose.ui.unit.lerp(base.fontSize, 72.sp, f)
        AnimatedContent(
            targetState = word,
            transitionSpec = {
                (fadeIn(tween(110)) + slideInVertically(tween(160)) { it / 3 }) togetherWith
                    (fadeOut(tween(90)) + slideOutVertically(tween(120)) { -it / 3 })
            },
            label = "word",
            modifier = Modifier.fillMaxWidth().graphicsLayer {
                alpha = 1f - c * 0.5f; scaleX = 1f - 0.4f * c; scaleY = 1f - 0.4f * c
            },
        ) { w ->
            Text(
                w,
                style = base.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.SemiBold),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("word"),
            )
        }
        Status(s)
        if (s.needsVoice) GetVoice(listener, s)
        Spacer(Modifier.height(8.dp))
    }
}

private fun lerpDp(a: Dp, b: Dp, t: Float): Dp = a + (b - a) * t

/** Dots that stretch into bars with the voice, colored along the look's speaker colors. */
@Composable
private fun DotsVoice(s: ListenState, height: Dp) {
    val look = LocalLook.current
    val dots = remember { mutableStateListOf<Float>().apply { repeat(DOTS) { add(0f) } } }
    val state by rememberUpdatedState(s)
    LaunchedEffect(Unit) {
        while (true) {
            val v = if (state.playing && !state.waiting) state.level else 0f
            dots.removeAt(0)
            dots.add(v)
            delay(70)
        }
    }
    // A slow shimmer runs along the dots while nothing is heard, so the screen never looks frozen.
    val shimmer by rememberInfiniteTransition(label = "shimmer").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "shimmerT",
    )
    val colors = look.speakers
    Canvas(
        Modifier.fillMaxWidth().widthIn(max = 560.dp).height(height).testTag("voice").semantics { contentDescription = "Voice" },
    ) {
        val n = dots.size
        val gap = size.width / n
        val d = (gap * 0.5f).coerceAtMost(14.dp.toPx())
        val mid = size.height / 2
        for (i in 0 until n) {
            val v = dots[i]
            val shape = 0.55f + 0.45f * (1f - abs(i - n / 2f) / (n / 2f))
            val h = (d + (size.height - d) * v * shape).coerceAtMost(size.height)
            val t = i / (n - 1f) * (colors.size - 1)
            val col = lerp(colors[t.toInt()], colors[minOf(colors.size - 1, t.toInt() + 1)], t - t.toInt())
            val glow = (1f - abs(i / (n - 1f) - shimmer) * 6f).coerceIn(0f, 1f)
            drawRoundRect(
                color = col.copy(alpha = if (v > 0.02f) 1f else 0.55f + 0.35f * glow),
                topLeft = Offset(i * gap + (gap - d) / 2, mid - h / 2),
                size = Size(d, h),
                cornerRadius = CornerRadius(d / 2, d / 2),
            )
        }
    }
}

private const val DOTS = 28

@Composable
private fun Status(s: ListenState) {
    val status = when {
        s.error != null -> s.error
        s.preparing -> "Getting the page ready to read…"
        s.loadingVoice -> "Getting the voice ready…"
        s.playing && s.waiting -> "Making the next sentence…"
        s.finished -> "Finished"
        else -> null
    }
    AnimatedVisibility(status != null) {
        Text(
            status ?: "",
            style = MaterialTheme.typography.bodyMedium,
            color = if (s.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("status"),
        )
    }
}

@Composable
private fun GetVoice(listener: Listener, s: ListenState) {
    Panel(Modifier.fillMaxWidth().padding(top = 12.dp)) {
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

// ------------------------------------------------------------------ the text

/** One paragraph of the page: which sentences it holds and whether it's a heading. */
private data class Para(val first: Int, val last: Int, val heading: Boolean)

private fun paragraphsOf(s: ListenState): List<Para> {
    val out = mutableListOf<Para>()
    val n = s.sentences.size
    if (n == 0) return out
    var start = 0
    for (i in 1..n) {
        val newPara = i == n || s.paragraphs.getOrElse(i) { i } != s.paragraphs.getOrElse(start) { start } ||
            s.headings.getOrElse(i) { false } || s.headings.getOrElse(start) { false }
        if (newPara) {
            out += Para(start, i - 1, s.headings.getOrElse(start) { false })
            start = i
        }
    }
    return out
}

/**
 * The page as paragraphs, with the sentence being read lit up and its word lit brighter. While
 * playing, it follows along (after you scroll, it waits a few seconds). Tap a sentence to go
 * there. When paused there's a handle on the right edge to drag through the whole piece, and a
 * button back to where you are.
 */
@Composable
private fun ReadingPane(listener: Listener, s: ListenState, paused: Boolean) {
    val paras = remember(s.sentences, s.paragraphs, s.headings) { paragraphsOf(s) }
    val chapters = remember(s.sentences, s.headings) { s.headings.indices.filter { s.headings[it] } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var touchedAt by remember { mutableLongStateOf(0L) }
    val current = remember(paras, s.sentence) { paras.indexOfFirst { s.sentence in it.first..it.last }.coerceAtLeast(0) }
    // The hint row sits above the paragraphs while paused.
    val shift = if (paused) 1 else 0

    // Open at the place being read.
    LaunchedEffect(paras) { if (paras.isNotEmpty()) list.scrollToItem((current - 1).coerceAtLeast(0)) }
    // Follow along while playing.
    LaunchedEffect(current, s.playing) {
        if (!s.playing || paras.isEmpty()) return@LaunchedEffect
        val wait = 4_000 - (System.currentTimeMillis() - touchedAt)
        if (wait > 0) delay(wait)
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == current + shift }
        val top = info.viewportStartOffset
        val height = info.viewportEndOffset - top
        val comfortable = item != null && item.offset >= top + height * 0.05f && item.offset + minOf(item.size, height / 2) <= top + height * 0.75f
        if (!comfortable) list.animateScrollToItem((current - 1 + shift).coerceAtLeast(0))
    }

    val currentVisible by remember(current, shift) {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.index == current + shift } }
    }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touchedAt = System.currentTimeMillis()
            }
        },
    ) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag("reading-text"),
            contentPadding = PaddingValues(start = 20.dp, end = 36.dp, top = 16.dp, bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (paused) {
                item(key = "hint") {
                    Text(
                        "Tap a sentence to start there, or drag the handle on the right.",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("nav-hint"),
                    )
                }
            }
            itemsIndexed(paras, key = { _, p -> p.first }) { _, p ->
                ParaText(p, s, onTap = { i -> listener.seek(i) })
            }
        }

        // Back to the sentence being read, when it's scrolled away.
        AnimatedVisibility(
            visible = !currentVisible && paras.isNotEmpty(),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        ) {
            val look = LocalLook.current
            Surface(
                onClick = { touchedAt = 0L; scope.launch { list.animateScrollToItem((current - 1 + shift).coerceAtLeast(0)) } },
                shape = CircleShape,
                color = look.action,
                contentColor = look.onAction,
                modifier = Modifier.testTag("back-to-here"),
            ) {
                Text("Back to where you are", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }

        if (paused && paras.size > 3) {
            FastScroller(list, paras, chapters, s, shift, Modifier.align(Alignment.CenterEnd)) { touchedAt = System.currentTimeMillis() }
        }
    }
}

@Composable
private fun ParaText(p: Para, s: ListenState, onTap: (Int) -> Unit) {
    val look = LocalLook.current
    val inHere = s.sentence in p.first..p.last
    val ink = MaterialTheme.colorScheme.onSurface
    val past = MaterialTheme.colorScheme.onSurfaceVariant
    // Where each sentence sits in the paragraph's text.
    val text = remember(p, s.sentences) { (p.first..p.last).joinToString(" ") { s.sentences[it] } }
    val starts = remember(p, s.sentences) {
        IntArray(p.last - p.first + 2).also { a ->
            var at = 0
            for (i in p.first..p.last) { a[i - p.first] = at; at += s.sentences[i].length + 1 }
            a[a.size - 1] = text.length
        }
    }
    val readUpTo = when {
        s.sentence > p.last -> text.length
        inHere -> starts[s.sentence - p.first]
        else -> 0
    }
    val annotated = remember(text, readUpTo) {
        buildAnnotatedString {
            append(text)
            // What's been read already is a little quieter.
            if (readUpTo > 0) addStyle(SpanStyle(color = past), 0, readUpTo)
        }
    }
    val words = remember(s.sentences, if (inHere) s.sentence else -1) {
        if (inHere) Regex("\\S+").findAll(s.sentences[s.sentence]).map { it.range }.toList() else emptyList()
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val sentenceBg = look.highlight
    val wordBg = look.highlight.copy(alpha = (look.highlight.alpha * 2.2f).coerceAtMost(0.95f))
    val density = LocalDensity.current
    val sStart = if (inHere) starts[s.sentence - p.first] else -1
    val sEnd = if (inHere) sStart + s.sentences[s.sentence].length else -1
    val w = if (inHere) words.getOrNull(s.word) else null

    Text(
        annotated,
        style = if (p.heading) MaterialTheme.typography.titleLarge.copy(color = ink)
        else MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 31.sp, color = ink),
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (inHere) "para-current" else "para")
            .drawBehind {
                val l = layout ?: return@drawBehind
                val pad = with(density) { 6.dp.toPx() }
                if (sStart >= 0 && sEnd > sStart) {
                    lineRects(l, sStart, sEnd).forEach { r ->
                        drawRoundRect(sentenceBg, Offset(r.left - pad, r.top), Size(r.width + pad * 2, r.height), CornerRadius(pad * 2, pad * 2))
                    }
                }
                if (w != null) {
                    lineRects(l, sStart + w.first, sStart + w.last + 1).forEach { r ->
                        drawRoundRect(wordBg, Offset(r.left - pad / 2, r.top + pad / 3), Size(r.width + pad, r.height - pad * 2 / 3), CornerRadius(pad, pad))
                    }
                }
            }
            .pointerInput(p, s.sentences) {
                detectTapGestures { pos ->
                    val l = layout ?: return@detectTapGestures
                    val off = l.getOffsetForPosition(pos)
                    val k = (0 until starts.size - 1).lastOrNull { starts[it] <= off } ?: 0
                    onTap(p.first + k)
                }
            },
    )
}

/** The box each line of [start, end) takes up in the text, for drawing a highlight behind it. */
private fun lineRects(l: TextLayoutResult, start: Int, end: Int): List<Rect> {
    val len = l.layoutInput.text.length
    if (end <= start || start >= len) return emptyList()
    val e = end.coerceAtMost(len)
    val out = mutableListOf<Rect>()
    for (line in l.getLineForOffset(start)..l.getLineForOffset(e - 1)) {
        val lineEnd = l.getLineEnd(line, visibleEnd = true)
        val ls = maxOf(start, l.getLineStart(line))
        val le = minOf(e, lineEnd)
        if (le <= ls) continue
        val x1 = l.getHorizontalPosition(ls, usePrimaryDirection = true)
        val x2 = if (le == lineEnd) l.getLineRight(line) else l.getHorizontalPosition(le, usePrimaryDirection = true)
        out += Rect(minOf(x1, x2), l.getLineTop(line), maxOf(x1, x2), l.getLineBottom(line))
    }
    return out
}

/** A handle on the right edge of the text: drag it to move through the whole piece; a bubble says where. */
@Composable
private fun FastScroller(
    list: LazyListState,
    paras: List<Para>,
    chapters: List<Int>,
    s: ListenState,
    shift: Int,
    modifier: Modifier,
    onTouch: () -> Unit,
) {
    val look = LocalLook.current
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    val n = paras.size
    val shown = if (dragging) drag else ((list.firstVisibleItemIndex - shift).coerceAtLeast(0) / (n - 1f)).coerceIn(0f, 1f)
    val thumb = 56.dp
    BoxWithConstraints(
        modifier.fillMaxHeight().width(44.dp).padding(vertical = 8.dp).testTag("scroller")
            .pointerInput(n) {
                fun go(y: Float) {
                    drag = (y / size.height).coerceIn(0f, 1f)
                    onTouch()
                    scope.launch { list.scrollToItem((drag * (n - 1)).roundToInt() + shift) }
                }
                detectVerticalDragGestures(
                    onDragStart = { dragging = true; go(it.y) },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ -> go(change.position.y) }
            },
    ) {
        val travel = maxHeight - thumb
        Box(
            Modifier.align(Alignment.TopEnd).offset(y = travel * shown).padding(end = 6.dp)
                .size(width = if (dragging) 10.dp else 6.dp, height = thumb)
                .background(if (dragging) look.action else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), CircleShape),
        )
    }
    if (dragging) {
        val sentence = paras[(drag * (n - 1)).roundToInt().coerceIn(0, n - 1)].first
        val chapter = chapters.lastOrNull { it <= sentence }?.let { s.sentences[it].trimEnd('.') }
        val pct = (sentence * 100f / s.sentences.size.coerceAtLeast(1)).roundToInt()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(20.dp), color = look.action, contentColor = look.onAction, modifier = Modifier.widthIn(max = 280.dp)) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$pct%", style = MaterialTheme.typography.headlineMedium)
                    chapter?.let { Text(it, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ the controls

/** Chapter, progress, the main buttons, and record note, voice and mark moment. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Controls(
    vm: AppViewModel,
    s: ListenState,
    f: Float,
    focus: Boolean,
    onFocus: () -> Unit,
    onFocusCenter: (Offset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listener = vm.core.listener
    val look = LocalLook.current
    val ready = s.sentences.isNotEmpty() && !s.needsVoice
    val n = s.sentences.size
    val cum = remember(s.sentences) {
        IntArray(n + 1).also { c -> for (i in 0 until n) c[i + 1] = c[i] + ListenState.splitWords(s.sentences[i]).size }
    }
    val chapters = remember(s.sentences, s.headings) { s.headings.indices.filter { s.headings[it] } }
    val sentence = s.sentence.coerceIn(0, maxOf(0, n - 1))
    val chStart = chapters.lastOrNull { it <= sentence } ?: 0
    val chEnd = chapters.firstOrNull { it > sentence } ?: n
    var chaptersOpen by remember { mutableStateOf(false) }

    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // Chapter (when the piece has headings): tap for the list.
        if (chapters.isNotEmpty()) {
            val name = chapters.lastOrNull { it <= sentence }?.let { s.sentences[it].trimEnd('.') } ?: "Start"
            Row(
                Modifier.padding(top = 10.dp).clip(RoundedCornerShape(16.dp)).clickable { chaptersOpen = true }
                    .padding(horizontal = 12.dp, vertical = 6.dp).testTag("chapters"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconRes(R.drawable.ic_chapters, null, Modifier.size(lerpDp(20.dp, 26.dp, f)))
                Spacer(Modifier.width(8.dp))
                Text(
                    name,
                    style = if (f > 0.5f) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Progress through the chapter (or the whole piece), with times.
        if (n > 0) {
            val spw = s.secPerWord
            val at = cum[sentence] + s.word
            val elapsed = (at - cum[chStart]) * spw
            val chLeft = (cum[chEnd] - at).coerceAtLeast(0) * spw
            val allLeft = (cum[n] - at).coerceAtLeast(0) * spw
            ProgressBar(
                fraction = (at - cum[chStart]).toFloat() / (cum[chEnd] - cum[chStart]).coerceAtLeast(1),
                thick = lerpDp(6.dp, 12.dp, f),
                onSeek = { frac ->
                    val target = cum[chStart] + frac * (cum[chEnd] - cum[chStart])
                    val i = (chStart until chEnd).lastOrNull { cum[it] <= target } ?: chStart
                    listener.seek(i)
                },
            )
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                val label = MaterialTheme.typography.labelLarge
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Text(clock(elapsed), style = label, color = muted, modifier = Modifier.weight(1f))
                Text(
                    if (s.finished) "Finished" else leftLabel(allLeft), style = label, color = muted, textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1.4f).testTag("time-left"),
                )
                Text("-" + clock(chLeft), style = label, color = muted, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            }
        }

        // Focus, 15 back, play, 30 forward, speed.
        Row(
            Modifier.fillMaxWidth().padding(top = lerpDp(10.dp, 18.dp, f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FocusButton(focus, f, lerpDp(56.dp, 62.dp, f), onFocus, onFocusCenter)
            SkipButton(back = true, seconds = 15, size = lerpDp(60.dp, 70.dp, f), enabled = ready, tag = "back") { listener.skip(-15f) }
            RoundButton(
                if (s.playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (s.playing) "Pause" else "Play",
                lerpDp(84.dp, 108.dp, f), look.action, look.onAction, enabled = !s.needsVoice, tag = "play",
            ) { listener.toggle() }
            SkipButton(back = false, seconds = 30, size = lerpDp(60.dp, 70.dp, f), enabled = ready, tag = "forward") { listener.skip(30f) }
            SpeedButton(s.speed, lerpDp(56.dp, 62.dp, f)) {
                val speeds = listOf(0.9f, 1f, 1.2f, 1.5f)
                listener.setSpeed(speeds[(speeds.indexOfFirst { abs(it - s.speed) < 0.01f } + 1) % speeds.size])
            }
        }

        // Record a note, the voice, mark this moment. Focus mode hides the voice.
        Row(
            Modifier.fillMaxWidth().padding(top = lerpDp(10.dp, 20.dp, f), bottom = lerpDp(12.dp, 28.dp, f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            SmallRound(R.drawable.ic_mic, "Record note", lerpDp(52.dp, 80.dp, f), ready, "record-note", showLabel = focus) { vm.recordNote() }
            AnimatedVisibility(!focus, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                VoiceChip(s) { listener.setVoice(it) }
            }
            SmallRound(R.drawable.ic_bookmark, "Mark moment", lerpDp(52.dp, 80.dp, f), ready, "mark", showLabel = focus) { vm.markMoment() }
        }
        s.scriptNote?.takeIf { !focus }?.let {
            Text(
                it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }

    if (chaptersOpen) {
        ModalBottomSheet(onDismissRequest = { chaptersOpen = false }) {
            LazyColumn(Modifier.fillMaxWidth().testTag("chapter-list"), contentPadding = PaddingValues(bottom = 24.dp)) {
                itemsIndexed(chapters) { k, i ->
                    val here = i == chStart
                    val minutes = (cum[chapters.getOrElse(k + 1) { n }] - cum[i]) * s.secPerWord / 60f
                    Row(
                        Modifier.fillMaxWidth().clickable { chaptersOpen = false; listener.seek(i) }
                            .background(if (here) look.highlight else Color.Transparent)
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(s.sentences[i].trimEnd('.'), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(
                            if (minutes < 1f) "under 1 min" else "${minutes.roundToInt()} min",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 1:05:09 or 5:41. */
private fun clock(sec: Float): String {
    val t = sec.roundToInt().coerceAtLeast(0)
    val h = t / 3600
    val m = t % 3600 / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** "13h 5m left", "12 min left", "under a minute left". */
private fun leftLabel(sec: Float): String {
    val m = (sec / 60f).roundToInt()
    return when {
        sec < 45f -> "under a minute left"
        m < 60 -> "$m min left"
        else -> "${m / 60}h ${m % 60}m left"
    }
}

/** A thick bar you can tap or drag along to move through the chapter. */
@Composable
private fun ProgressBar(fraction: Float, thick: Dp, onSeek: (Float) -> Unit) {
    val look = LocalLook.current
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown by animateFloatAsState(dragging ?: fraction.coerceIn(0f, 1f), tween(if (dragging != null) 0 else 300), label = "progress")
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val seek by rememberUpdatedState(onSeek)
    Canvas(
        Modifier.fillMaxWidth().height(28.dp).testTag("progress")
            .semantics { contentDescription = "Progress"; stateDescription = "${(fraction * 100).roundToInt()}%" }
            .pointerInput(Unit) { detectTapGestures { seek((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { d -> seek(d) }; dragging = null },
                    onDragCancel = { dragging = null },
                ) { change, _ -> dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
    ) {
        val h = thick.toPx()
        val y = size.height / 2 - h / 2
        drawRoundRect(track, Offset(0f, y), Size(size.width, h), CornerRadius(h / 2, h / 2))
        drawRoundRect(look.action, Offset(0f, y), Size((size.width * shown).coerceAtLeast(h), h), CornerRadius(h / 2, h / 2))
        if (dragging != null) drawCircle(look.action, radius = h * 1.4f, center = Offset(size.width * shown, size.height / 2))
    }
}

/**
 * The round target at bottom left that switches focus mode. On, it fills with the accent color
 * and a ring breathes out from its middle.
 */
@Composable
private fun FocusButton(on: Boolean, f: Float, size: Dp, onClick: () -> Unit, onCenter: (Offset) -> Unit) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    val accent = look.speakers.first()
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "pulseT",
    )
    val bg = lerp(MaterialTheme.colorScheme.surfaceContainerHighest, accent, f)
    val fg = lerp(MaterialTheme.colorScheme.onSurface, onColor(accent), f)
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        modifier = Modifier.squish(source).size(size).testTag("focus-toggle")
            .semantics { contentDescription = if (on) "Leave focus mode" else "Focus mode"; stateDescription = if (on) "On" else "Off" }
            .onGloballyPositioned { c -> val p = c.positionInRoot(); onCenter(Offset(p.x + c.size.width / 2f, p.y + c.size.height / 2f)) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            val w = 2.dp.toPx()
            drawCircle(fg, radius = r * 0.14f, center = center)
            drawCircle(fg, radius = r * 0.34f, center = center, style = Stroke(w))
            drawCircle(fg, radius = r * 0.56f, center = center, style = Stroke(w))
            if (on) drawCircle(fg.copy(alpha = (1f - pulse) * 0.8f), radius = r * (0.2f + 0.7f * pulse), center = center, style = Stroke(w * 1.5f))
        }
    }
}

/** 15 back or 30 forward: the round arrow with the seconds in it. */
@Composable
private fun SkipButton(back: Boolean, seconds: Int, size: Dp, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f),
        modifier = Modifier.squish(source).size(size).testTag(tag)
            .semantics { contentDescription = if (back) "Back $seconds seconds" else "Forward $seconds seconds" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            IconRes(R.drawable.ic_replay, null, Modifier.size(size * 0.66f).graphicsLayer { scaleX = if (back) 1f else -1f })
            Text(
                "$seconds",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = (size.value * 0.19f).sp),
                modifier = Modifier.offset(y = size * 0.045f),
            )
        }
    }
}

@Composable
private fun SpeedButton(speed: Float, size: Dp, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val label = "%.1f".format(speed).removeSuffix(".0") + "x"
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.squish(source).size(size).testTag("speed").semantics { contentDescription = "Speed $label" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = (size.value * 0.3f).sp), maxLines = 1, softWrap = false)
        }
    }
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
private fun SmallRound(icon: Int, label: String, size: Dp, enabled: Boolean, tag: String, showLabel: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            interactionSource = source,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (enabled) 1f else 0.5f),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.squish(source).size(size).testTag(tag).semantics { contentDescription = label },
        ) { Box(contentAlignment = Alignment.Center) { IconRes(icon, null, Modifier.size(size * 0.45f)) } }
        AnimatedVisibility(showLabel) {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** The voice as a pill with a colored dot; tap for the list. */
@Composable
private fun VoiceChip(s: ListenState, onPick: (String) -> Unit) {
    val look = LocalLook.current
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { open = true },
            enabled = s.voices.isNotEmpty(),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.heightIn(min = 48.dp).testTag("voice-chip").semantics { contentDescription = "Voice: ${voiceName(s.voice)}" },
        ) {
            Row(Modifier.padding(start = 8.dp, end = 18.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val sp = look.speakers
                Box(Modifier.size(30.dp).background(Brush.linearGradient(listOf(sp[2 % sp.size], sp[3 % sp.size], sp[0])), CircleShape))
                Spacer(Modifier.width(10.dp))
                Text(voiceName(s.voice).substringBefore(" ("), style = MaterialTheme.typography.titleMedium)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            s.voices.filter { it.take(3) in setOf("af_", "am_", "bf_", "bm_") }.forEach { v ->
                DropdownMenuItem(text = { Text(voiceName(v)) }, onClick = { open = false; onPick(v) })
            }
        }
    }
}

/** The Ask pill at top right. It grows in focus mode. Asking itself comes in the next round. */
@Composable
private fun AskPill(big: Float, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.squish(source).padding(end = 8.dp).testTag("ask").semantics { contentDescription = "Ask a question" },
    ) {
        Row(
            Modifier.padding(horizontal = lerpDp(14.dp, 20.dp, big), vertical = lerpDp(8.dp, 12.dp, big)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconRes(R.drawable.ic_question, null, Modifier.size(lerpDp(20.dp, 26.dp, big)))
            Spacer(Modifier.width(6.dp))
            Text("Ask", style = if (big > 0.5f) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
        }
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
