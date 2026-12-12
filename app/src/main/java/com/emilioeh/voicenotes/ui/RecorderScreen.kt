package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.delay

private const val WAVE_BARS = 64

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecorderScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val s by RecordingService.state.collectAsStateWithLifecycle()

    // The last few seconds of input level, newest on the right.
    val levels = remember { mutableStateListOf<Float>().apply { repeat(WAVE_BARS) { add(0f) } } }
    LaunchedEffect(Unit) {
        while (true) {
            val cur = RecordingService.state.value
            val l = if (cur.paused || !cur.active) 0f else cur.level.coerceIn(0f, 1f)
            levels.removeAt(0)
            levels.add(l)
            delay(80)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (s.paused) "Paused" else "Recording") },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(formatDuration(s.elapsedMs), style = MaterialTheme.typography.displayLarge)
            Spacer(Modifier.height(24.dp))
            Waveform(levels, Modifier.fillMaxWidth().height(120.dp))
            Spacer(Modifier.height(24.dp))

            OutlinedButton(
                onClick = { RecordingService.send(ctx, RecordingService.ACTION_BOOKMARK) },
                enabled = s.active,
                modifier = Modifier.height(48.dp),
            ) {
                Icon(Icons.Filled.Star, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Mark this moment")
            }
            if (s.bookmarks.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.bookmarks.forEach { at -> AssistChip(onClick = {}, label = { Text(formatDuration(at)) }) }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                if (s.bookmarks.isEmpty()) "Keeps recording with the screen off. Marks show up in the transcript."
                else "Keeps recording with the screen off. You can leave this screen.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(32.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = {
                        RecordingService.send(ctx, if (s.paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE)
                    },
                    enabled = s.active,
                    modifier = Modifier.weight(1f).height(56.dp),
                ) {
                    IconRes(if (s.paused) R.drawable.ic_play else R.drawable.ic_pause, null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (s.paused) "Resume" else "Pause")
                }
                Button(
                    onClick = { RecordingService.send(ctx, RecordingService.ACTION_STOP) },
                    enabled = s.active,
                    modifier = Modifier.weight(1f).height(56.dp),
                ) {
                    IconRes(R.drawable.ic_stop, null)
                    Spacer(Modifier.size(8.dp))
                    Text("Stop and save")
                }
            }
        }
    }
}

/** Bars for the recent input level, mirrored around the middle like a recorder's waveform. */
@Composable
private fun Waveform(levels: List<Float>, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val quiet = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val n = levels.size
        if (n == 0) return@Canvas
        val slot = size.width / n
        val bar = (slot * 0.6f).coerceAtLeast(2f)
        val mid = size.height / 2
        levels.forEachIndexed { i, raw ->
            // Speech sits low on a linear scale, so lift quiet sounds a little.
            val l = kotlin.math.sqrt(raw.coerceIn(0f, 1f))
            val h = (size.height * l).coerceAtLeast(4f)
            drawRoundRect(
                color = if (raw < 0.01f) quiet else color,
                topLeft = Offset(i * slot + (slot - bar) / 2, mid - h / 2),
                size = Size(bar, h),
                cornerRadius = CornerRadius(bar / 2, bar / 2),
            )
        }
    }
}
