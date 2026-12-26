package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.work.RecordingService
import kotlin.math.ceil
import kotlin.math.floor

/** The pages on the bar (or the rail, unfolded). */
enum class Tab(val label: String, val icon: Int, val tag: String) {
    TODAY("Today", R.drawable.ic_today, "tab-today"),
    LIBRARY("Library", R.drawable.ic_library, "tab-library"),
    LINKS("Links", R.drawable.ic_link, "tab-links"),
}

/** True for the pages that show the bar or rail; the recorder, a note and the settings take the whole screen. */
val Screen.hasBar: Boolean
    get() = this is Screen.FolderView || this is Screen.Search || this is Screen.Recap ||
        this == Screen.Home || this == Screen.Library || this == Screen.Todos || this == Screen.Links

/** How much room the pages have: set by [HomeFrame] from the size of the window. */
@Immutable
data class Frame(
    /** The rail is at the side instead of the bar at the bottom. */
    val wide: Boolean = false,
    /** Two columns fit, with the gap between them on the fold. */
    val two: Boolean = false,
    /** The width of the left column when there are two. */
    val left: Dp = 0.dp,
    /** Room to leave at the end of a list so its last row clears the bar. */
    val bottom: Dp = 0.dp,
)

val LocalFrame = compositionLocalOf { Frame() }

private val RailWidth = 88.dp
private val WideSide = 24.dp
private val Gap = 24.dp

/** Below this the bar sits at the bottom; from here up there's a rail at the side. */
private val WideFrom = 700.dp
private val TwoFrom = 840.dp

/**
 * What stays put while the pages change: the bar with Today, Library and Links and the round Record
 * button beside it, or a rail at the side when the phone is unfolded.
 */
@Composable
fun HomeFrame(vm: AppViewModel, stack: List<Screen>, actions: AppActions, snackbar: @Composable () -> Unit, content: @Composable () -> Unit) {
    val here = stack.last()
    val tab = when {
        Screen.Links in stack -> Tab.LINKS
        Screen.Library in stack -> Tab.LIBRARY
        else -> Tab.TODAY
    }
    val folderId = (here as? Screen.FolderView)?.id ?: (here as? Screen.Search)?.folderId
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Surface(color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= WideFrom
            // Three buttons under the bar take more room than the thin line you swipe on.
            val dockBottom = if (nav > 32.dp) nav + 8.dp else maxOf(22.dp, nav)
            val frame = Frame(
                wide = wide,
                two = maxWidth >= TwoFrom,
                // The middle of the gap is the middle of the screen, which is where the phone folds.
                left = maxWidth / 2 - Gap / 2 - RailWidth - WideSide,
                bottom = if (wide) nav + 20.dp else dockBottom + 90.dp,
            )
            CompositionLocalProvider(LocalFrame provides frame) {
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        Rail(vm, tab, search = here is Screen.Search, nav) { RecordRound(vm, actions, folderId, rail = true) }
                        Box(Modifier.weight(1f).fillMaxHeight()) { content() }
                    }
                } else {
                    content()
                    val canvas = LocalLook.current.canvas
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(dockBottom + 90.dp)
                            .background(Brush.verticalGradient(0f to canvas.copy(alpha = 0f), 0.62f to canvas)),
                    )
                    Row(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = dockBottom),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Dock(vm, tab, Modifier.weight(1f))
                        RecordRound(vm, actions, folderId, rail = false)
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(start = if (wide) RailWidth else 0.dp, bottom = if (wide) nav else dockBottom + 76.dp)
                        .widthIn(max = 600.dp),
                ) { snackbar() }
            }
        }
    }
}

/** The bar and rail keep their size when the phone's text is set very large, so their words stop growing there. */
@Composable
private fun SteadyText(content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, 1.2f)), content = content)
}

