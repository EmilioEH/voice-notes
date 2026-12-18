package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.emilioeh.voicenotes.R

/** A press makes it squish a little and spring back, like the record pill in the design. */
@Composable
fun Modifier.squish(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (pressed) 0.92f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "squish",
    )
    return this.scale(s)
}

/**
 * The big record button. A pill when ready; while recording it morphs into a rounded square
 * that shows the time, and tapping it opens the recorder.
 */
@Composable
fun RecordPill(recording: Boolean, elapsedMs: Long, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    val corner by animateDpAsState(
        if (recording) 22.dp else 40.dp,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "corner",
    )
    val bg = if (recording && !look.dark) Confetti.Coral else look.action
    val fg = if (recording && !look.dark) Color.White else look.onAction
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = RoundedCornerShape(corner),
        color = bg,
        contentColor = fg,
        // The shadow sits outside the size animation, which clips; drawn by the Surface it showed
        // as a grey box behind the pill in the light look.
        modifier = modifier.squish(source)
            .shadow(if (look.dark) 0.dp else 6.dp, RoundedCornerShape(corner))
            .heightIn(min = 72.dp)
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        Row(
            Modifier.padding(horizontal = if (recording) 24.dp else 32.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording) {
                Box(Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).background(fg))
                Spacer(Modifier.width(12.dp))
                Text(formatDuration(elapsedMs), style = MaterialTheme.typography.titleLarge)
            } else {
                IconRes(R.drawable.ic_mic, null)
                Spacer(Modifier.width(12.dp))
                Text("Record", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** The round + next to the record pill: brings in an audio file. Same height as the pill. */
@Composable
fun AddPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (look.dark) 0.dp else 6.dp,
        modifier = modifier.squish(source).size(72.dp).semantics { contentDescription = "Import audio" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(32.dp))
        }
    }
}

/** A pill button in the look's main action color (violet, or white on Night Glow). */
@Composable
fun ActionPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    main: Boolean = true,
    enabled: Boolean = true,
    /** Room on each side of the words; less lets two buttons with icons share a row on one line. */
    side: androidx.compose.ui.unit.Dp = 24.dp,
) {
    val look = LocalLook.current
    val source = remember { MutableInteractionSource() }
    val bg = if (main) look.action else MaterialTheme.colorScheme.surfaceContainerHighest
    val fg = if (main) look.onAction else MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        shape = CircleShape,
        color = bg.copy(alpha = if (enabled) 1f else 0.4f),
        contentColor = fg,
        modifier = modifier.squish(source).heightIn(min = 56.dp),
    ) {
        Row(
            Modifier.padding(horizontal = side, vertical = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                IconRes(icon, null)
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 2)
        }
    }
}

/** The note's shape: a clover for meetings, a pill for a conversation, a sunburst for a note to self. */
@Composable
fun NoteGlyph(kind: NoteKind, color: Color, size: Dp, modifier: Modifier = Modifier, grow: Float = 1f) {
    Box(
        modifier
            .size(size)
            .graphicsLayer { scaleX = grow; scaleY = grow }
            .clip(kind.shape)
            .background(color),
    )
}

/** A person in a note, in their speaker color. Tapping renames them when [onClick] is set. */
@Composable
fun PersonChip(name: String, color: Color, modifier: Modifier = Modifier, small: Boolean = false, onClick: (() -> Unit)? = null) {
    val look = LocalLook.current
    val bg = color.copy(alpha = if (look.dark) 0.18f else 0.14f)
    Row(
        modifier
            .clip(CircleShape)
            .background(bg)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = if (small) 8.dp else 12.dp, vertical = if (small) 3.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(if (small) 8.dp else 10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(
            name,
            style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A small pill for a fact like a due date. */
@Composable
fun FactChip(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** A section heading in the headline font. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** A rounded panel without a border or divider, the look's card. */
@Composable
fun Panel(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainerHighest, content: @Composable () -> Unit) {
    Surface(modifier = modifier, shape = MaterialTheme.shapes.large, color = color, content = content)
}

/** The meta line font weight used for counts. */
val CountWeight = FontWeight.SemiBold
