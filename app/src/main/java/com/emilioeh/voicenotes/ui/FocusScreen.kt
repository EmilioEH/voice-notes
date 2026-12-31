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
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.emilioeh.voicenotes.listen.Said
import com.emilioeh.voicenotes.listen.Listener
import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.listen.Span
import com.emilioeh.voicenotes.listen.Voices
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
        listener.open(id)
        vm.core.reads.opened(id, com.emilioeh.voicenotes.listen.Read.PLAYER)
        // Quiet unless Listen or Play brought us here.
        if (vm.takeStart(id) && !listener.state.value.needsVoice) listener.play()
    }
    KeepScreenOn()
    // Leaving the player ends a question in progress (the piece stays paused), unless the player
    // was left to look at a source of the answer: coming back brings the answer back.
    val asked by vm.core.asker.state.collectAsStateWithLifecycle()
    DisposableEffect(id) {
        onDispose {
            val a = vm.core.asker.state.value
            if (a.readId == id && !a.away) vm.core.asker.close(resume = false)
        }
    }
    LaunchedEffect(id) {
        val a = vm.core.asker.state.value
        if (a.open && a.readId == id && a.away) vm.core.asker.show()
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

    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val url = reads.firstOrNull { it.id == id }?.url.orEmpty()
    var menu by remember { mutableStateOf(false) }
    // A suggested new folder this item is part of: a dot on the menu, and the idea in a sheet.
    val newFolders by vm.core.folderIdeas.newFolders.collectAsStateWithLifecycle()
    val newFolderIdea = newFolders.firstOrNull { "read:$id" in it.keys }
    var ideaSheet by remember { mutableStateOf(false) }
    if (ideaSheet && newFolderIdea != null) NewFolderIdeasSheet(vm, listOf(newFolderIdea), onDismiss = { ideaSheet = false })
    var confirmDelete by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    // The word whose sound is being changed. Reading waits meanwhile.
    var fixing by remember { mutableStateOf<WordAt?>(null) }
    var goOn by remember { mutableStateOf(false) }
    val onWord: (WordAt) -> Unit = { goOn = s.playing; if (goOn) listener.pause(); fixing = it }
    // The word held to see what it means. Reading waits for that too.
    var held by remember { mutableStateOf<HeldWord?>(null) }
    val onHold: (HeldWord) -> Unit = { goOn = s.playing; if (goOn) listener.pause(); held = it }
    if (moving) {
        MoveToFolderDialog(vm, currentFolderId = reads.firstOrNull { it.id == id }?.folderId, onDismiss = { moving = false }, itemKey = "read:$id") { target ->
            moving = false
            vm.moveReadToFolder(id, target)
        }
    }
    if (confirmDelete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (url.startsWith("http")) "Delete this page?" else "Delete this from your list?") },
            text = {
                Text(
                    if (url.startsWith("http")) "It goes from your list, with its highlights and notes. The original page on the web isn't touched."
                    else "It goes from your list, with its highlights and notes. The original file isn't touched. Voice notes you recorded stay in your recordings.",
                )
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmDelete = false; vm.deleteRead(id) }) { Text("Delete") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    val f by animateFloatAsState(if (focus) 1f else 0f, tween(650, easing = FastOutSlowInEasing), label = "focus")
    var outlineOpen by remember { mutableStateOf(false) }
    var controlsHigh by remember { mutableIntStateOf(0) }
    val piece = reads.firstOrNull { it.id == id }
    // What's highlighted, in the words the voice says.
    val kept = remember(piece?.moments, piece?.blocks, s.sentences) {
        if (piece == null || s.readId != id) emptyMap() else Marks.said(Marks.of(piece.moments, piece.blocks), piece.blocks, s.sentences, s.paragraphs)
    }
    var noting by remember(id) { mutableStateOf<Pick?>(null) }
    val sentenceOf: (Span) -> Int = { span -> piece?.let { Marks.sentenceOf(it.blocks, s.sentences, s.paragraphs, span) } ?: 0 }
    // In focus mode, which is for not looking, Note records at once. Here it can be typed too.
    val onNote: () -> Unit = {
        val line = listener.reactedTo()?.let { i -> piece?.let { Marks.sentence(it.blocks, s.sentences, s.paragraphs, i) } }
        when {
            focus -> vm.recordNote()
            piece == null || line == null -> vm.message("Nothing to note yet")
            else -> {
                goOn = s.playing
                listener.pause()
                noting = Marks.of(piece.moments, piece.blocks).firstOrNull { it.span.touches(line) }?.let { Pick(it.span, it.id) } ?: Pick(line)
            }
        }
    }
    val cum = remember(s.sentences) {
        val n = s.sentences.size
        IntArray(n + 1).also { c -> for (i in 0 until n) c[i + 1] = c[i] + ListenState.splitWords(s.sentences[i]).size }
    }
    // On a folded phone the pills drop their words, so all three fit beside the title. Focus mode has no Aa.
    val roomy = LocalConfiguration.current.screenWidthDp.let { it >= 600 || focus && it >= 360 }
    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val type = ReadingType(settings)
    var typing by remember { mutableStateOf(false) }
    // Going somewhere from the bar, the outline or the text leaves a way back, until they've listened on there.
    val way = vm.wayBack?.takeIf { it.readId == id }?.sentence
    var landings by remember { mutableIntStateOf(0) }
    val goTo: (Int) -> Unit = { to ->
        vm.wayBack = wayBackTo(way, listener.state.value.sentence, to, cum)?.let { WayBack(id, it) }
        landings++
        listener.seek(to)
    }
    val goBack: () -> Unit = { way?.let { listener.seek(it) }; vm.wayBack = null }
    var heardThere by remember(way, landings) { mutableLongStateOf(0L) }
    LaunchedEffect(way, landings, s.playing && !s.waiting) {
        if (way == null || !s.playing || s.waiting) return@LaunchedEffect
        while (heardThere < WAY_BACK_MS) { delay(1_000); heardThere += 1_000 }
        vm.wayBack = null
    }
    val energy by animateFloatAsState(if (s.playing && !s.waiting) s.level else 0f, spring(dampingRatio = 0.6f, stiffness = 200f), label = "energy")

    val accent = look.speakers.first()
    // True black stays black in focus too.
    val focusCanvas = if (!look.glow) look.canvas else lerp(look.canvas, accent, if (look.dark) 0.16f else 0.12f)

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
                    expandedHeight = barHeight(),
                    title = { BarTitle(s.title) },
                    navigationIcon = { BackButton { if (focus) setFocus(false) else vm.back() } },
                    actions = {
                        AnimatedVisibility(!focus && s.sentences.isNotEmpty(), enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) { TypePill { typing = true } }
                        if (s.sentences.isNotEmpty()) OutlinePill(s, big = f, words = roomy) { outlineOpen = true }
                        val back = asked.open && asked.readId == id && !asked.shown
                        AskPill(big = f, words = roomy, back = back) {
                            if (back) vm.core.asker.show() else vm.core.asker.open(id, speak = focus)
                        }
                        Box {
                            OverflowButton(dot = newFolderIdea != null) { menu = true }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (newFolderIdea != null) {
                                    DropdownMenuItem(
                                        text = { Text("Folder idea: ${newFolderIdea.name ?: "new folder"}") },
                                        trailingIcon = { IdeaDot() },
                                        onClick = { menu = false; ideaSheet = true },
                                        modifier = Modifier.testTag("menu-folder-idea"),
                                    )
                                }
                                if (url.startsWith("http")) {
                                    DropdownMenuItem(text = { Text("Open the original page") }, onClick = {
                                        menu = false
                                        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                                    })
                                }
                                DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; moving = true })
                                LinksMenuItem(vm, id) { menu = false }
                                TonesMenuItem(vm) { menu = false }
                                if (s.sentences.isNotEmpty()) DropdownMenuItem(text = { Text("Fix how a word is said") }, onClick = { menu = false; onWord(WordAt(s.sentence, s.word.coerceAtLeast(0))) }, modifier = Modifier.testTag("menu-word"))
                                DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; confirmDelete = true }, modifier = Modifier.testTag("delete-read"))
                            }
                        }
                    },
                )
            },
            // Messages never sit on the buttons, or on the line being read: above the one folded, beside them open.
            snackbarHost = {
                val beside = !focus && LocalConfiguration.current.let { it.screenWidthDp >= 600 && it.screenWidthDp > it.screenHeightDp }
                Box(
                    if (beside) Modifier.fillMaxWidth().padding(start = (LocalConfiguration.current.screenWidthDp / 2).dp)
                    else Modifier.padding(bottom = with(LocalDensity.current) { controlsHigh.toDp() }),
                    contentAlignment = Alignment.Center,
                ) { host() }
            },
        ) { pad ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
                if (typing && !focus) TypeChoices(vm.core.settings, type) { typing = false }
                val wide = maxWidth >= 600.dp && maxWidth > maxHeight
                val pausedNav = !focus && !s.playing && s.sentences.isNotEmpty()
                val half = maxWidth / 2
                // Whether to look for links in a long piece. It has its own place above the word being said, and
                // the text underneath makes room until it's answered.
                val asking = !focus && !s.needsVoice && asksForLinks(vm, piece)
                val question: @Composable () -> Unit = {
                    AnimatedVisibility(asking, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                        if (piece != null) LinksQuestion(vm, piece, Modifier.padding(horizontal = if (wide) 4.dp else 16.dp, vertical = 4.dp).widthIn(max = 560.dp))
                    }
                }
                val pane: @Composable () -> Unit = {
                    ReadingPane(
                        s, type, kept, held?.at, onHold, onRead = { vm.readText(id) },
                        // A tap on what's in view is no jump.
                        onTap = { i, inView -> if (inView && way == null) listener.seek(i) else goTo(i) },
                        way = way != null, onBack = goBack, onStay = { vm.wayBack = null },
                    )
                }
                // Focus mode has no text for it to sit on: there it's right above the bar.
                val wayInFocus: @Composable () -> Unit = {
                    AnimatedVisibility(focus && way != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                        Box(Modifier.padding(vertical = 6.dp)) { CameFromPill(goBack) { vm.wayBack = null } }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            question()
                            Header(s, f, if (focus) null else onWord, compact = false, modifier = Modifier.weight(1f).widthIn(max = 640.dp))
                            if (s.needsVoice) GetVoice(listener, s, Modifier.widthIn(max = 560.dp).padding(horizontal = 20.dp))
                            wayInFocus()
                            Controls(vm, s, f, focus, { setFocus(!focus) }, { waveFrom = it }, goTo, onNote, Modifier.widthIn(max = 560.dp).onSizeChanged { controlsHigh = it.height })
                        }
                        AnimatedVisibility(
                            visible = !focus,
                            enter = fadeIn(tween(400)) + expandHorizontally(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)),
                            exit = fadeOut(tween(250)) + shrinkHorizontally(tween(450, easing = FastOutSlowInEasing)),
                        ) {
                            Surface(
                                color = pageColor(),
                                shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
                                modifier = Modifier.width(half).fillMaxHeight(),
                            ) { pane() }
                        }
                    }
                } else {
                    val textHeight by animateDpAsState(
                        when {
                            // With big text the question is tall: the word stays, the text waits for the answer.
                            asking -> if (LocalDensity.current.fontScale > 1.2f) 0.dp else maxHeight * 0.17f
                            pausedNav -> maxHeight * 0.50f
                            // The Read button has its own row above the text.
                            else -> maxHeight * 0.34f + READ_ROW * 0.75f
                        },
                        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow), label = "textHeight",
                    )
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        // Without the voice there's no word to follow: getting it takes the header's place,
                        // whole, and the text gets what's left.
                        val get = s.needsVoice && !focus
                        question()
                        if (!get) Header(s, f, if (focus) null else onWord, compact = pausedNav && !asking, modifier = Modifier.weight(1f).readableWidth())
                        if (s.needsVoice) GetVoice(listener, s, Modifier.readableWidth().padding(horizontal = 16.dp).padding(bottom = if (get) 12.dp else 0.dp))
                        val panel = pageColor()
                        Surface(
                            color = panel.copy(alpha = panel.alpha * (1f - f)),
                            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                            modifier = Modifier.fillMaxWidth().then(if (get) Modifier.weight(1f) else Modifier),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                AnimatedVisibility(
                                    visible = !focus,
                                    modifier = if (get) Modifier.weight(1f) else Modifier,
                                    enter = fadeIn(tween(350, delayMillis = 150)) + expandVertically(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)),
                                    exit = fadeOut(tween(200)) + shrinkVertically(tween(450, easing = FastOutSlowInEasing)),
                                ) {
                                    Box(Modifier.fillMaxWidth().then(if (get) Modifier.fillMaxHeight() else Modifier.height(textHeight.coerceAtLeast(0.dp))).readableWidth()) { pane() }
                                }
                                wayInFocus()
                                Controls(vm, s, f, focus, { setFocus(!focus) }, { waveFrom = it }, goTo, onNote, Modifier.readableWidth().onSizeChanged { controlsHigh = it.height })
                            }
                        }
                    }
                }
                // Over the top of the player: the folder a piece that's in none seems to belong in.
                if (!asking && !focus && !s.needsVoice && piece?.folderId == null) {
                    FolderIdeaBanner(
                        vm, "read:$id", onOther = { moving = true },
                        modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 16.dp, vertical = 4.dp).widthIn(max = 560.dp),
                    )
                }
            }
        }
        FocusWave(wave.value, waveFrom, waveIn, accent)
    }
    if (outlineOpen) OutlineSheet(vm, s, cum, onGo = goTo, onNote = { outlineOpen = false; noting = it }, onDismiss = { outlineOpen = false })
    noting?.let { n -> if (piece != null) NoteSheet(vm, piece, n, sentenceOf) { end -> noting = null; if (goOn && end != NoteEnd.SAYING) listener.play(); goOn = false } }
    held?.let { h ->
        WordCard(
            h, onSound = { held = null; fixing = h.at }, onHighlight = { vm.markLine(h.at.sentence) }, onCopied = vm::message,
        ) { held = null; if (goOn) listener.play(); goOn = false }
    }
    fixing?.let { WordSheet(vm, id, s.sentences, it) { fixing = null; if (goOn) listener.play(); goOn = false } }
    AskSheet(vm)
}

