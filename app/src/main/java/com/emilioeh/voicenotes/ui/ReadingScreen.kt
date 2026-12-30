package com.emilioeh.voicenotes.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Written
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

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
    var picked by remember(id) { mutableStateOf(false) }
    var going by remember(id) { mutableStateOf<Int?>(null) }
    fun keep(sentence: Int, tapped: Boolean) {
        place = sentence
        picked = tapped
        if (jump == null || tapped) vm.placeAt(id, sentence, page?.sentences?.size ?: read.sentences)
    }
    LaunchedEffect(id) { if (jump == null) vm.core.reads.opened(id, Read.TEXT) }
    // Its number of sentences is known now, for how far along it is.
    LaunchedEffect(page) { page?.let { if (jump == null && read.sentences != it.sentences.size) vm.placeAt(id, place.coerceIn(0, maxOf(0, it.sentences.size - 1)), it.sentences.size) } }
    // Started from the headphones or the notification: that's the player's.
    val playing by remember(id) { vm.core.listener.state.map { it.readId == id && it.playing }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    LaunchedEffect(playing) { if (playing && jump == null) vm.replaceTop(Screen.Focus(id)) }

    var outline by remember { mutableStateOf(false) }
    val roomy = LocalConfiguration.current.screenWidthDp >= 360

    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(read.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton { vm.back() } },
                actions = {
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
        // Messages sit above the Listen button, never on it.
        snackbarHost = { Box(Modifier.padding(bottom = 80.dp)) { host() } },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // A long piece asks once whether to look for insights in it.
            val asking = asksForLinks(vm, read)
            AnimatedVisibility(asking) { LinksQuestion(vm, read, Modifier.readableWidth().padding(horizontal = 16.dp, vertical = 4.dp)) }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val p = page
                if (p == null) {
                    Text(
                        "Getting the page ready…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).testTag("reading-wait"),
                    )
                } else key(maxWidth) {
                    // A new width (folding, turning) lays the text out again, from the place it was at.
                    BookText(
                        vm, read, p, jump, start = place, going = going, onGone = { going = null }, picked = picked,
                        side = readableSide(maxWidth, 20.dp), onPlace = ::keep, onMove = { moving = true },
                    )
                }
                ActionPill(
                    text = if (picked) "Listen from here" else "Listen",
                    icon = R.drawable.ic_headphones,
                    onClick = { vm.listen(id, place) },
                    enabled = page?.sentences?.isNotEmpty() == true,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).testTag("listen"),
                )
            }
        }
    }
    val p = page
    if (outline && p != null) {
        val cum = remember(p.sentences) { IntArray(p.sentences.size + 1).also { c -> for (i in p.sentences.indices) c[i + 1] = c[i] + ListenState.splitWords(p.sentences[i]).size } }
        OutlineSheet(vm, p.copy(sentence = place), cum, onGo = { keep(it, tapped = false); going = it }, onListen = { vm.listen(id, it) }, onDismiss = { outline = false })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (read.url.startsWith("http")) "Delete this page?" else "Delete this from your list?") },
            text = {
                Text(
                    if (read.url.startsWith("http")) "It goes from your list, with its moments. The original page on the web isn't touched."
                    else "It goes from your list, with its moments. The original file isn't touched. Voice notes you recorded stay in your recordings.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteRead(read.id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** How long the place you left stays lit after the text opens there. */
private const val SHOW_PLACE_MS = 2_500L

/** The text itself, one item for each paragraph after the title, open at sentence [start]. */
@Composable
private fun BookText(
    vm: AppViewModel, read: Read, p: ListenState, jump: Jump?, start: Int, going: Int?, onGone: () -> Unit, picked: Boolean, side: Dp,
    onPlace: (Int, Boolean) -> Unit, onMove: () -> Unit,
) {
    // Which sentences each paragraph holds. One that says nothing (only a sign) holds none.
    val firsts = remember(p) {
        IntArray(read.blocks.size + 1).also { f ->
            var s = 0
            for (b in read.blocks.indices) { f[b] = s; while (s < p.paragraphs.size && p.paragraphs[s] == b) s++ }
            f[read.blocks.size] = s
        }
    }
    val found = remember(read.id, jump) { jump?.let { foundBlocks(read.blocks, it) } }
    val from = found?.let { firsts[it.first] } ?: start
    fun blockOf(sentence: Int) = p.paragraphs.getOrElse(sentence) { 0 }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (from <= 0) 0 else blockOf(from) + 1)
    val layouts = remember(p) { HashMap<Int, TextLayoutResult>() }
    val starts = remember(p) { HashMap<Int, IntArray>() }
    fun startsOf(b: Int) = starts.getOrPut(b) { Written.starts(read.blocks[b].text, p.sentences.subList(firsts[b], firsts[b + 1])) }
    var lit by remember { mutableIntStateOf(-1) }
    // Where the app itself last put the list, to tell its own moves from the reader's.
    var put by remember { mutableStateOf<Pair<Int, Int>?>(null) }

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
    fun onScreen(sentence: Int): Boolean {
        val b = blockOf(sentence)
        val it = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == b + 1 } ?: return false
        val l = layouts[b] ?: return true
        val at = startsOf(b).getOrElse(sentence - firsts[b]) { 0 }.coerceAtMost(l.layoutInput.text.length)
        val y = it.offset + l.getLineTop(l.getLineForOffset(at))
        return y >= 0 && y < list.layoutInfo.viewportEndOffset
    }

    LaunchedEffect(p) {
        goTo(from)
        if (found != null) onPlace(from, false)
        if (found == null && from > 0) { lit = from; delay(SHOW_PLACE_MS); if (lit == from) lit = -1 }
    }
    LaunchedEffect(going) {
        val g = going ?: return@LaunchedEffect
        goTo(g)
        lit = g
        onGone()
    }
    val tapped by rememberUpdatedState(picked)
    val now by rememberUpdatedState(start)
    LaunchedEffect(p) {
        snapshotFlow { Triple(list.isScrollInProgress, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }.collect { (moving, i, off) ->
            if (moving || put == null || put == i to off) return@collect
            put = i to off
            if (tapped && onScreen(now)) return@collect
            lit = -1
            onPlace(top(), false)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("reading"),
        state = list,
        contentPadding = PaddingValues(side, 0.dp, side, 128.dp),
    ) {
        item(key = "title") {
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
        itemsIndexed(read.blocks, key = { i, _ -> i }) { i, b ->
            val look = LocalLook.current
            val heading = b.heading || firsts[i + 1] > firsts[i] && p.headings.getOrElse(firsts[i]) { false }
            val mark = if (found != null && i in found) {
                Modifier.background(look.highlight, RoundedCornerShape(12.dp)).then(if (i == found.first) Modifier.testTag("foundPassage") else Modifier)
            } else Modifier
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            val shown = if (picked) start else lit
            val here = shown in firsts[i] until firsts[i + 1]
            val pad = with(LocalDensity.current) { 6.dp.toPx() }
            Text(
                b.text,
                style = if (heading) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp, lineHeight = 31.sp),
                onTextLayout = { layout = it; layouts[i] = it },
                modifier = Modifier.padding(top = if (heading) 12.dp else 0.dp, bottom = 14.dp).then(mark).fillMaxWidth()
                    .testTag(if (here) "sentence-here" else "text-block")
                    .drawBehind {
                        val l = layout ?: return@drawBehind
                        if (!here) return@drawBehind
                        val at = startsOf(i)
                        val k = shown - firsts[i]
                        lineRects(l, at.getOrElse(k) { 0 }, at.getOrElse(k + 1) { b.text.length }).forEach { r ->
                            drawRoundRect(look.highlight, Offset(r.left - pad, r.top), Size(r.width + pad * 2, r.height), CornerRadius(pad * 2, pad * 2))
                        }
                    }
                    .pointerInput(p) {
                        detectTapGestures { pos ->
                            val l = layout ?: return@detectTapGestures
                            if (firsts[i + 1] == firsts[i]) return@detectTapGestures
                            val off = l.getOffsetForPosition(pos)
                            val k = startsOf(i).indexOfLast { it <= off }.coerceAtLeast(0)
                            // Tapped again, it's let go.
                            val s = firsts[i] + k
                            if (tapped && now == s) onPlace(top(), false) else onPlace(s, true)
                        }
                    },
            )
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun MomentCard(m: com.emilioeh.voicenotes.listen.Moment, onListen: () -> Unit, onNote: (() -> Unit)?, onRemove: () -> Unit) {
    androidx.compose.material3.Card(
        modifier = Modifier.fillMaxWidth().testTag("moment"),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(m.text, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.AssistChip(onClick = onListen, label = { Text("Listen from here") })
                if (onNote != null) {
                    androidx.compose.material3.AssistChip(onClick = onNote, label = { Text("Your note") }, modifier = Modifier.testTag("moment-note"))
                }
                TextButton(onClick = onRemove) { Text("Remove") }
            }
        }
    }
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
