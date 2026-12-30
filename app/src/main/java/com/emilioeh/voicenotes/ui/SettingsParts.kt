package com.emilioeh.voicenotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A page of Settings: a title with a back arrow, and what's on it in groups. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsFrame(vm: AppViewModel, title: String, host: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(title, modifier = Modifier.testTag("settings-title")) },
                navigationIcon = { BackButton { vm.back() } },
            )
        },
        snackbarHost = host,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).readableWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            content = content,
        )
    }
}

/** Rows that belong together on one panel, with a line between them, under an optional heading. */
@Composable
internal fun SettingsGroup(title: String? = null, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        title?.let { Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 6.dp).semantics { heading() }) }
        Panel(Modifier.fillMaxWidth()) { Column(content = content) }
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp)) }
    }
}

@Composable
internal fun RowLine() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** One row: what it is, how it's set now, and what's at its end ([end], or an arrow when a tap opens something). */
@Composable
internal fun SettingRow(
    title: String,
    text: String? = null,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    start: (@Composable () -> Unit)? = null,
    arrow: Boolean = onClick != null,
    danger: Boolean = false,
    enabled: Boolean = true,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (start != null) { start(); Spacer(Modifier.width(14.dp)) }
        RowWords(title, text, Modifier.weight(1f), danger, enabled)
        when {
            end != null -> { Spacer(Modifier.width(12.dp)); end() }
            arrow -> { Spacer(Modifier.width(8.dp)); Arrow() }
        }
    }
}

@Composable
internal fun RowWords(title: String, text: String?, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true) {
    val soft = if (enabled) 1f else 0.45f
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = (if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface).copy(alpha = soft))
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = soft), modifier = Modifier.padding(top = 1.dp))
    }
}

@Composable
private fun Arrow() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

/** An on or off choice; the whole row turns it. */
@Composable
internal fun SwitchRow(title: String, text: String?, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowWords(title, text, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}

/** A choice between a few short answers, as chips on as many lines as they need. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChipsRow(title: String, text: String?, choices: List<Pair<T, String>>, picked: T, tag: String, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp).testTag(tag)) {
        RowWords(title, text, Modifier.padding(horizontal = 16.dp))
        val look = LocalLook.current
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { (v, label) ->
                FilterChip(selected = v == picked, onClick = { onPick(v) }, label = { Text(label) }, modifier = Modifier.testTag("$tag-$v"), colors = FilterChipDefaults.filterChipColors(selectedContainerColor = look.action, selectedLabelColor = look.onAction))
            }
        }
    }
}

/** A page's icon on a soft circle in one of the look's colors. */
@Composable
internal fun IconSpot(icon: Int, color: Color) {
    val dark = LocalLook.current.dark
    Box(Modifier.size(42.dp).background(color.copy(alpha = if (dark) 0.20f else 0.16f), CircleShape), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(
            androidx.compose.ui.res.painterResource(icon), null, Modifier.size(22.dp),
            tint = if (dark) color else MaterialTheme.colorScheme.onSurface,
        )
    }
}