private const val PREF_FOCUS = "focus_mode"

/** What the text to read sits on: a panel, or plain black on OLED. */
@Composable
private fun pageColor(): Color = if (LocalLook.current.glow) MaterialTheme.colorScheme.surfaceContainer else LocalLook.current.canvas

/** A burst of color from the target button: a filled circle and rings that run out and fade. */
@Composable
internal fun FocusWave(t: Float, from: Offset, entering: Boolean, color: Color) {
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

/**
 * The voice as a row of bars that stretch with the sound, and the word being said, large, under it.
 * Both always fit: the word takes the room it needs and the voice gets the rest, up to a cap.
 */
@Composable
private fun Header(s: ListenState, f: Float, onWord: ((WordAt) -> Unit)?, compact: Boolean, modifier: Modifier = Modifier) {
    val c by animateFloatAsState(if (compact) 1f else 0f, tween(400), label = "compact")
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        val room = maxHeight
        // The word shrinks on short screens so the voice still has room above it.
        val wordMax = androidx.compose.ui.unit.lerp(MaterialTheme.typography.displayMedium.fontSize, 72.sp, f)
        val fitted = with(LocalDensity.current) { (room * 0.26f).toSp().value }
        val size = minOf(wordMax.value, maxOf(28f, fitted)).sp
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.height(4.dp))
            DotsVoice(
                s,
                Modifier.weight(1f)
                    .heightIn(min = 24.dp, max = lerpDp(lerpDp(132.dp, 180.dp, f), 48.dp, c)),
            )
            Spacer(Modifier.height(lerpDp(10.dp, 24.dp, f) * (1f - c)))
            val word = (s.words.getOrNull(s.word) ?: "").trim(',', '.', ';', ':', '!', '?', '"', '“', '”', '(', ')', '‘', '’')
            val base = MaterialTheme.typography.displayMedium
            PacerWord(
                word,
                style = base.copy(fontSize = size, lineHeight = size * 1.15f, fontWeight = FontWeight.SemiBold),
                focusColor = LocalLook.current.action,
                tick = lerpDp(16.dp, 24.dp, f),
                modifier = Modifier.fillMaxWidth().then(
                    if (onWord == null || word.isEmpty()) Modifier
                    else Modifier.clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, onClickLabel = "Change how it’s said") { onWord(WordAt(s.sentence, s.word)) },
                ).graphicsLayer {
                    alpha = 1f - c * 0.5f; scaleX = 1f - 0.4f * c; scaleY = 1f - 0.4f * c
                },
            )
            Status(s)
            Spacer(Modifier.height(4.dp))
        }
    }
}

