package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.work.RecordingService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecorderScreen(vm: AppViewModel, host: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val s by RecordingService.state.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (s.paused) "Paused" else "Recording") },
                navigationIcon = { TextButton(onClick = { vm.back() }) { Text("Back") } },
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
            Spacer(Modifier.height(32.dp))
            // Level meter: a circle that grows with the input level.
            val level = if (s.paused) 0f else s.level.coerceIn(0f, 1f)
            Box(Modifier.size(180.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size((80 + 100 * level).dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                )
                IconRes(R.drawable.ic_mic, null, Modifier.size(48.dp))
            }
            Spacer(Modifier.height(32.dp))
            Text(
                "Keeps recording with the screen off. You can leave this screen.",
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
