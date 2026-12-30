package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.listen.Listener
import com.emilioeh.voicenotes.listen.Sleep
import com.emilioeh.voicenotes.listen.SleepRules

/** The times to pick from for the usual timer, in minutes. The player also has 5 and 10. */
internal val SleepChoices = listOf(15, 30, 45, 60)
private val PlayerChoices = listOf(5, 10, 15, 30, 45, 60)

internal fun sleepLabel(choice: Int): String = when (choice) {
    0 -> "Off"
    Settings.SLEEP_CHAPTER -> "End of chapter"
    else -> "$choice min"
}

/** The time left, never less than what's still to come: 14:05. */
internal fun sleepClock(s: Sleep): String = clock(kotlin.math.ceil(s.leftMs / 1000f))

/** The sleep timer in the player: a moon, with the time left under it (also in focus mode) once it's on. */
@Composable
internal fun SleepButton(listener: Listener, chapters: Boolean, enabled: Boolean, focus: Boolean, size: Dp) {
    val sleep by listener.sleep.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val s = sleep
    Labeled(if (s != null) sleepClock(s) else "Sleep", !focus || s != null) {
        val source = remember { MutableInteractionSource() }
        val look = LocalLook.current
        Surface(
            onClick = { open = true },
            enabled = enabled,
            interactionSource = source,
            shape = CircleShape,
            color = (if (s != null) look.action else MaterialTheme.colorScheme.secondaryContainer).copy(alpha = if (enabled) 1f else 0.5f),
            contentColor = if (s != null) look.onAction else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.squish(source).size(size).testTag("sleep")
                .semantics { contentDescription = if (s != null) "Sleep timer, ${sleepClock(s)} left" else "Sleep timer" },
        ) { Box(contentAlignment = Alignment.Center) { IconRes(R.drawable.ic_sleep, null, Modifier.size(size * 0.45f)) } }
    }
    if (open) SleepSheet(listener, s, chapters) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepSheet(listener: Listener, s: Sleep?, chapters: Boolean, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), modifier = Modifier.testTag("sleep-sheet")) {
        SleepChoice(
            s, chapters,
            onMinutes = { listener.sleepIn(it); onDismiss() },
            onChapter = { listener.sleepAtChapterEnd(); onDismiss() },
            onLonger = { listener.sleepLonger() },
            onOff = { listener.sleepOff(); onDismiss() },
        )
    }
}

/** Setting the timer, or, when it runs, the time left, more of it, and turning it off. */
@Composable
internal fun SleepChoice(s: Sleep?, chapters: Boolean, onMinutes: (Int) -> Unit, onChapter: () -> Unit, onLonger: () -> Unit, onOff: () -> Unit) {
    val end = if (chapters) "End of chapter" else "When it's finished"
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).readableWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            when {
                s == null -> "Sleep timer"
                s.minutes != null -> "Stops in ${sleepClock(s)}"
                chapters -> "Stops at the end of this chapter"
                else -> "Stops when it's finished"
            },
            style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("sleep-title").semantics { heading() },
        )
        Text(
            if (s != null && s.minutes == null) "That's about ${sleepClock(s)} from now."
            else "The voice fades out over the last 30 seconds. Next time, it goes on from where the fade began.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (s != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (s.minutes != null) Pick("${SleepRules.MORE_MINUTES} more minutes", false, "sleep-longer", Modifier.weight(1f), onLonger)
                Pick("Turn off", true, "sleep-off", Modifier.weight(1f), onOff)
            }
            Text("Or start again with", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        }
        PlayerChoices.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { m -> Pick(sleepLabel(m), false, "sleep-$m", Modifier.weight(1f)) { onMinutes(m) } }
            }
        }
        Pick(end, s != null && s.minutes == null, "sleep-chapter", Modifier.fillMaxWidth(), onChapter)
    }
}

@Composable
private fun Pick(label: String, strong: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val look = LocalLook.current
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (strong) look.action else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (strong) look.onAction else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.testTag(tag),
    ) {
        Box(Modifier.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