internal fun lerpDp(a: Dp, b: Dp, t: Float): Dp = a + (b - a) * t

/** Where the eye should land in a word: a little left of the middle, the way speed readers mark it. */
internal fun focusLetter(word: String): Int = when (word.length) {
    0, 1 -> 0
    in 2..5 -> 1
    in 6..9 -> 2
    in 10..13 -> 3
    else -> 4
}

/**
 * The word being said, flashed in one fixed spot like a speed-reading pacer: one letter is colored
 * and always sits at the same place, with a small tick above and below it, so the eye never moves.
 */
@Composable
internal fun PacerWord(word: String, style: androidx.compose.ui.text.TextStyle, focusColor: Color, tick: Dp, modifier: Modifier = Modifier) {
    val i = focusLetter(word).coerceAtMost((word.length - 1).coerceAtLeast(0))
    val left = if (word.isEmpty()) "" else word.substring(0, i)
    val mid = if (word.isEmpty()) "" else word.substring(i, i + 1)
    val right = if (word.isEmpty()) "" else word.substring(i + 1)
    val mark = focusColor.copy(alpha = 0.85f)
    Column(modifier.semantics { contentDescription = word }.testTag("word"), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.width(5.dp).height(tick).background(mark, RoundedCornerShape(3.dp)).testTag("pace-mark"))
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Text(left, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
            }
            Text(mid, style = style, color = focusColor, maxLines = 1, softWrap = false, modifier = Modifier.testTag("word-focus"))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Text(right, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
            }
        }
        Box(Modifier.width(5.dp).height(tick).background(mark, RoundedCornerShape(3.dp)))
    }
}