@Composable
private fun Dock(vm: AppViewModel, tab: Tab, modifier: Modifier) {
    val ink = homeInk
    val at = slidingTo(tab.ordinal)
    Row(
        modifier.testTag("bar").height(70.dp).clip(RoundedCornerShape(35.dp)).background(ink.dock).padding(7.dp).drawBehind {
            val w = size.width / Tab.entries.size
            // At rest it's exactly the button. The row shares out the odd pixels from its start.
            val rest = at.value == tab.ordinal.toFloat()
            fun edge(x: Float) = if (!rest) x else if (w - floor(w) < 0.5f) ceil(x - 0.01f) else floor(x + 0.01f)
            val left = edge(at.value * w)
            drawRoundRect(ink.selected, Offset(left, 0f), Size(edge((at.value + 1f) * w) - left, size.height), CornerRadius(28.dp.toPx()))
        },
    ) {
        Tab.entries.forEach { t ->
            TabButton(t.label, t.icon, t == tab, t.tag, RoundedCornerShape(28.dp), Modifier.weight(1f).fillMaxHeight()) { vm.showTab(t) }
        }
    }
}

@Composable
private fun Rail(vm: AppViewModel, tab: Tab, search: Boolean, nav: Dp, record: @Composable () -> Unit) {
    val ink = homeInk
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // In the light look the phone's clock is dark, so the rail starts under it.
    val under = if (ink.dark) 0.dp else top
    val shape = if (under > 0.dp) RoundedCornerShape(topEnd = 24.dp) else RectangleShape
    BoxWithConstraints(Modifier.testTag("rail").padding(top = under).width(RailWidth).fillMaxHeight().clip(shape).background(ink.dock)) {
        // A folded phone held sideways is wide but low: leave the mark out so every button fits.
        val low = maxHeight < 560.dp
        Column(
            Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, top = top - under + if (low) 4.dp else 16.dp, bottom = maxOf(nav, if (low) 8.dp else 22.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!low) {
                VoxLogo()
                Spacer(Modifier.height(28.dp))
            }
            val item = Modifier.size(68.dp, 62.dp)
            val shape = RoundedCornerShape(22.dp)
            val at = slidingTo(if (search) Tab.entries.size else tab.ordinal)
            Column(
                Modifier.drawBehind {
                    drawRoundRect(ink.selected, Offset(0f, at.value * (62 + 6).dp.toPx()), Size(size.width, 62.dp.toPx()), CornerRadius(22.dp.toPx()))
                },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Tab.entries.forEach { t -> TabButton(t.label, t.icon, t == tab && !search, t.tag, shape, item) { vm.showTab(t) } }
                TabButton("Search", R.drawable.ic_search, search, "search", shape, item) { vm.openSearch() }
            }
            Spacer(Modifier.weight(1f))
            record()
        }
    }
}

/** Where the highlight is on its way to button [to]: it slides there and goes 9% too far. */
@Composable
private fun slidingTo(to: Int): State<Float> {
    val at = remember { Animatable(to.toFloat()) }
    val still = animationsOff()
    LaunchedEffect(to) { if (still) at.snapTo(to.toFloat()) else at.animateTo(to.toFloat(), spring(HIGHLIGHT_DAMPING, PANEL_STIFFNESS, 0.001f)) }
    return at.asState()
}

@Composable
private fun TabButton(label: String, icon: Int, on: Boolean, tag: String, shape: RoundedCornerShape, modifier: Modifier, onClick: () -> Unit) {
    val ink = homeInk
    val fg by animateColorAsState(if (on) ink.onSelected else ink.dockMute, tween(150), label = "tab")
    Column(
        modifier.clip(shape).clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), null, tint = fg, modifier = Modifier.size(24.dp))
        SteadyText {
            Text(label, color = fg, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 17.sp), maxLines = 1)
        }
    }
}

/**
 * The round Record button. While a recording runs it shows a stop square and the time, and a tap
 * opens the recorder. Inside a folder, what's recorded goes in that folder.
 */
