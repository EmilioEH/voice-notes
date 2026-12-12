package com.emilioeh.voicenotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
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
fun AppRoot(vm: AppViewModel, onRecord: () -> Unit, onImport: () -> Unit) {
    val stack by vm.stack.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.snack.collect { snackbar.showSnackbar(it) }
    }

    BackHandler(enabled = stack.size > 1) { vm.back() }

    VoiceNotesTheme {
        val host = @Composable { SnackbarHost(snackbar) }
        when (val screen = stack.last()) {
            Screen.Home -> HomeScreen(vm, host, onRecord, onImport)
            Screen.Recorder -> RecorderScreen(vm, host)
            is Screen.Detail -> DetailScreen(vm, screen.id, host)
            is Screen.Models -> ModelsScreen(vm, screen.tab, host)
            is Screen.HfBrowser -> HfBrowserScreen(vm, screen.kind, host)
        }
    }
}