/** Dots that stretch into bars with the voice, colored along the look's speaker colors. */
@Composable
private fun DotsVoice(s: ListenState, modifier: Modifier) {
    val state by rememberUpdatedState(s)
    DotsVoice({ if (state.playing && !state.waiting) state.level else 0f }, modifier)
}

/** The same dots for any sound: [level] is read every 70 ms (0 is silence, 1 is loud). */
@Composable
internal fun DotsVoice(level: () -> Float, modifier: Modifier) {
    val look = LocalLook.current
    val dots = remember { mutableStateListOf<Float>().apply { repeat(DOTS) { add(0f) } } }
    val read by rememberUpdatedState(level)
    LaunchedEffect(Unit) {
        while (true) {
            val v = read()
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
        modifier.fillMaxWidth().widthIn(max = 600.dp).testTag("voice").semantics { contentDescription = "Voice" },
    ) {
        val n = dots.size
        val gap = size.width / n
        val d = (gap * 0.62f).coerceAtMost(18.dp.toPx())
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

/** Offers the reading voice while it isn't on the phone. It takes the height it needs, so nothing in it is cut off. */
@Composable
private fun GetVoice(listener: Listener, s: ListenState, modifier: Modifier = Modifier) {
    Panel(modifier.fillMaxWidth().padding(top = 8.dp).testTag("voice-card")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Get the reading voice", style = MaterialTheme.typography.titleMedium)
            val p = s.downloading
            Text(
                s.downloadFailed ?: "You need it once to press play. It's 76 MB and runs on your phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = if (s.downloadFailed != null) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            if (p != null) {
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                Text("Downloading… ${(p * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("voice-progress"))
            } else {
                Button(onClick = { listener.downloadVoice() }, modifier = Modifier.testTag("get-voice")) {
                    Text(if (s.downloadFailed != null) "Try again" else "Download")
                }
            }
        }
    }
}

// ------------------------------------------------------------------ the text

/** One paragraph of the page: which sentences it holds and whether it's a heading. */
internal data class Para(val first: Int, val last: Int, val heading: Boolean)

internal fun paragraphsOf(s: ListenState): List<Para> {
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
 * playing, the sentence being read stays in the middle of the view (after you scroll, it waits a
 * few seconds). Tap a sentence to go there; the Outline button finds chapters, pages and words, and
 * Read ([onRead]) turns the whole screen into the text, without the voice.
 */
@Composable
private fun ReadingPane(
    s: ListenState, type: ReadingType,
    /** For each sentence, the letters of it that are highlighted. */
    kept: Map<Int, List<IntRange>>,
    /** The word held now, and what holding one does. */
    held: WordAt?, onHold: (HeldWord) -> Unit, onRead: () -> Unit,
    /** A sentence was tapped; whether the one being read was in view then. */
    onTap: (Int, Boolean) -> Unit,
    /** The way back after a jump, when there's one. */
    way: Boolean, onBack: () -> Unit, onStay: () -> Unit,
) {
    val paras = remember(s.sentences, s.paragraphs, s.headings) { paragraphsOf(s) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var touchedAt by remember { mutableLongStateOf(0L) }
    val current = remember(paras, s.sentence) { paras.indexOfFirst { s.sentence in it.first..it.last }.coerceAtLeast(0) }
    // Where the line being read sits inside its paragraph (sentence, line, y), measured once its text is laid out.
    var center by remember { mutableStateOf<Triple<Int, Int, Float>?>(null) }

    /** Scroll so the sentence being read sits in the middle of the view. */
    suspend fun centerOn(animate: Boolean) {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == current }
        if (item == null) {
            // Not laid out yet: bring it in first; the measured spot then centers it.
            list.scrollToItem(current)
            return
        }
        val y = center?.takeIf { it.first == s.sentence }?.third ?: (item.size / 2f)
        val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2f
        val by = item.offset + y - mid
        if (abs(by) < 4f) return
        if (animate) list.animateScrollBy(by, tween(380, easing = FastOutSlowInEasing)) else list.scrollBy(by)
    }

    // Open at the place being read.
    LaunchedEffect(paras) { if (paras.isNotEmpty()) { list.scrollToItem(current); centerOn(false) } }
    // Keep the sentence being read in the middle while playing. When paused, a move to another sentence brings
    // that one out of the soft edges, once; after that the text stays where the reader puts it.
    var shown by remember(paras) { mutableIntStateOf(-1) }
    LaunchedEffect(current, s.sentence, s.playing, center) {
        if (paras.isEmpty()) return@LaunchedEffect
        if (s.playing) {
            val wait = 4_000 - (System.currentTimeMillis() - touchedAt)
            if (wait > 0) delay(wait)
            centerOn(true)
            shown = s.sentence
        } else if (shown != s.sentence) {
            fun item() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current }
            if (item() == null) { list.scrollToItem(current); withFrameNanos { } }
            // Its line is known once its paragraph is laid out: that starts this again.
            val y = center?.takeIf { it.first == s.sentence }?.third ?: return@LaunchedEffect
            val at = item()?.let { it.offset + y } ?: return@LaunchedEffect
            val info = list.layoutInfo
            val from = (at - info.viewportStartOffset) / (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
            if (from !in CLEAR_TEXT) centerOn(false)
            shown = s.sentence
        }
    }

    // A new size or font moves the lines about: the one being read comes back to the middle.
    var set by remember { mutableStateOf(type) }
    LaunchedEffect(type) {
        if (set == type) return@LaunchedEffect
        set = type
        repeat(2) { withFrameNanos { } }
        centerOn(false)
        repeat(2) { withFrameNanos { } }
        centerOn(false)
    }

    val currentVisible by remember(current) {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.index == current } }
    }

    Column(Modifier.fillMaxSize()) {
    // In a row of its own above the text, so it never covers a word.
    Box(Modifier.fillMaxWidth().height(READ_ROW).padding(top = 8.dp, end = 12.dp), contentAlignment = Alignment.TopEnd) {
            if (paras.isNotEmpty()) Surface(
                onClick = onRead,
                shape = CircleShape,
                // A shade off the pane.
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f).compositeOver(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("read-text").semantics { contentDescription = "Read it yourself" },
            ) {
                Row(Modifier.heightIn(min = 44.dp).padding(start = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconRes(R.drawable.ic_read, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Read", style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
                }
            }
    }
    Box(
        Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touchedAt = System.currentTimeMillis()
            }
        },
    ) {
        val fade = pageColor()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Room above and below so the first and last sentences can sit in the middle too.
            val room = maxHeight / 2
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().testTag("reading-text")
                    // The text fades out toward the top and bottom, so the eye stays on the middle line.
                    // (Drawn as the panel's own color over the text: an offscreen layer with a blend
                    // mode brought down the emulator's renderer.)
                    .drawWithContent {
                        drawContent()
                        val edge = size.height * 0.24f
                        drawRect(Brush.verticalGradient(0f to fade, 1f to fade.copy(alpha = 0f), startY = 0f, endY = edge), size = Size(size.width, edge))
                        drawRect(
                            Brush.verticalGradient(0f to fade.copy(alpha = 0f), 1f to fade, startY = size.height - edge, endY = size.height),
                            topLeft = Offset(0f, size.height - edge), size = Size(size.width, edge),
                        )
                    },
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = room, bottom = room),
                verticalArrangement = Arrangement.spacedBy(type.gap),
            ) {
                itemsIndexed(paras, key = { _, p -> p.first }) { _, p ->
                    ParaText(p, s, type, kept, held = held, onTap = { i -> onTap(i, currentVisible) }, onHold = onHold, onCenter = { i, line, y -> center = Triple(i, line, y) })
                }
            }
        }

        // The way back after a jump. It takes the place of the button below, so there's only ever one.
        androidx.compose.animation.AnimatedVisibility(
            visible = way && paras.isNotEmpty(),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
        ) { CameFromPill(onBack, onStay) }

        // To the sentence being read, when it's scrolled away.
        androidx.compose.animation.AnimatedVisibility(
            visible = !way && !currentVisible && paras.isNotEmpty(),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        ) {
            val look = LocalLook.current
            Surface(
                onClick = { touchedAt = 0L; scope.launch { centerOn(true); centerOn(true) } },
                shape = CircleShape,
                color = look.action,
                contentColor = look.onAction,
                modifier = Modifier.testTag("back-to-here"),
            ) {
                Text("Show the current line", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }
    }
    }
}

/** The row above the player's text that holds the Read button. */
private val READ_ROW = 52.dp

@Composable
private fun ParaText(p: Para, s: ListenState, type: ReadingType, kept: Map<Int, List<IntRange>>, held: WordAt?, onTap: (Int) -> Unit, onHold: (HeldWord) -> Unit, onCenter: (Int, Int, Float) -> Unit) {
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
    val words = remember(s.sentences, if (inHere) s.sentence else -1) {
        if (inHere) Regex("\\S+").findAll(s.sentences[s.sentence]).map { it.range }.toList() else emptyList()
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val spot = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    // Where the word being held is in the paragraph.
    val heldAt = held?.takeIf { it.sentence in p.first..p.last }?.let { h ->
        Regex("\\S+").findAll(s.sentences[h.sentence]).elementAtOrNull(h.word)?.let { m -> Said.span(m.value)?.let { r -> (starts[h.sentence - p.first] + m.range.first).let { it + r.first..it + r.last } } }
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val band = MaterialTheme.colorScheme.onSurface.copy(alpha = if (look.dark) 0.14f else 0.08f)
    val sentenceBg = look.highlight
    val wordBg = look.action
    val density = LocalDensity.current
    val sStart = if (inHere) starts[s.sentence - p.first] else -1
    val sEnd = if (inHere) sStart + s.sentences[s.sentence].length else -1
    val w = if (inHere) words.getOrNull(s.word) else null
    val wStart = if (w != null) sStart + w.first else -1
    val wEnd = if (w != null) sStart + w.last + 1 else -1
    // Highlights here, joined where one runs on into the next sentence.
    val yellow = remember(kept, starts) {
        val out = mutableListOf<IntRange>()
        for (i in p.first..p.last) kept[i]?.sortedBy { it.first }?.forEach { r ->
            val a = starts[i - p.first] + r.first
            val z = starts[i - p.first] + r.last
            if (out.isNotEmpty() && a <= out.last().last + 2) out[out.size - 1] = out.last().first..maxOf(z, out.last().last) else out += a..z
        }
        out.toList()
    }
    val annotated = remember(text, readUpTo, wStart, wEnd, yellow) {
        buildAnnotatedString {
            append(text)
            // What's been read already is a little quieter.
            if (readUpTo > 0) addStyle(SpanStyle(color = past), 0, readUpTo)
            // What's highlighted never is.
            yellow.forEach { addStyle(SpanStyle(color = ink), it.first, (it.last + 1).coerceAtMost(text.length)) }
            // The word being said gets its own color (not bold: a wider word could push the line).
            if (wStart in 0 until wEnd && wEnd <= text.length) addStyle(SpanStyle(color = look.onAction), wStart, wEnd)
        }
    }
    // The line being read: the one holding the word being said, or the sentence's first line.
    val line = layout?.let { l ->
        val at = if (wStart >= 0) wStart else sStart
        if (at in 0 until l.layoutInput.text.length) l.getLineForOffset(at) else -1
    } ?: -1
    // Tell the list where the line being read sits, so it can keep that line in the middle.
    LaunchedEffect(layout, line, sStart) {
        val l = layout ?: return@LaunchedEffect
        if (sStart < 0 || line < 0) return@LaunchedEffect
        onCenter(s.sentence, line, (l.getLineTop(line) + l.getLineBottom(line)) / 2f)
    }

    Text(
        annotated,
        style = (if (p.heading) type.heading() else type.body()).copy(color = ink),
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (inHere) "para-current" else "para")
            .onGloballyPositioned { spot[0] = it }
            .drawWithContent {
                val l = layout
                val pad = with(density) { 6.dp.toPx() }
                fun behind(r: Rect, color: Color) = drawRoundRect(color, Offset(r.left - pad, r.top), Size(r.width + pad * 2, r.height), CornerRadius(pad * 2, pad * 2))
                if (l != null && heldAt != null) lineRects(l, heldAt.first, heldAt.last + 1).forEach { behind(it, sentenceBg) }
                val keptLines = if (l == null) emptyList() else yellow.flatMap { lineRects(l, it.first, it.last + 1) }
                if (l == null || line < 0) { keptLines.forEach { behind(it, look.kept) }; drawContent(); return@drawWithContent }
                val edge = with(density) { 20.dp.toPx() }
                val top = l.getLineTop(line)
                val bottom = l.getLineBottom(line)
                // A band right across the line being read.
                drawRect(band, Offset(-edge, top), Size(size.width + edge * 2, bottom - top))
                // The rest of the sentence keeps its soft highlight.
                // Highlighted words stay yellow, also while they're read.
                if (sStart >= 0 && sEnd > sStart) {
                    val inYellow = yellow.any { it.first <= sStart && it.last >= sEnd - 2 }
                    if (!inYellow) lineRects(l, sStart, sEnd).filter { it.top != top }.forEach { behind(it, sentenceBg) }
                }
                keptLines.filter { it.top != top }.forEach { behind(it, look.kept) }
                // Everything but the line being read, as it is (above it, then below it).
                if (top > 0f) clipRect(-edge, -edge, size.width + edge, top) { this@drawWithContent.drawContent() }
                if (bottom < size.height) clipRect(-edge, bottom, size.width + edge, size.height + edge) { this@drawWithContent.drawContent() }
                // The line being read, a little larger, with the word being said on its own color.
                withTransform({ scale(READ_LINE_SCALE, READ_LINE_SCALE, Offset(size.width / 2f, (top + bottom) / 2f)) }) {
                    keptLines.filter { it.top == top }.forEach { behind(it, look.kept) }
                    if (wStart >= 0) {
                        lineRects(l, wStart, wEnd).forEach { r ->
                            drawRoundRect(wordBg, Offset(r.left - pad / 2, r.top + pad / 3), Size(r.width + pad, r.height - pad * 2 / 3), CornerRadius(pad, pad))
                        }
                    }
                    clipRect(-edge, top, size.width + edge, bottom) { this@drawWithContent.drawContent() }
                }
            }
            .pointerInput(p, s.sentences) {
                fun sentenceAt(pos: Offset): Pair<Int, Int>? {
                    val off = (layout ?: return null).getOffsetForPosition(pos)
                    val k = (0 until starts.size - 1).lastOrNull { starts[it] <= off } ?: 0
                    return p.first + k to off - starts[k]
                }
                detectTapGestures(
                    // Press and hold a word for what it means, and how it's said.
                    onLongPress = { pos ->
                        sentenceAt(pos)?.let { (i, off) ->
                            val all = Regex("\\S+").findAll(s.sentences[i]).toList()
                            val w = all.indexOfFirst { off <= it.range.last + 1 }
                            val l = layout
                            val here = spot[0]?.takeIf { it.isAttached }
                            val r = all.getOrNull(w)?.let { m -> Said.span(m.value)?.let { m.range.first + it.first..m.range.first + it.last } }
                            if (l != null && here != null && r != null) {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                val at = starts[i - p.first]
                                onHold(HeldWord(s.sentences[i].substring(r), all.getOrNull(w - 1)?.value, WordAt(i, w), wordBox(l, here, at + r.first, at + r.last + 1)))
                            }
                        }
                    },
                ) { pos -> sentenceAt(pos)?.let { onTap(it.first) } }
            },
    )
}

/** The part of the text, from its top to its bottom, where a line is clear of the soft edges. */
private val CLEAR_TEXT = 0.28f..0.72f

/** How much larger the line being read is drawn than the rest. */
private const val READ_LINE_SCALE = 1.08f

/** The box each line of [start, end) takes up in the text, for drawing a highlight behind it. */
internal fun lineRects(l: TextLayoutResult, start: Int, end: Int): List<Rect> {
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

// ------------------------------------------------------------------ the controls

/** Chapter, progress, the main buttons, and note, voice, sleep and highlight. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Controls(
    vm: AppViewModel,
    s: ListenState,
    f: Float,
    focus: Boolean,
    onFocus: () -> Unit,
    onFocusCenter: (Offset) -> Unit,
    onGo: (Int) -> Unit,
    onNote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listener = vm.core.listener
    val look = LocalLook.current
    val ready = s.sentences.isNotEmpty() && !s.needsVoice
    val n = s.sentences.size
    val cum = remember(s.sentences) {
        IntArray(n + 1).also { c -> for (i in 0 until n) c[i + 1] = c[i] + ListenState.splitWords(s.sentences[i]).size }
    }
    val chapters = remember(s.sentences, s.starts) { s.starts.indices.filter { s.starts[it] } }
    val sentence = s.sentence.coerceIn(0, maxOf(0, n - 1))
    val chStart = chapters.lastOrNull { it <= sentence } ?: 0
    val chEnd = chapters.firstOrNull { it > sentence } ?: n

    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // Progress through the chapter (or the whole piece), with times.
        if (n > 0) {
            val spw = s.secPerWord
            val at = cum[sentence] + s.word
            val elapsed = (at - cum[chStart]) * spw
            val chLeft = (cum[chEnd] - at).coerceAtLeast(0) * spw
            val allLeft = (cum[n] - at).coerceAtLeast(0) * spw
            Spacer(Modifier.height(10.dp))
            ProgressBar(
                fraction = (at - cum[chStart]).toFloat() / (cum[chEnd] - cum[chStart]).coerceAtLeast(1),
                thick = lerpDp(6.dp, 12.dp, f),
                onSeek = { frac ->
                    val target = cum[chStart] + frac * (cum[chEnd] - cum[chStart])
                    val i = (chStart until chEnd).lastOrNull { cum[it] <= target } ?: chStart
                    onGo(i)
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
            Labeled("Focus", !focus) { FocusButton(focus, f, lerpDp(56.dp, 62.dp, f), onFocus, onFocusCenter) }
            SkipButton(back = true, seconds = 15, size = lerpDp(60.dp, 70.dp, f), enabled = ready, tag = "back") { listener.skip(-15f) }
            // Without the voice, the big button gets it.
            RoundButton(
                if (s.needsVoice) R.drawable.ic_download else if (s.playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (s.needsVoice) "Download the reading voice" else if (s.playing) "Pause" else "Play",
                lerpDp(84.dp, 108.dp, f), look.action, look.onAction, enabled = !s.needsVoice || s.downloading == null, tag = "play",
            ) { if (s.needsVoice) listener.downloadVoice() else listener.toggle() }
            SkipButton(back = false, seconds = 30, size = lerpDp(60.dp, 70.dp, f), enabled = ready, tag = "forward") { listener.skip(30f) }
            Labeled("Speed", !focus) {
                SpeedButton(s.speed, lerpDp(56.dp, 62.dp, f)) {
                    val speeds = listOf(0.9f, 1f, 1.2f, 1.5f)
                    listener.setSpeed(speeds[(speeds.indexOfFirst { abs(it - s.speed) < 0.01f } + 1) % speeds.size])
                }
            }
        }

        // A note, the voice, the sleep timer, highlight this line. Focus mode hides the voice.
        Row(
            Modifier.fillMaxWidth().padding(top = lerpDp(10.dp, 20.dp, f), bottom = lerpDp(12.dp, 28.dp, f)),
            verticalAlignment = if (focus) Alignment.Top else Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Labeled("Note", !focus) { SmallRound(R.drawable.ic_mic, if (focus) "Record note" else "Note about this line", lerpDp(52.dp, 80.dp, f), ready, "record-note", onNote) }
            AnimatedVisibility(!focus, Modifier.weight(1f, fill = false).padding(horizontal = 6.dp), enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                VoiceChip(listener, s)
            }
            SleepButton(listener, chapters.isNotEmpty(), ready, focus, lerpDp(52.dp, 80.dp, f))
            Labeled("Highlight", !focus) { SmallRound(R.drawable.ic_highlight, "Highlight this line", lerpDp(52.dp, 80.dp, f), ready, "mark") { vm.markLine() } }
        }
    }

}

/** 1:05:09 or 5:41. */
internal fun clock(sec: Float): String {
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
internal fun FocusButton(on: Boolean, f: Float, size: Dp, onClick: () -> Unit, onCenter: (Offset) -> Unit) {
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
internal fun RoundButton(icon: Int, label: String, size: Dp, bg: Color, fg: Color, enabled: Boolean, tag: String, onClick: () -> Unit) {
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
internal fun SmallRound(icon: Int, label: String, size: Dp, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box {
        Surface(
            onClick = onClick,
            enabled = enabled,
            interactionSource = source,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (enabled) 1f else 0.5f),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.squish(source).size(size).testTag(tag).semantics { contentDescription = label },
        ) { Box(contentAlignment = Alignment.Center) { IconRes(icon, null, Modifier.size(size * 0.45f)) } }
    }
}

/** A button with a short word under it, shown in the player and hidden in focus mode. */
@Composable
internal fun Labeled(label: String, show: Boolean, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        content()
        AnimatedVisibility(show, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Text(
                label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, softWrap = false, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** Who reads, as a pill with a colored dot; tap for everyone who can. */
@Composable
private fun VoiceChip(listener: Listener, s: ListenState) {
    var open by remember { mutableStateOf(false) }
    val name = Voices.byId(s.voice)?.name.orEmpty()
    Surface(
        onClick = { open = true },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.heightIn(min = 48.dp).testTag("voice-chip").semantics { contentDescription = "Voice: $name" },
    ) {
        Row(Modifier.padding(start = 8.dp, end = 18.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            VoiceDot()
            Spacer(Modifier.width(10.dp))
            // A character's name can be long ("The Thing Under the Stairs").
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp))
        }
    }
    if (open) VoiceSheet(listener) { open = false }
}

/**
 * The Ask pill at top right. It grows in focus mode. Tapping it pauses and asks: by typing in the
 * player, out loud in focus mode. While a source of an answer is being looked at it reads "Answer"
 * and brings the question and answer back.
 */
@Composable
internal fun AskPill(big: Float, words: Boolean, back: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val look = LocalLook.current
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = if (back) look.action else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (back) look.onAction else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.squish(source).padding(end = 4.dp).testTag("ask")
            .semantics { contentDescription = if (back) "Back to your answer" else "Ask a question" },
    ) {
        Row(
            Modifier.padding(horizontal = if (words) lerpDp(12.dp, 16.dp, big) else lerpDp(10.dp, 12.dp, big), vertical = lerpDp(8.dp, 11.dp, big)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconRes(R.drawable.ic_question, null, Modifier.size(lerpDp(20.dp, 24.dp, big)))
            if (words) {
                Spacer(Modifier.width(6.dp))
                Text(if (back) "Answer" else "Ask", style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** Outline at top right: tap for contents, search and your highlights. */
@Composable
internal fun OutlinePill(s: ListenState, big: Float, words: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val sentence = s.sentence.coerceIn(0, maxOf(0, s.sentences.size - 1))
    val chapter = s.chapters.lastOrNull { it.sentence <= sentence }?.title
    val page = s.pages.getOrNull(sentence)?.takeIf { it > 0 }
    val where = chapter ?: page?.let { "Page $it" } ?: "Outline"
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.squish(source).padding(end = 6.dp).testTag("outline").semantics { contentDescription = "Outline: $where" },
    ) {
        Row(
            Modifier.padding(horizontal = if (words) lerpDp(12.dp, 16.dp, big) else lerpDp(10.dp, 12.dp, big), vertical = lerpDp(8.dp, 11.dp, big)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconRes(R.drawable.ic_chapters, null, Modifier.size(lerpDp(20.dp, 24.dp, big)))
            if (words) {
                Spacer(Modifier.width(6.dp))
                Text("Outline", style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}
