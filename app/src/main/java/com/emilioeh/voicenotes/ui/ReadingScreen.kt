package com.emilioeh.voicenotes.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import com.emilioeh.voicenotes.listen.Kept
import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.listen.Said
import com.emilioeh.voicenotes.listen.Span
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Written
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * A page, a file or a book to read: its words as they're written. Reading and listening share one place, kept
 * as the text is scrolled (the first sentence on the screen) or a sentence is tapped; Listen plays from there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingScreen(vm: AppViewModel, id: String, host: @Composable () -> Unit, jump: Jump? = null) {
    val reads by vm.core.reads.reads.collectAsStateWithLifecycle()
    val read = reads.firstOrNull { it.id == id }
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val newFolders by vm.core.folderIdeas.newFolders.collectAsStateWithLifecycle()
    val newFolderIdea = newFolders.firstOrNull { "read:$id" in it.keys }
    var ideaSheet by remember { mutableStateOf(false) }
    if (ideaSheet && newFolderIdea != null) NewFolderIdeasSheet(vm, listOf(newFolderIdea), onDismiss = { ideaSheet = false })
    var confirmDelete by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }

    if (read == null) {
        Scaffold(topBar = { TopAppBar(colors = barColors(), title = {}, navigationIcon = { BackButton { vm.back() } }) }) { pad ->
            Text("This page was deleted.", Modifier.padding(pad).padding(16.dp))
        }
        return
    }
    if (moving) MoveToFolderDialog(vm, currentFolderId = read.folderId, onDismiss = { moving = false }, itemKey = "read:$id") { target ->
        moving = false
        vm.moveReadToFolder(id, target)
    }

    val page by produceState<ListenState?>(null, read.id, read.blocks, read.contents) { value = vm.textOf(read) }
    // Where it was left. Looking at a passage found in it doesn't move that, until a sentence is picked there.
    var place by remember(id) { mutableIntStateOf(read.position) }
    // The words picked on the page. A tap on a highlight picks all of it.
    var picking by remember(id) { mutableStateOf<Pick?>(null) }
    val kept = remember(read.moments, read.blocks) { Marks.of(read.moments, read.blocks) }
    val pick = picking?.let { p -> if (p.markId == null) p else kept.firstOrNull { it.id == p.markId }?.let { p.copy(span = it.span) } }
    var going by remember(id) { mutableStateOf<Int?>(null) }
    fun keep(sentence: Int, tapped: Boolean) {
        place = sentence
        if (!tapped) picking = null
        if (jump == null || tapped) vm.placeAt(id, sentence, page?.sentences?.size ?: read.sentences)
    }
    LaunchedEffect(id) { if (jump == null) vm.core.reads.opened(id, Read.TEXT) }
    // Its number of sentences is known now, for how far along it is.
    LaunchedEffect(page) { page?.let { if (jump == null && read.sentences != it.sentences.size) vm.placeAt(id, place.coerceIn(0, maxOf(0, it.sentences.size - 1)), it.sentences.size) } }
    // Started from the headphones or the notification: that's the player's.
    val playing by remember(id) { vm.core.listener.state.map { it.readId == id && it.playing }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    LaunchedEffect(playing) { if (playing && jump == null) vm.replaceTop(Screen.Focus(id)) }

    // The sentence some words start in.
    val sentenceOf: (Span) -> Int = { span -> page?.let { Marks.sentenceOf(read.blocks, it.sentences, it.paragraphs, span) } ?: 0 }
    var pulling by remember { mutableStateOf(false) }
    val stretch = { span: Span ->
        if (pick?.markId == null) { picking = Pick(span); keep(sentenceOf(span), tapped = true) }
        else vm.core.reads.mark(id, span, sentenceOf(span), id = pick.markId, sentenceOf = sentenceOf)?.let { picking = Pick(span, it.id); keep(it.sentence, tapped = true) }
        Unit
    }
    val barShows by animateFloatAsState(if (pulling && pick != null) 0f else 1f, tween(140), label = "bar-shows")
    var noting by remember(id) { mutableStateOf<Pick?>(null) }
    // The word held to see what it means, the paragraph and letters it is, and the one whose sound is being changed.
    var held by remember(id) { mutableStateOf<Pair<HeldWord, Span>?>(null) }
    var fixing by remember(id) { mutableStateOf<WordAt?>(null) }
    val asked by vm.core.asker.state.collectAsStateWithLifecycle()
    AskHere(vm, id)

    var outline by remember { mutableStateOf(false) }
    // Outline keeps its word only on an open phone: folded, the title needs the room.
    val roomy = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale.coerceAtLeast(1f) >= 560

    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    val type = ReadingType(settings)
    var typing by remember { mutableStateOf(false) }
    // The words before each sentence, for how long is left. A book takes a moment.
    val cum by produceState<IntArray?>(null, page) {
        value = page?.let { p ->
            withContext(Dispatchers.Default) { IntArray(p.sentences.size + 1).also { c -> for (i in p.sentences.indices) c[i + 1] = c[i] + ListenState.splitWords(p.sentences[i]).size } }
        }
    }
    val left = page?.let { p -> cum?.let { timeLeft(p, it, place, settings.timeLeft, book = read.contents != null) } }
    // Where they were before going somewhere from the outline, offered until they read on over there.
    val cameFrom = vm.wayBack?.takeIf { it.readId == id }?.sentence

    // Its words stay while it goes.
    val wayBackRow: @Composable () -> Unit = {
        val to = remember { cameFrom }
        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
            CameFromPill(onBack = { to?.let { keep(it, tapped = false); going = it }; vm.wayBack = null }, onStay = { vm.wayBack = null })
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                expandedHeight = barHeight(),
                title = {
                    // Tapping it goes from the chapter's time to the whole book's, to none.
                    Column(
                        Modifier.offset(x = (-6).dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = page != null, onClickLabel = "Change the time left") {
                            vm.core.settings.update { copy(timeLeft = timeLeft.next(page?.starts?.any { it } == true)) }
                        }.padding(horizontal = 6.dp).testTag("reading-title"),
                    ) {
                        val title = MaterialTheme.typography.titleLarge
                        BarTitle(read.title, usual = if (left == null) title else title.copy(fontSize = 20.sp, lineHeight = 24.sp))
                        if (left != null) Text(left, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("reading-left"))
                    }
                },
                navigationIcon = { BackButton { vm.back() } },
                actions = {
                    // An answer waits here while one of its sources is looked at.
                    val answer = asked.open && asked.readId == id && !asked.shown
                    if (answer) AskPill(big = 0f, words = roomy, back = true) { vm.core.asker.show() }
                    if (page?.sentences?.isNotEmpty() == true) {
                        ListenPill { vm.listen(id, place) }
                        // Folded, there's no room for four: size and font wait until the answer is dealt with.
                        if (roomy || !answer) TypePill { typing = true }
                    }
                    page?.takeIf { it.sentences.isNotEmpty() }?.let { p -> OutlinePill(p.copy(sentence = place), big = 0f, words = roomy) { outline = true } }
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
                            if (read.url.startsWith("http")) {
                                DropdownMenuItem(text = { Text("Open the original page") }, onClick = {
                                    menu = false
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(read.url))) }
                                })
                            }
                            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; moving = true })
                            LinksMenuItem(vm, read.id) { menu = false }
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; confirmDelete = true }, modifier = Modifier.testTag("delete-read"))
                        }
                    }
                },
            )
        },
        // Messages sit above what's offered at the bottom, never on it.
        snackbarHost = { Box(Modifier.padding(bottom = (if (pick != null) 92.dp else 0.dp) + (if (cameFrom != null) 60.dp else 0.dp))) { host() } },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).awakeWhileRead()) {
            // A long piece asks once whether to look for insights in it.
            val asking = asksForLinks(vm, read)
            AnimatedVisibility(asking) { LinksQuestion(vm, read, Modifier.readableWidth().padding(horizontal = 16.dp, vertical = 4.dp)) }
            // How far they've read on from where a jump took them.
            val gone = remember(cameFrom, going) { floatArrayOf(0f) }
            val far = LocalWindowInfo.current.containerSize.height * 0.9f
            val watch = remember(gone, far) {
                object : NestedScrollConnection {
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        gone[0] += consumed.y
                        if (kotlin.math.abs(gone[0]) > far) vm.wayBack = null
                        return Offset.Zero
                    }
                }
            }
            // Open, the text is two pages, unless they'd rather scroll.
            var low by remember { mutableStateOf(false) }
            var turns by remember(cameFrom, going) { mutableIntStateOf(0) }
            var pages by remember { mutableStateOf(false) }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).then(if (cameFrom != null) Modifier.nestedScroll(watch) else Modifier)) {
                val room = roomForTwo(maxWidth, maxHeight, type.size)
                val two = room && settings.twoPages
                SideEffect { pages = two }
                if (typing) TypeChoices(vm.core.settings, type, two = settings.twoPages.takeIf { room }) { typing = false }
                val p = page
                if (p == null) {
                    Text(
                        "Getting the page ready…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).testTag("reading-wait"),
                    )
                } else if (two) key(maxWidth) {
                    BookPages(
                        vm, read, p, type, jump, start = place, going = going, onGone = { going = null }, kept = kept, pick = pick,
                        width = maxWidth, height = maxHeight, onPlace = { keep(it, tapped = false) }, onMove = { moving = true },
                        onPick = { picking = it; keep(sentenceOf(it.span), tapped = true) }, onStretch = stretch,
                        onPull = { pulling = it }, held = held?.second, onHold = { h, s -> held = h to s },
                        onLow = { low = it }, onTurn = { if (cameFrom != null && ++turns > 1) vm.wayBack = null },
                    )
                } else key(maxWidth) {
                    // A new width (folding, turning) lays the text out again, from the place it was at.
                    BookText(
                        vm, read, p, type, jump, start = place, going = going, onGone = { going = null }, kept = kept, pick = pick,
                        side = readableSide(maxWidth, 20.dp), onPlace = { keep(it, tapped = false) }, onMove = { moving = true },
                        onPick = { picking = it; keep(sentenceOf(it.span), tapped = true) },
                        onPull = { pulling = it }, held = held?.second, onHold = { h, s -> held = h to s },
                        onStretch = stretch,
                    )
                }
                // Under two pages there's room for the way back, so they don't have to be laid out again for it.
                androidx.compose.animation.AnimatedVisibility(cameFrom != null && two, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut(), label = "back") { wayBackRow() }
                androidx.compose.animation.AnimatedVisibility(
                    pick != null, Modifier.align(if (two && low) Alignment.TopCenter else Alignment.BottomCenter).padding(top = 8.dp, bottom = 16.dp, start = 12.dp, end = 12.dp).graphicsLayer { alpha = barShows },
                    enter = fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.9f), exit = fadeOut(tween(90)), label = "bar",
                ) {
                    // What it's about stays while it fades.
                    val last = remember { arrayOf(pick) }
                    if (pick != null) last[0] = pick
                    val on = last[0] ?: return@AnimatedVisibility
                    val m = kept.firstOrNull { it.id == on.markId }?.moment
                    fun letGo() = keep(place, tapped = false)
                    PickBar(
                        m,
                        onListen = { vm.listen(id, sentenceOf(on.span)) },
                        onHighlight = { if (m != null) vm.removeHighlight(id, m.id) else vm.highlight(id, on, sentenceOf); letGo() },
                        onNote = { noting = on },
                        onAsk = { page?.let { p -> vm.core.asker.openAbout(p, Marks.text(read.blocks, on.span), sentenceOf(on.span)) } },
                    )
                }
            }
            // The way back has a row of its own under the text, so it covers no words however long it's there.
            AnimatedVisibility(cameFrom != null && !pages, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) { wayBackRow() }
        }
    }
    noting?.let { n -> NoteSheet(vm, read, n, sentenceOf) { end -> noting = null; if (end != NoteEnd.LEFT) keep(place, tapped = false) } }
    held?.let { (h, _) -> WordCard(h, onSound = { held = null; fixing = h.at }, onHighlight = null, onCopied = vm::message) { held = null } }
    fixing?.let { at -> page?.let { p -> WordSheet(vm, id, p.sentences, at) { fixing = null } } }
    AskSheet(vm) { sentence ->
        cum?.let { c -> vm.wayBack = wayBackTo(cameFrom, place, sentence, c)?.let { WayBack(id, it) } }
        keep(sentence, tapped = false)
        going = sentence
    }
    val p = page
    val words = cum
    if (outline && p != null && words != null && words.size == p.sentences.size + 1) {
        val go = { to: Int ->
            vm.wayBack = wayBackTo(cameFrom, place, to, words)?.let { WayBack(id, it) }
            keep(to, tapped = false)
            going = to
        }
        // Its times are for reading by eye here, like the one under the title.
        OutlineSheet(vm, p.copy(sentence = place, measuredSecPerWord = 60f / READ_PACE), words, onGo = go, onNote = { outline = false; noting = it }, onDismiss = { outline = false })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (read.url.startsWith("http")) "Delete this page?" else "Delete this from your list?") },
            text = {
                Text(
                    if (read.url.startsWith("http")) "It goes from your list, with its highlights and notes. The original page on the web isn't touched."
                    else "It goes from your list, with its highlights and notes. The original file isn't touched. Voice notes you recorded stay in your recordings.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteRead(read.id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** The way back after a jump: tap to return, or the cross to stay. */
@Composable
internal fun CameFromPill(onBack: () -> Unit, onStay: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape, shadowElevation = 6.dp,
        color = if (LocalLook.current.dark) colors.surfaceBright else colors.surfaceContainerLowest, contentColor = colors.onSurface,
        modifier = Modifier.testTag("came-from"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onBack).heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp).testTag("came-from-back"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconRes(R.drawable.ic_replay, null, Modifier.size(20.dp))
                Text("Back to where you were", style = MaterialTheme.typography.labelLarge)
            }
            IconButton(onClick = onStay, modifier = Modifier.testTag("came-from-stay")) {
                Icon(Icons.Filled.Close, contentDescription = "Stay here", tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** How long the place you left stays lit after the text opens there. */
internal const val SHOW_PLACE_MS = 2_500L

/** The text itself, one item for each paragraph after the title, open at sentence [start]. */
@Composable
private fun BookText(
    vm: AppViewModel, read: Read, p: ListenState, type: ReadingType, jump: Jump?, start: Int, going: Int?, onGone: () -> Unit,
    /** The highlights, and the words picked now. */
    kept: List<Kept>, pick: Pick?, side: Dp,
    onPlace: (Int) -> Unit, onMove: () -> Unit, onPick: (Pick) -> Unit,
    /** One end of the picked words was dragged. */
    onStretch: (Span) -> Unit,
    /** An end is being dragged, or was let go. */
    onPull: (Boolean) -> Unit,
    /** The word held now, and what holding one does. */
    held: Span?, onHold: (HeldWord, Span) -> Unit,
) {
    // Which sentences each paragraph holds. One that says nothing (only a sign) holds none.
    val firsts = remember(p) { firstSentences(read, p) }
    val found = remember(read.id, jump) { jump?.let { foundBlocks(read.blocks, it) } }
    val from = found?.let { firsts[it.first] } ?: start
    fun blockOf(sentence: Int) = p.paragraphs.getOrElse(sentence) { 0 }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (from <= 0) 0 else blockOf(from) + 1)
    val layouts = remember(p) { HashMap<Int, TextLayoutResult>() }
    val starts = remember(p) { HashMap<Int, IntArray>() }
    fun startsOf(b: Int) = starts.getOrPut(b) { sentenceStarts(read, p, firsts, b) }
    var lit by remember { mutableIntStateOf(-1) }
    // Where the app itself last put the list, to tell its own moves from the reader's.
    var put by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val body = type.body()
    val title = type.heading()
    val density = LocalDensity.current
    val headPad = with(density) { 12.dp.toPx() }
    val sidePx = with(density) { side.toPx() }
    fun isHeading(b: Int) = read.blocks[b].heading || firsts[b + 1] > firsts[b] && p.headings.getOrElse(firsts[b]) { false }

    // A new size or font: the line of the place stays where it is on the screen, and the text grows or shrinks
    // around it. Worked out before the text is laid out again, so it never jumps.
    val measurer = rememberTextMeasurer(0)
    val set = remember(p) { arrayOf(type) }
    val settling = remember(p) { booleanArrayOf(false) }
    val placeNow by rememberUpdatedState(start)
    SideEffect {
        if (set[0] == type) return@SideEffect
        val lineBefore = with(density) { set[0].line.sp.toPx() }
        set[0] = type
        val b = blockOf(placeNow)
        val old = layouts[b]
        layouts.clear()
        if (b !in read.blocks.indices || old == null) return@SideEffect
        val at = startsOf(b).getOrElse(placeNow - firsts[b]) { 0 }
        fun lineTop(l: TextLayoutResult) = if (at < l.layoutInput.text.length) l.getLineTop(l.getLineForOffset(at)) else 0f
        val pad = if (isHeading(b)) headPad else 0f
        val y = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == b + 1 }?.let { it.offset + pad + lineTop(old) }
            // Its line may be half under the bar and still be the place (see top()).
            ?.takeIf { it > -lineBefore && it < list.layoutInfo.viewportEndOffset } ?: 0f
        val new = measurer.measure(read.blocks[b].text, if (isHeading(b)) title else body, constraints = Constraints(maxWidth = old.layoutInput.constraints.maxWidth))
        settling[0] = true
        list.requestScrollToItem(b + 1, (pad + lineTop(new) - y).roundToInt())
    }
    LaunchedEffect(type) {
        repeat(2) { withFrameNanos { } }
        if (!settling[0]) return@LaunchedEffect
        put = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        settling[0] = false
    }

    /** Puts the line [sentence] starts on at the top. */
    suspend fun goTo(sentence: Int) {
        if (sentence <= 0) list.scrollToItem(0)
        else {
            val b = blockOf(sentence)
            list.scrollToItem(b + 1)
            if (layouts[b] == null) withFrameNanos { }
            val at = startsOf(b).getOrElse(sentence - firsts[b]) { 0 }
            val line = layouts[b]?.let { l -> if (at < l.layoutInput.text.length) l.getLineForOffset(at) else 0 } ?: 0
            if (line > 0) list.scrollToItem(b + 1, layouts[b]!!.getLineTop(line).toInt())
        }
        put = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
    }

    /** The first sentence that starts on the screen. */
    fun top(): Int {
        val items = list.layoutInfo.visibleItemsInfo
        for (it in items) {
            val b = it.index - 1
            if (b < 0) { if (it.offset + it.size > 0 && it.offset >= 0) return 0 else continue }
            if (it.offset + it.size <= 0 || firsts[b + 1] == firsts[b]) continue
            if (read.blocks[b].heading) { if (it.offset > -it.size / 2) return firsts[b] else continue }
            val l = layouts[b] ?: return firsts[b]
            val y = -it.offset.toFloat()
            var line = if (y <= 0) 0 else l.getLineForVerticalPosition(y)
            if (y > l.getLineTop(line) + (l.getLineBottom(line) - l.getLineTop(line)) / 2) line++
            if (line >= l.lineCount) continue
            val char = l.getLineStart(line)
            startsOf(b).indexOfFirst { c -> c >= char }.takeIf { k -> k >= 0 }?.let { k -> return firsts[b] + k }
        }
        return items.lastOrNull { it.index > 0 }?.let { (firsts[it.index] - 1).coerceAtLeast(0) } ?: 0
    }
    fun padOf(b: Int) = if (isHeading(b)) headPad else 0f

    /** The line on the screen that holds the first or last letter of [s], with its edge as the left side; null when it's away. */
    fun edge(s: Span, first: Boolean): Rect? {
        val b = if (first) s.from else s.to
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == b + 1 } ?: return null
        val l = layouts[b] ?: return null
        if (l.layoutInput.text.isEmpty()) return null
        return endOf(l, s, first).translate(sidePx, item.offset + padOf(b))
    }

    /** The paragraph and letter at [pos] in the list, or the nearest ones. */
    fun letterAt(pos: Offset): Pair<Int, Int>? {
        val items = list.layoutInfo.visibleItemsInfo.filter { it.index > 0 && layouts[it.index - 1] != null }
        val item = items.lastOrNull { it.offset <= pos.y } ?: items.firstOrNull() ?: return null
        val b = item.index - 1
        return b to layouts.getValue(b).getOffsetForPosition(Offset(pos.x - sidePx, pos.y - item.offset - padOf(b)))
    }

    fun onScreen(s: Span): Boolean {
        val end = list.layoutInfo.viewportEndOffset
        val top = edge(s, true)?.top
        val bottom = edge(s, false)?.bottom
        return if (top != null && bottom != null) bottom > 0 && top < end
        else list.layoutInfo.visibleItemsInfo.any { it.index - 1 in s.from..s.to && (it.index - 1 != s.from || top == null || top < end) && (it.index - 1 != s.to || bottom == null || bottom > 0) }
    }
    val pickNow by rememberUpdatedState(pick)
    // The picked words while one of their ends is dragged, and where the finger holds that end.
    var stretched by remember { mutableStateOf<Span?>(null) }
    var pull by remember { mutableStateOf<Pull?>(null) }

    fun tapAt(b: Int, letter: Int) {
        if (firsts[b + 1] == firsts[b]) return
        val now = pickNow
        // Tapped again, it's let go.
        if (now != null && now.span.holds(b, letter)) { onPlace(top()); return }
        onPick(lineAt(read, kept, startsOf(b), b, letter))
    }

    LaunchedEffect(p) {
        goTo(from)
        if (found != null) onPlace(from)
        if (found == null && from > 0) { lit = from; delay(SHOW_PLACE_MS); if (lit == from) lit = -1 }
    }
    LaunchedEffect(going) {
        val g = going ?: return@LaunchedEffect
        goTo(g)
        lit = g
        onGone()
    }
    LaunchedEffect(p) {
        snapshotFlow { Triple(list.isScrollInProgress, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }.collect { (moving, i, off) ->
            if (moving || settling[0] || pull != null || put == null || put == i to off) return@collect
            put = i to off
            if (pickNow?.let { onScreen(it.span) } == true) return@collect
            lit = -1
            onPlace(top())
        }
    }

    // Held near the top or bottom, the text moves along under the finger.
    LaunchedEffect(pull != null) {
        while (pull != null) {
            withFrameNanos { }
            val h = pull ?: break
            val high = list.layoutInfo.viewportSize.height
            val by = when {
                h.at.y > high * 0.82f -> (h.at.y - high * 0.82f) * 0.12f
                h.at.y < high * 0.06f -> (h.at.y - high * 0.06f) * 0.2f
                else -> 0f
            }
            if (by == 0f) continue
            list.scrollBy(by)
            letterAt(h.at)?.let { (b, c) -> stretched = Marks.drag(read.blocks, stretched ?: break, h.first, b, if (h.first) c else c - 1) }
        }
    }
    LaunchedEffect(pull != null) { onPull(pull != null) }
    // Words picked low on the screen come up from under the bar, as far as their start stays in view.
    val bar = with(density) { 116.dp.toPx() }
    LaunchedEffect(pick?.span) {
        withFrameNanos { }
        val s = pick?.span?.takeIf { pull == null } ?: return@LaunchedEffect
        val over = (edge(s, false) ?: return@LaunchedEffect).bottom - (list.layoutInfo.viewportEndOffset - bar)
        val room = (edge(s, true)?.top ?: 0f) - headPad * 2
        if (minOf(over, room) > 1f) list.animateScrollBy(minOf(over, room))
    }
    val haptic = LocalHapticFeedback.current
    // The newest one: a tap is judged by what's highlighted and picked now.
    // (Not ::tapAt: two references to one function count as equal, and the first would stay.)
    val tap by rememberUpdatedState { b: Int, letter: Int -> tapAt(b, letter) }
    val hold by rememberUpdatedState { b: Int, letter: Int, spot: LayoutCoordinates ->
        val l = layouts[b]
        val h = wordHeld(read, p, firsts, startsOf(b), b, letter)
        if (l != null && h != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onHold(HeldWord(h.word, h.before, h.at, wordBox(l, spot, h.span.start, h.span.end)), h.span)
        }
    }
    val pencil = painterResource(R.drawable.ic_note)

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("reading"),
        state = list,
        contentPadding = PaddingValues(side, 0.dp, side, 128.dp),
    ) {
        item(key = "title") {
            ReadingHead(vm, read, onMove)
        }
        itemsIndexed(read.blocks, key = { i, _ -> i }) { i, b ->
            val look = LocalLook.current
            val heading = isHeading(i)
            val mark = if (found != null && i in found) {
                Modifier.background(look.highlight, RoundedCornerShape(12.dp)).then(if (i == found.first) Modifier.testTag("foundPassage") else Modifier)
            } else Modifier
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            val n = b.text.length
            val span = stretched ?: pick?.span
            // The words picked here, or the line of the place just come to.
            val words = wordsIn(i, n, kept, pick, span, held, if (pick == null) lit else -1, firsts, startsOf(i))
            val here = words.picked != null || words.lit != null
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val spot = remember { arrayOfNulls<LayoutCoordinates>(1) }
            Text(
                b.text,
                style = if (heading) title else body,
                onTextLayout = { layout = it; layouts[i] = it },
                modifier = Modifier.padding(top = if (heading) 12.dp else 0.dp, bottom = type.gap).then(mark).fillMaxWidth()
                    .testTag(if (here) "sentence-here" else "text-block")
                    .onGloballyPositioned { spot[0] = it }
                    .semantics { if (words.yellow.isNotEmpty()) stateDescription = "Highlighted" }
                    .drawBehind {
                        layout?.let { drawWords(it, i, words, look, pencil, muted) }
                    }
                    .pointerInput(p) {
                        detectTapGestures(onLongPress = { pos ->
                            val l = layout
                            val s = spot[0]?.takeIf { it.isAttached }
                            if (l != null && s != null) hold(i, l.getOffsetForPosition(pos), s)
                        }) { pos -> layout?.let { tap(i, it.getOffsetForPosition(pos)) } }
                    },
            )
        }
    }
    // The two ends of the picked words, to take in more or fewer.
    if (pick != null) for (first in listOf(true, false)) key(first) {
        StretchEnd(
            first, type.line, where = { (stretched ?: pickNow?.span)?.let { edge(it, first) } },
            onStart = { at -> stretched = pickNow?.span; pull = Pull(first, at) },
            onMove = { at ->
                pull = Pull(first, at)
                val s = stretched
                val to = letterAt(at)
                if (s != null && to != null) {
                    val next = Marks.drag(read.blocks, s, first, to.first, if (first) to.second else to.second - 1)
                    if (next != s) { stretched = next; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                }
            },
            onEnd = {
                val s = stretched
                pull = null
                put = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
                if (s != null && s != pickNow?.span) onStretch(s)
                stretched = null
            },
            onTap = { at -> letterAt(at)?.let { (b, c) -> tap(b, c) } },
        )
    }
    }
}

// ------------------------------------------------------------------ what the scrolling text and the two pages share

/** The first sentence of each paragraph, and one more at the end. A paragraph that says nothing (only a sign) holds none. */
internal fun firstSentences(read: Read, p: ListenState) = IntArray(read.blocks.size + 1).also { f ->
    var s = 0
    for (b in read.blocks.indices) { f[b] = s; while (s < p.paragraphs.size && p.paragraphs[s] == b) s++ }
    f[read.blocks.size] = s
}

/** The letters the sentences of paragraph [b] start at. */
internal fun sentenceStarts(read: Read, p: ListenState, firsts: IntArray, b: Int): IntArray =
    Written.starts(read.blocks[b].text, p.sentences.subList(firsts[b], firsts[b + 1]))

/** The edge where [s] starts or ends in a paragraph laid out as [l], as tall as its line. */
internal fun endOf(l: TextLayoutResult, s: Span, first: Boolean): Rect {
    val n = l.layoutInput.text.length
    val line = l.getLineForOffset((if (first) s.start else s.end - 1).coerceIn(0, n - 1))
    val x = when {
        first -> l.getHorizontalPosition(s.start.coerceAtMost(n), true)
        s.end >= l.getLineEnd(line, visibleEnd = true) -> l.getLineRight(line)
        else -> l.getHorizontalPosition(s.end, true)
    }
    return Rect(x, l.getLineTop(line), x, l.getLineBottom(line))
}

/** What a tap on [letter] of paragraph [b] picks: the highlight there, or its line, whose sentences begin at [at]. */
internal fun lineAt(read: Read, kept: List<Kept>, at: IntArray, b: Int, letter: Int): Pick {
    kept.firstOrNull { it.span.holds(b, letter) }?.let { return Pick(it.span, it.id) }
    val k = at.indexOfLast { it <= letter }.coerceAtLeast(0)
    val line = Marks.trimmed(read.blocks[b].text, b, at[k], at.getOrElse(k + 1) { read.blocks[b].text.length })
    // Part of the line is highlighted: that's what is picked.
    return kept.firstOrNull { it.span.touches(line) }?.let { Pick(it.span, it.id) } ?: Pick(line)
}

/** A word held in the text: itself, the one before it, where it is for the voice, and its letters. */
internal data class WordHeld(val word: String, val before: String?, val at: WordAt, val span: Span)

internal fun wordHeld(read: Read, p: ListenState, firsts: IntArray, at: IntArray, b: Int, letter: Int): WordHeld? {
    if (firsts[b + 1] == firsts[b]) return null
    val text = read.blocks[b].text
    val k = at.indexOfLast { it <= letter }.coerceAtLeast(0)
    // The words of its sentence as they're written, and the one the finger is on.
    val from = at.getOrElse(k) { 0 }
    val all = Regex("\\S+").findAll(text.substring(from, at.getOrElse(k + 1) { text.length })).toList()
    val w = all.indexOfFirst { letter - from <= it.range.last + 1 }
    val r = all.getOrNull(w)?.let { m -> Said.span(m.value)?.let { from + m.range.first + it.first..from + m.range.first + it.last } } ?: return null
    // The voice's own words may be more ("3" is "three"), so it's found there by which one of its kind it is.
    val word = text.substring(r)
    val nth = all.take(w).count { Said.bare(it.value) == word }
    val said = ListenState.splitWords(p.sentences[firsts[b] + k])
    val there = said.indices.filter { Said.bare(said[it]) == word }.getOrElse(nth) { w.coerceAtMost(said.size - 1) }
    return WordHeld(word, all.getOrNull(w - 1)?.value, WordAt(firsts[b] + k, there), Span(b, r.first, b, r.last + 1))
}

/** The letters of one paragraph that have something behind them. */
internal class WordsIn(val yellow: List<Pair<IntRange, Kept>>, val picked: IntRange?, val pickedIsKept: Boolean, val held: IntRange?, val lit: IntRange?)

/** [span] are the picked words as they're being dragged, and [lit] the sentence just come to, or -1. */
internal fun wordsIn(b: Int, length: Int, kept: List<Kept>, pick: Pick?, span: Span?, held: Span?, lit: Int, firsts: IntArray, starts: IntArray): WordsIn {
    val picked = span?.inBlock(b, length)
    val yellow = kept.filter { it.id != pick?.markId }.mapNotNull { k -> k.span.inBlock(b, length)?.let { it to k } } +
        (if (pick?.markId != null && picked != null) kept.filter { it.id == pick.markId }.map { picked to it } else emptyList())
    val line = if (lit in firsts[b] until firsts[b + 1]) (lit - firsts[b]).let { k -> starts.getOrElse(k) { 0 } until starts.getOrElse(k + 1) { length } } else null
    return WordsIn(yellow, picked, pick?.markId != null, held?.inBlock(b, length), line)
}

/** Draws what's behind the words of paragraph [b], laid out as [l]. */
internal fun DrawScope.drawWords(l: TextLayoutResult, b: Int, words: WordsIn, look: Look, pencil: Painter, muted: Color) {
    val pad = 6.dp.toPx()
    fun behind(r: IntRange, color: Color) = lineRects(l, r.first, r.last + 1).forEach {
        drawRoundRect(color, Offset(it.left - pad, it.top), Size(it.width + pad * 2, it.height), CornerRadius(pad * 2, pad * 2))
    }
    for ((r, k) in words.yellow) {
        behind(r, look.kept)
        // A pencil in the margin where a line with a note starts.
        if (k.moment.hasNote && b == k.span.from && r.first < l.layoutInput.text.length) {
            val line = l.getLineForOffset(r.first)
            val d = 14.dp.toPx()
            translate(-d - 3.dp.toPx(), (l.getLineTop(line) + l.getLineBottom(line) - d) / 2) { with(pencil) { draw(Size(d, d), colorFilter = ColorFilter.tint(muted)) } }
        }
    }
    if (words.picked != null && !words.pickedIsKept) behind(words.picked, look.highlight)
    words.held?.let { behind(it, look.highlight) }
    words.lit?.let { behind(it, look.highlight) }
}

/** What stands above the text: its title, where it's from, and what the app noticed about it. */
@Composable
internal fun ReadingHead(vm: AppViewModel, read: Read, onMove: () -> Unit) {
    Column(Modifier.padding(top = 8.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(read.title, style = MaterialTheme.typography.headlineMedium)
        Text(
            listOf(read.site, "about ${com.emilioeh.voicenotes.data.Today.minutesText(vm.core.reads.words(read).let { maxOf(1, (it + 75) / 150) })} to listen").filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (read.folderId == null) FolderIdeaBanner(vm, "read:${read.id}", onOther = onMove, modifier = Modifier.padding(vertical = 4.dp))
        val flaggedClaims by vm.core.connections.facts.flagged.collectAsStateWithLifecycle()
        FactFlags(flaggedClaims.filter { it.source == "read:${read.id}" })
    }
}

/** Where the finger holds an end of the picked words, in the list. */
private data class Pull(val first: Boolean, val at: Offset)

/** The round end of the picked words at [where], to drag. A tap on it is a tap on the text under it. */
@Composable
internal fun StretchEnd(first: Boolean, lineSp: Int, where: () -> Rect?, onStart: (Offset) -> Unit, onMove: (Offset) -> Unit, onEnd: () -> Unit, onTap: (Offset) -> Unit) {
    val look = LocalLook.current
    val density = LocalDensity.current
    val wide = 48.dp
    val room = 14.dp
    val high = with(density) { lineSp.sp.toDp() } + room * 2
    val at by rememberUpdatedState(where)
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    val tap by rememberUpdatedState(onTap)
    fun corner(r: Rect) = with(density) { Offset(r.left - wide.toPx() / 2 + (if (first) -4 else 4).dp.toPx(), r.top - room.toPx()) }
    Box(
        Modifier.offset { at()?.let { r -> corner(r).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } } ?: IntOffset(-10_000, 0) }
            .size(wide, high)
            .testTag(if (first) "pick-start" else "pick-end")
            .semantics { contentDescription = if (first) "Start of the picked words" else "End of the picked words" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val r = at() ?: return@awaitEachGesture
                    val touched = corner(r) + down.position
                    // The end follows the finger from where it was, so it stays in view beside it.
                    val from = Offset(r.left, (r.top + r.bottom) / 2)
                    var moved = Offset.Zero
                    var dragging = false
                    try {
                        while (true) {
                            val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) { if (!dragging) tap(touched); break }
                            moved += c.positionChange()
                            c.consume()
                            if (!dragging && moved.getDistance() > viewConfiguration.touchSlop) { dragging = true; start(from) }
                            if (dragging) move(from + moved)
                        }
                    } finally {
                        if (dragging) end()
                    }
                }
            }
            .drawBehind {
                val r = at() ?: return@drawBehind
                val x = size.width / 2
                val top = room.toPx()
                val bottom = top + r.height
                val ball = 8.dp.toPx()
                val y = if (first) top - ball / 2 else bottom + ball / 2
                drawLine(look.action, Offset(x, top), Offset(x, bottom), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(look.canvas, ball + 2.dp.toPx(), Offset(x, y))
                drawCircle(look.action, ball, Offset(x, y))
            },
    )
}

/** The paragraphs a search passage covers: from its first paragraph on through the ones whose words are in it. */
internal fun foundBlocks(blocks: List<com.emilioeh.voicenotes.listen.Block>, jump: Jump): IntRange? {
    if (jump.block !in blocks.indices) return null
    val text = jump.text.lowercase()
    var last = jump.block
    while (last + 1 < blocks.size && last - jump.block < 30) {
        val words = blocks[last + 1].text.trim().lowercase().take(40)
        if (words.isBlank() || !text.contains(words)) break
        last++
    }
    return jump.block..last
}
