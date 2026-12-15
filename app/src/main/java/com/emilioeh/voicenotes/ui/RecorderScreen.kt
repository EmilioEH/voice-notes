package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.audio.EarbudsMic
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

    val look = LocalLook.current
    val voice by androidx.compose.animation.core.animateFloatAsState(
        if (s.paused || !s.active) 0f else kotlin.math.sqrt(s.level.coerceIn(0f, 1f)),
        androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 300f),
        label = "voice",
    )

    Box(Modifier.fillMaxSize()) {
    // Night Glow's orbs swell with the voice.
    GlowBackdrop(look.orbs, energy = { voice })
    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(if (s.paused) "Paused" else "Recording") },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        // The middle scrolls when the screen is short (folded, big text); the controls stay
        // pinned above the gesture bar so they are never squeezed or hidden.
        Column(Modifier.fillMaxSize().padding(pad)) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val short = maxHeight < 440.dp
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = maxHeight)
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(if (short) 120.dp else 180.dp), contentAlignment = Alignment.Center) {
                        // The note's shape breathes with the voice.
                        NoteGlyph(
                            NoteKind.SOLO,
                            (if (look.dark) NightGlow.Lavender else Confetti.Violet).copy(alpha = if (s.paused) 0.35f else 1f),
                            size = if (short) 92.dp else 140.dp,
                            grow = breath(voice),
                        )
                    }
                    Spacer(Modifier.height(if (short) 8.dp else 16.dp))
                    Text(formatDuration(s.elapsedMs), style = MaterialTheme.typography.displayLarge)
                    Spacer(Modifier.height(if (short) 12.dp else 24.dp))
                    Waveform(levels, Modifier.widthIn(max = 640.dp).fillMaxWidth().height(if (short) 64.dp else 96.dp))
                    if (s.bookmarks.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            s.bookmarks.forEach { at -> FactChip("★ " + formatDuration(at)) }
                        }
                    }
                    if (s.mic.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        FactChip(if (s.mic == EarbudsMic.PHONE) "Recording from the phone mic" else "Recording from ${s.mic}")
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (s.bookmarks.isEmpty()) "Keeps recording with the screen off. Marks show up in the transcript."
                        else "Keeps recording with the screen off. You can leave this screen.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 560.dp),
                    )
                }
            }
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally)
                    .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ActionPill(
                    "Mark this moment",
                    onClick = { RecordingService.send(ctx, RecordingService.ACTION_BOOKMARK) },
                    main = false,
                    enabled = s.active,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    ActionPill(
                        if (s.paused) "Resume" else "Pause",
                        onClick = {
                            RecordingService.send(ctx, if (s.paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE)
                        },
                        icon = if (s.paused) R.drawable.ic_play else R.drawable.ic_pause,
                        main = false,
                        enabled = s.active,
                        modifier = Modifier.weight(1f),
                    )
                    ActionPill(
                        "Stop and save",
                        onClick = { RecordingService.send(ctx, RecordingService.ACTION_STOP) },
                        icon = R.drawable.ic_stop,
                        enabled = s.active,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
    }
}

/** Bars for the recent input level, mirrored around the middle like a recorder's waveform. */
@Composable
private fun Waveform(levels: List<Float>, modifier: Modifier) {
    val look = LocalLook.current
    val color = if (look.dark) NightGlow.Lavender else Confetti.Violet
    val quiet = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Canvas(modifier) {
        val n = levels.size
        if (n == 0) return@Canvas
        val slot = size.width / n
        val bar = (slot * 0.7f).coerceAtLeast(3f)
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
