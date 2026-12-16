package com.emilioeh.voicenotes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.IconButton
import com.emilioeh.voicenotes.work.JobProgress
import java.text.DateFormat
import java.util.Date

/** The widest a column of text gets. On an unfolded phone or a tablet, lines past this get hard to read. */
val ReadableWidth = 640.dp

/** Keeps a screen's content to [ReadableWidth], centered, and full width on a narrower screen. */
fun Modifier.readableWidth(): Modifier =
    this.wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = ReadableWidth).fillMaxWidth()

/** Side padding for a list that scrolls full width but keeps its rows to [ReadableWidth]. */
fun readableSide(available: Dp, min: Dp = 16.dp): Dp =
    if (available - min * 2 > ReadableWidth) (available - ReadableWidth) / 2 else min

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatDate(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

fun copyToClipboard(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
}

fun shareText(context: Context, subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share"))
}

@Composable
fun IconRes(id: Int, contentDescription: String?, modifier: Modifier = Modifier) {
    Icon(painterResource(id), contentDescription, modifier = modifier)
}

/** The standard back arrow for a top bar. */
@Composable
fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
}

/** The standard three-dot button that opens a screen's menu. */
@Composable
fun OverflowButton(dot: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("overflow")) {
        androidx.compose.foundation.layout.Box {
            Icon(Icons.Filled.MoreVert, contentDescription = if (dot) "More options, there's a folder idea" else "More options")
            if (dot) IdeaDot(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp))
        }
    }
}

@Composable
fun ProgressCard(p: JobProgress, onCancel: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    p.phase + (p.fraction?.let { " · ${(it * 100).toInt()}%" } ?: ""),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCancel) { Text("Stop") }
            }
            val f = p.fraction
            if (f != null) {
                LinearProgressIndicator(progress = { f.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun ActionRow(vararg actions: Pair<String, () -> Unit>) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        actions.forEach { (label, action) -> TextButton(onClick = action) { Text(label) } }
    }
}

/** Renders the small subset of Markdown the models produce: headings, bullets, checkboxes, bold, italics. */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (raw in text.lines()) {
                val line = raw.trimEnd()
                when {
                    line.isBlank() -> Spacer(Modifier.size(4.dp))
                    line.startsWith("#") -> Text(
                        inline(line.trimStart('#').trim()),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Regex("^\\s*[-*•] \\[[ xX]\\] ").containsMatchIn(line) -> {
                        val done = line.contains("[x]") || line.contains("[X]")
                        Bullet(if (done) "☑" else "☐", line.replace(Regex("^\\s*[-*•] \\[[ xX]\\] "), ""), indent(line))
                    }
                    Regex("^\\s*[-*•] ").containsMatchIn(line) ->
                        Bullet("•", line.replace(Regex("^\\s*[-*•] "), ""), indent(line))
                    Regex("^\\s*\\d+[.)] ").containsMatchIn(line) -> {
                        val num = Regex("^\\s*(\\d+[.)])").find(line)!!.groupValues[1]
                        Bullet(num, line.replace(Regex("^\\s*\\d+[.)] "), ""), indent(line))
                    }
                    else -> Text(inline(line), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

private fun indent(line: String) = (line.length - line.trimStart().length) / 2

@Composable
private fun Bullet(marker: String, body: String, level: Int) {
    Row(Modifier.padding(start = (level * 16).dp)) {
        Text(marker, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(28.dp))
        Text(inline(body), style = MaterialTheme.typography.bodyLarge)
    }
}

private fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    val bold = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__")
    val italic = Regex("(?<![*\\w])[*_](?![*\\s])(.+?)(?<![*\\s])[*_](?![*\\w])")
    while (i < s.length) {
        val b = bold.find(s, i)
        val it = italic.find(s, i)
        val next = listOfNotNull(b, it).minByOrNull { m -> m.range.first }
        if (next == null) {
            append(s.substring(i)); break
        }
        append(s.substring(i, next.range.first))
        val inner = next.groupValues.drop(1).firstOrNull { g -> g.isNotEmpty() } ?: ""
        val style = if (next === b) SpanStyle(fontWeight = FontWeight.Bold) else SpanStyle(fontStyle = FontStyle.Italic)
        pushStyle(style); append(inner); pop()
        i = next.range.last + 1
    }
}