@Composable
private fun RecordRound(vm: AppViewModel, actions: AppActions, folderId: String?, rail: Boolean) {
    val ink = homeInk
    val rec by RecordingService.state.collectAsStateWithLifecycle()
    val source = remember { MutableInteractionSource() }
    val live = rec.active
    val size = if (rail) 68.dp else 72.dp
    val shape = if (live) RoundedCornerShape(24.dp) else CircleShape
    Surface(
        onClick = { if (live) vm.navigate(Screen.Recorder) else actions.onRecord(folderId) },
        interactionSource = source,
        shape = shape,
        color = ink.record,
        contentColor = ink.onRecord,
        modifier = Modifier.squish(source)
            .shadow(if (ink.dark) 0.dp else 8.dp, shape, ambientColor = Color(0xFF963214), spotColor = Color(0xFF963214))
            .height(size).widthIn(min = size).spot("record")
            .testTag("record")
            .semantics { contentDescription = if (live) "Open the recorder" else "Record" },
    ) {
        if (!live) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) { IconRes(R.drawable.ic_mic, null, Modifier.size(32.dp)) }
        } else {
            val time: @Composable () -> Unit = {
                SteadyText {
                    Text(
                        formatDuration(rec.elapsedMs),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = if (rail) 15.sp else 18.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            val square: @Composable () -> Unit = { Box(Modifier.size(15.dp).clip(RoundedCornerShape(4.dp)).background(ink.onRecord)) }
            if (rail) Column(
                Modifier.padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
            ) { square(); time() }
            else Row(
                Modifier.padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) { square(); time() }
        }
    }
}

// ------------------------------------------------------------------ titles

/** The look's title font at [size]: a little bigger in the dark look, whose thin serif reads smaller. */
@Composable
fun homeTitle(size: Int, line: Int = size + 5): TextStyle {
    val k = if (LocalLook.current.dark) 1.1f else 1f
    return MaterialTheme.typography.titleLarge.copy(fontSize = (size * k).sp, lineHeight = (line * k).sp, lineBreak = LineBreak.Heading)
}

/** The line at the top of a page: a back arrow if there's somewhere to go back to, the title, then its buttons. */
@Composable
fun PageTop(title: String, modifier: Modifier = Modifier, small: String? = null, onBack: (() -> Unit)? = null, buttons: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        // The arrow lines up with the page's edge, not its round button's.
        val shift = if (onBack != null) (-10).dp else 0.dp
        if (onBack != null) Box(Modifier.offset(x = shift)) { BackButton(onBack) }
        Column(Modifier.weight(1f).offset(x = shift).padding(start = if (onBack == null) 2.dp else 0.dp, end = 6.dp)) {
            if (small != null) Text(small, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                title,
                style = if (onBack == null) homeTitle(33, 37) else homeTitle(28, 33),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("page-title"),
            )
        }
        buttons()
    }
}

/** A round button on a soft circle, like Search at the top of Today. */
@Composable
fun SoftButton(icon: @Composable () -> Unit, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape, color = homeInk.soft, contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.size(46.dp).graphicsLayer { alpha = if (enabled) 1f else 0.32f }.testTag(tag).semantics { contentDescription = label },
    ) { Box(contentAlignment = Alignment.Center) { icon() } }
}

/**
 * The buttons at the top right of Today, Library, Links and a folder: Search (on the rail when
 * unfolded), + and the menu. [folder] adds the folder's own choices to the menu, and what's added
 * goes in that folder.
 */
@Composable
fun RowScope.HomeTools(vm: AppViewModel, actions: AppActions, folderId: String? = null, menu: @Composable (close: () -> Unit) -> Unit = {}) {
    val wide = LocalFrame.current.wide
    var open by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    if (!wide || folderId != null) {
        SoftButton({ IconRes(R.drawable.ic_search, null) }, if (folderId == null) "Search everything" else "Search in this folder", if (folderId == null) "search" else "search-here") { vm.openSearch(folderId) }
        Spacer(Modifier.width(6.dp))
    }
    TopAddButton(
        listOf(
            AddChoice("Paste link", R.drawable.ic_link, "add-link") { link = true },
            AddChoice("Paste text", R.drawable.ic_paste, "add-text") { text = true },
            AddChoice("Upload file", R.drawable.ic_upload, "add-file") { actions.onImport(folderId) },
        ),
    )
    Box(Modifier.offset(x = 8.dp)) {
        OverflowButton { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(if (folderId == null) "New folder" else "New folder inside") }, onClick = { open = false; newFolder = true }, modifier = Modifier.testTag("menu-new-folder"))
            menu { open = false }
            if (folderId == null) {
                if (vm.core.settings.current.notraUri != null) {
                    DropdownMenuItem(text = { Text("Bring in Notra recordings") }, onClick = { open = false; vm.importFromNotra(pluggedIn = false) })
                }
                DropdownMenuItem(
                    text = { Text("Search everything (test)") },
                    onClick = { open = false; vm.navigate(Screen.SearchTest) },
                    modifier = Modifier.testTag("menuSearchTest"),
                )
                // Storage and BOYA Notra live in Settings, so there's one way in to each.
                DropdownMenuItem(text = { Text("Models and settings") }, onClick = { open = false; vm.navigate(Screen.Models()) })
            }
        }
    }
    if (link) PasteLinkDialog(onDismiss = { link = false }) { l -> link = false; vm.importLink(l, folderId) }
    if (text) PasteTextDialog(onDismiss = { text = false }) { t, title -> text = false; vm.importText(t, title, folderId) }
    if (newFolder) NameDialog(title = "New folder", initial = "", confirm = "Create", onDismiss = { newFolder = false }) { name ->
        newFolder = false
        vm.createFolder(name, folderId)
        vm.message("Made the folder $name")
    }
}

