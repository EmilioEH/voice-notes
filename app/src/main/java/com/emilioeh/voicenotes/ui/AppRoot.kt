package com.emilioeh.voicenotes.ui

import kotlinx.coroutines.flow.collectLatest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

@Composable
fun AppRoot(vm: AppViewModel, actions: AppActions, opening: Opening? = null) {
    val stack by vm.stack.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    Trail.add("root composes $stack")
    androidx.compose.runtime.SideEffect { Trail.add("root applied $stack") }
    LaunchedEffect(Unit) { vm.stack.collect { Trail.add("flow says $it") } }

    LaunchedEffect(Unit) {
        vm.snack.collect { text ->
            // Once the file or page is open, the message that it's on its way has nothing left to say.
            if (text.startsWith("Getting the ")) coroutineScope {
                val showing = launch { snackbar.showSnackbar(text) }
                vm.fetching.first { busy -> !busy }
                showing.cancel()
            } else snackbar.showSnackbar(text)
        }
    }
    LaunchedEffect(Unit) {
        // A newer message replaces the one showing, so Undo always undoes the last thing done.
        vm.undoSnack.collectLatest { s ->
            val r = snackbar.showSnackbar(s.text, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) s.undo()
        }
    }

    BackHandler(enabled = stack.size > 1) { vm.back() }

    val settings by vm.core.settings.values.collectAsStateWithLifecycle()
    VoiceNotesTheme(settings.theme) {
        val host = @Composable { SnackbarHost(snackbar) }
        val look = LocalLook.current
        // One canvas for every screen: cream for Voice Confetti, night with drifting orbs for Night Glow.
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier
                .fillMaxSize()
                .background(look.canvas),
        ) {
        // Only the dark look has orbs: without them there's no clock to run, and the screen can rest.
        val drift = if (look.orbs.isNotEmpty()) rememberDrift() else remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        if (look.orbs.isNotEmpty()) androidx.compose.foundation.Canvas(androidx.compose.ui.Modifier.fillMaxSize()) { drawOrbs(look.orbs, drift.value, 0f, size) }
        val spots = remember { Spots() }
        val flight = remember { Flight() }
        val moves = remember { Pages(spots) }
        val still = animationsOff()
        val job by vm.core.jobs.current.collectAsStateWithLifecycle()
        val recorder by com.emilioeh.voicenotes.work.RecordingService.state.collectAsStateWithLifecycle()
        val top = stack.last()
        // Each page keeps its place (how far it was scrolled, the day it was on) while something is
        // open on top of it, and forgets it once it's closed.
        val pages = rememberSaveableStateHolder()
        fun keyAt(i: Int) = "$i ${stack[i]}"
        val open = stack.indices.map { keyAt(it) }
        val kept = rememberSaveable { mutableListOf<String>() }
        LaunchedEffect(open) {
            (kept - open.toSet()).forEach { pages.removeState(it) }
            kept.clear(); kept.addAll(open)
        }
        moves.follow(stack, still)
        // A recording was just stopped and its page opens: the button's circle flies to its shape there.
        if (top is Screen.Detail && vm.justStopped == top.id) {
            val stop = spots.rect("stop")
            val from = stop ?: spots.rect("record")
            if (from != null && !still) {
                flight.from = from
                flight.start = if (stop != null) MaterialTheme.colorScheme.secondaryContainer else homeInk.record
                flight.mark = if (stop != null) MaterialTheme.colorScheme.onSecondaryContainer else homeInk.onRecord
                flight.landed = null
                flight.id = top.id
            }
            vm.justStopped = null
        }
        CompositionLocalProvider(
            LocalDrift provides drift, LocalSpots provides spots, LocalFlight provides flight,
            LocalWorkingOn provides (job?.job?.recordingId ?: recorder.finishingId),
        ) {
        // The first thing a new app asks. A recording started from outside still shows its own page.
        if (!settings.folderAsked && top != Screen.Recorder) WelcomeScreen(vm, actions, host)
        else {
            moves.ended // read, so a page whose move is over is let go
            val now = moves.all
            // Pages with the bar share one frame, which stays put; the others cover it.
            val inFrame = now.filter { it.screen.hasBar }
            if (inFrame.isNotEmpty()) HomeFrame(vm, stack.filter { it.hasBar }.ifEmpty { listOf(Screen.Home) }, actions, if (top.hasBar) host else ({})) {
                inFrame.forEach { p ->
                    key(p.key) { PageBox(p, moves) { pages.SaveableStateProvider(p.key) { HomePages(vm, p.screen, actions) } } }
                }
            }
            now.filter { !it.screen.hasBar }.forEach { p ->
                key(p.key) { PageBox(p, moves) { CoverPage(vm, p.screen, if (p.leaving) ({}) else host, actions) } }
            }
        }
        FlightLayer(flight, spots, homeInk.record, LocalDensity.current.density)
        }
        opening?.let { OpeningLayer(it) }
        }
        val report by vm.crashReport.collectAsStateWithLifecycle()
        report?.let { CrashReportDialog(it, onClose = { vm.dismissCrashReport() }) }
    }
}

/** The pages that take the whole screen. */
@Composable
private fun CoverPage(vm: AppViewModel, screen: Screen, host: @Composable () -> Unit, actions: AppActions) {
    when (screen) {
        Screen.Recorder -> RecorderScreen(vm, host)
        is Screen.Detail -> DetailScreen(vm, screen.id, host, screen.jump)
        Screen.Settings -> SettingsScreen(vm, host)
        is Screen.SettingsPage -> SettingsPageScreen(vm, screen.page, screen.at, host, actions)
        is Screen.HfBrowser -> HfBrowserScreen(vm, screen.kind, host)
        Screen.Runs -> RunsScreen(vm, host)
        is Screen.Reading -> ReadingScreen(vm, screen.id, host, screen.jump)
        is Screen.Focus -> FocusScreen(vm, screen.id, host)
        Screen.SearchTest -> SearchTestScreen(vm, host)
        else -> Unit
    }
}

/** The pages that sit inside [HomeFrame], with the bar or rail around them. */
@Composable
private fun HomePages(vm: AppViewModel, screen: Screen, actions: AppActions) {
    when (screen) {
        Screen.Home -> TodayScreen(vm, actions)
        Screen.Library -> LibraryScreen(vm, actions)
        is Screen.FolderView -> FolderScreen(vm, screen.id, actions)
        is Screen.Search -> SearchScreen(vm, screen.folderId)
        Screen.Todos -> TodosScreen(vm)
        is Screen.Recap -> RecapScreen(vm, screen.day)
        Screen.Links -> ConnectionsScreen(vm, actions)
        else -> Unit
    }
}

@Composable
private fun CrashReportDialog(report: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { androidx.compose.material3.Text("Vox Motif closed unexpectedly last time") },
        text = {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Text(
                    "Copy this and send it to Claude so the problem can be fixed.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.padding(4.dp))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    androidx.compose.material3.Text(
                        report,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        modifier = androidx.compose.ui.Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                copyToClipboard(ctx, "Vox Motif error report", report)
                onClose()
            }) { androidx.compose.material3.Text("Copy and close") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { shareText(ctx, "Vox Motif error report", report) }) {
                androidx.compose.material3.Text("Share")
            }
        },
    )
}
