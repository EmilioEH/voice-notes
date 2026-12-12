package com.emilioeh.voicenotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun VoiceNotesTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val colors = if (android.os.Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (dark) darkColorScheme() else lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun AppRoot(vm: AppViewModel, actions: AppActions) {
    val stack by vm.stack.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.snack.collect { snackbar.showSnackbar(it) }
    }

    BackHandler(enabled = stack.size > 1) { vm.back() }

    VoiceNotesTheme {
        val host = @Composable { SnackbarHost(snackbar) }
        when (val screen = stack.last()) {
            Screen.Home -> HomeScreen(vm, host, actions)
            is Screen.FolderView -> FolderScreen(vm, screen.id, host, actions)
            Screen.Storage -> StorageScreen(vm, host, actions)
            Screen.Recorder -> RecorderScreen(vm, host)
            is Screen.Detail -> DetailScreen(vm, screen.id, host)
            is Screen.Models -> ModelsScreen(vm, screen.tab, host)
            is Screen.HfBrowser -> HfBrowserScreen(vm, screen.kind, host)
            Screen.Runs -> RunsScreen(vm, host)
            Screen.VoiceLab -> VoiceLabScreen(vm, host)
        }
        val report by vm.crashReport.collectAsStateWithLifecycle()
        report?.let { CrashReportDialog(it, onClose = { vm.dismissCrashReport() }) }
    }
}

@Composable
private fun CrashReportDialog(report: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { androidx.compose.material3.Text("Voice Notes closed unexpectedly last time") },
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
                copyToClipboard(ctx, "Voice Notes error report", report)
                onClose()
            }) { androidx.compose.material3.Text("Copy and close") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { shareText(ctx, "Voice Notes error report", report) }) {
                androidx.compose.material3.Text("Share")
            }
        },
    )
}