// ------------------------------------------------------------------ a page's columns

/**
 * A page under its [top] line. Folded it's one list, with [left] above [right]; unfolded the two sit
 * side by side, each scrolling by itself, with the gap between them on the fold. When [topScrolls]
 * is set the top line scrolls away with the list on the folded phone, to give the page more room.
 */
@Composable
fun HomePage(
    tag: String,
    top: @Composable () -> Unit,
    left: LazyListScope.() -> Unit,
    right: (LazyListScope.() -> Unit)? = null,
    topScrolls: Boolean = false,
    spacing: Dp = 12.dp,
    state: LazyListState = rememberLazyListState(),
) {
    val frame = LocalFrame.current
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Just switched to: the title line first, then the rows one after another.
    val arrive = LocalArrive.current
    fun lines(list: LazyListScope, first: Int, rows: LazyListScope.() -> Unit) { if (arrive == null) list.rows() else ArrivingList(list, arrive, first).rows() }
    val end = PaddingValues(top = 8.dp, bottom = frame.bottom)
    if (frame.wide || !topScrolls) {
        Column(Modifier.fillMaxSize().padding(top = bar + if (frame.wide) 12.dp else 4.dp)) {
            val edge = if (frame.wide) WideSide else 16.dp
            // Over one column the title lines up with the list, which stays narrow enough to read.
            BoxWithConstraints { Box(Modifier.arrives(arrive, 0).padding(horizontal = if (frame.two && right != null) edge else readableSide(maxWidth, edge))) { top() } }
            if (frame.two && right != null) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        Modifier.padding(start = WideSide).width(frame.left).fillMaxHeight().testTag(tag), state,
                        contentPadding = end, verticalArrangement = Arrangement.spacedBy(spacing),
                    ) { lines(this, 1, left) }
                    Spacer(Modifier.width(Gap))
                    LazyColumn(
                        Modifier.weight(1f).padding(end = WideSide).fillMaxHeight().testTag("$tag-right"),
                        contentPadding = end, verticalArrangement = Arrangement.spacedBy(spacing),
                    ) { lines(this, 1, right) }
                }
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val side = readableSide(maxWidth, edge)
                    LazyColumn(
                        Modifier.fillMaxSize().testTag(tag), state,
                        contentPadding = PaddingValues(side, 8.dp, side, frame.bottom), verticalArrangement = Arrangement.spacedBy(spacing),
                    ) { lines(this, 1) { left(); right?.invoke(this) } }
                }
            }
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().testTag(tag), state,
            contentPadding = PaddingValues(16.dp, bar + 4.dp, 16.dp, frame.bottom), verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            lines(this, 0) {
                item(key = "top") { top() }
                left()
                right?.invoke(this)
            }
        }
        // Once the page scrolls, its rows fade out under the clock instead of running through it.
        val scrolled by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0 } }
        if (scrolled && bar > 0.dp) {
            val canvas = LocalLook.current.canvas
            Box(Modifier.fillMaxWidth().height(bar + 12.dp).background(Brush.verticalGradient(0.7f to canvas, 1f to canvas.copy(alpha = 0f))))
        }
    }
}

/** A heading in a page, with an optional button at its end. */
@Composable
fun HomeHead(text: String, size: Int = 22, action: String? = null, actionTag: String = "", onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp).padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = homeTitle(size, size + 6), modifier = Modifier.weight(1f))
        if (action != null) LinkText(action, actionTag, onAction)
    }
}

/** A small button that's only words, in the look's accent color. */
@Composable
fun LinkText(text: String, tag: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Int? = null) {
    Row(
        modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 4.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        val c = homeInk.accent
        if (icon != null) androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(icon), null, tint = c, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = c, maxLines = 1)
    }
}
