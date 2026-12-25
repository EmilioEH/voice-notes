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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun AppRoot(vm: AppViewModel, actions: AppActions) {
    val stack by vm.stack.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.snack.collect { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        // A newer message replaces the one showing, so Undo always undoes the last thing done.
        vm.undoSnack.collectLatest { s ->
            val r = snackbar.showSnackbar(s.text, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) s.undo()
        }
    }

    BackHandler(enabled = stack.size > 1) { vm.back() }

    VoiceNotesTheme {
        val host = @Composable { SnackbarHost(snackbar) }
        val look = LocalLook.current
        // One canvas for every screen: cream for Voice Confetti, night with drifting orbs for Night Glow.
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier
                .fillMaxSize()
                .background(look.canvas),
        ) {
        GlowBackdrop(look.orbs, energy = { 0f })
        val settings by vm.core.settings.values.collectAsStateWithLifecycle()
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
        // The first thing a new app asks. A recording started from outside still shows its own page.
        if (!settings.folderAsked && top != Screen.Recorder) WelcomeScreen(vm, actions, host)
        else if (top.hasBar) {
            HomeFrame(vm, stack, actions, host) {
                pages.SaveableStateProvider(open.last()) { HomePages(vm, top, actions) }
            }
        } else when (top) {
            Screen.Storage -> StorageScreen(vm, host, actions)
            Screen.Recorder -> RecorderScreen(vm, host)
            is Screen.Detail -> DetailScreen(vm, top.id, host, top.jump)
            is Screen.Models -> ModelsScreen(vm, top.tab, host)
            is Screen.HfBrowser -> HfBrowserScreen(vm, top.kind, host)
            Screen.Runs -> RunsScreen(vm, host)
            is Screen.Reading -> ReadingScreen(vm, top.id, host, top.jump)
            is Screen.Focus -> FocusScreen(vm, top.id, host)
            Screen.SearchTest -> SearchTestScreen(vm, host)
            else -> Unit
        }
        }
        val report by vm.crashReport.collectAsStateWithLifecycle()
        report?.let { CrashReportDialog(it, onClose = { vm.dismissCrashReport() }) }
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
