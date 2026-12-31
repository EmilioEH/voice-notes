package com.emilioeh.voicenotes.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.data.Connections
import com.emilioeh.voicenotes.data.Links
import com.emilioeh.voicenotes.models.DownloadProgress
import com.emilioeh.voicenotes.models.ModelInfo
import com.emilioeh.voicenotes.models.ModelManager
import com.emilioeh.voicenotes.work.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Connections: key points from different recordings and readings that share an idea underneath.
 * The third page on the bar. Each link shows both sides with the
 * words that back them; a tap opens the recording at that moment or the reading at that paragraph.
 */
@Composable
fun ConnectionsScreen(vm: AppViewModel, actions: AppActions) {
    val app = vm.core
    val links = app.connections
    val status by links.status.collectAsStateWithLifecycle()
    val found by links.links.collectAsStateWithLifecycle()
    val close by links.maybe.collectAsStateWithLifecycle()
    val funnel by links.funnel.collectAsStateWithLifecycle()
    val choiceCount by links.choiceCount.collectAsStateWithLifecycle()
    val flaggedClaims by links.facts.flagged.collectAsStateWithLifecycle()
    val clashes by links.facts.clashes.collectAsStateWithLifecycle()
    val factCounts by links.facts.counts.collectAsStateWithLifecycle()
    val checkedClaims by links.facts.checked.collectAsStateWithLifecycle()
    var showUnclear by remember { mutableStateOf(false) }
    val flaggedKeys = remember(flaggedClaims) { flaggedClaims.map { it.source }.toSet() }
    val scope = rememberCoroutineScope()
    val recordings by app.store.recordings.collectAsStateWithLifecycle()
    val version by app.store.version.collectAsStateWithLifecycle()
    val reads by app.reads.reads.collectAsStateWithLifecycle()
    val folders by app.folders.folders.collectAsStateWithLifecycle()
    val installed by app.models.installed.collectAsStateWithLifecycle()
    val downloads by app.models.downloads.collectAsStateWithLifecycle()
    val current by app.jobs.current.collectAsStateWithLifecycle()
    val queue by app.jobs.queue.collectAsStateWithLifecycle()

    LaunchedEffect(version, reads, installed) {
        withContext(Dispatchers.Default) {
            links.ensureLoaded()
            links.refreshStatus()
        }
    }
    val shown by produceState(emptyList<Connections.Shown>(), found, recordings, reads, folders, choiceCount) {
        value = withContext(Dispatchers.Default) { links.shown() }
    }
    val shownMaybe by produceState(emptyList<Connections.Shown>(), close, recordings, reads, folders, choiceCount) {
        value = withContext(Dispatchers.Default) { links.shownMaybe() }
    }
    val needed = remember(installed) { links.models }
    val ready = needed.size == Connections.MODEL_COUNT && needed.all { it.id in installed }
    val asking by produceState<com.emilioeh.voicenotes.listen.Read?>(null, reads, status) {
        value = withContext(Dispatchers.IO) { reads.firstOrNull { links.asksAbout(it) } }
    }
    val busy = status.running || current?.job is Job.Connections
    val waiting = queue.any { it is Job.Connections }

    val list = rememberLazyListState()
    // Opened from the link on Today: go to that link once the list has it.
    val target by vm.linkToShow.collectAsStateWithLifecycle()
    LaunchedEffect(target, shown, shownMaybe) {
        val key = target ?: return@LaunchedEffect
        val strong = shown.indexOfFirst { links.keyOf(it.link) == key }
        val maybe = shownMaybe.indexOfFirst { links.keyOf(it.link) == key }
        // Above the links are the intro, the state card and maybe a question; the close calls have a heading above them.
        val none = ready && shown.isEmpty() && status.madeAt > 0 && !busy
        val row = when {
            strong >= 0 -> strong
            maybe >= 0 -> shown.size + (if (none) 1 else 0) + 1 + maybe
            else -> return@LaunchedEffect
        }
        list.scrollToItem(2 + (if (ready && asking != null) 1 else 0) + row)
        vm.linkToShow.value = null
    }
    // Once they've been on this page they're not news on Today any more.
    LaunchedEffect(shown, shownMaybe) { withContext(Dispatchers.IO) { links.markSeen((shown + shownMaybe).map { it.link }) } }

    val checks: LazyListScope.() -> Unit = {
        if (clashes.isNotEmpty() && !busy) {
            item(key = "clash-head") {
                SectionHead("Disagree", "Two of your items say opposite things about the same fact.", "links-clashes")
            }
            items(clashes, key = { "clash:" + it.a.source + it.a.text + "~" + it.b.source + it.b.text }) { c ->
                ClashCard(c, links::titleFor) { p -> vm.navigate(openPoint(p)) }
            }
        }
        if (checkedClaims.isNotEmpty() && !busy) {
            val wrong = checkedClaims.filter { it.verdict == com.emilioeh.voicenotes.data.FactCheck.Verdict.CONTRADICTED }
            val right = checkedClaims.filter { it.verdict == com.emilioeh.voicenotes.data.FactCheck.Verdict.SUPPORTED }
            val open = checkedClaims.filter { it.verdict == com.emilioeh.voicenotes.data.FactCheck.Verdict.UNCLEAR }
            item(key = "facts-head") {
                SectionHead("Fact check", "Claims from your recordings and readings, looked up on Wikipedia and in study databases.", "links-facts")
            }
            if (wrong.isNotEmpty()) {
                item(key = "facts-wrong") { GroupHead("Doesn't hold up", wrong.size) }
                items(wrong, key = { "fact:" + it.source + it.text }) { c ->
                    FactCard(c, links.titleFor(c.source) ?: return@items) { p -> vm.navigate(openPoint(p)) }
                }
            }
            if (right.isNotEmpty()) {
                item(key = "facts-right") { GroupHead("Confirmed", right.size) }
                items(right, key = { "fact:" + it.source + it.text }) { c ->
                    FactCard(c, links.titleFor(c.source) ?: return@items) { p -> vm.navigate(openPoint(p)) }
                }
            }
            if (open.isNotEmpty()) {
                item(key = "facts-open") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { GroupHead("Couldn't confirm", open.size) }
                        TextButton(onClick = { showUnclear = !showUnclear }, modifier = Modifier.testTag("facts-open-toggle")) {
                            Text(if (showUnclear) "Hide" else "Show")
                        }
                    }
                }
                if (showUnclear) items(open, key = { "fact:" + it.source + it.text }) { c ->
                    FactCard(c, links.titleFor(c.source) ?: return@items) { p -> vm.navigate(openPoint(p)) }
                }
            }
        }
    }
    HomePage(
        "links-list",
        top = { PageTop("Insights") { HomeTools(vm, actions) } },
        state = list,
        left = {
            item(key = "intro") {
                Text(
                    "Ideas from different recordings and readings that share something underneath. Lines you highlight go in first.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            item(key = "state") {
                if (!ready) {
                    GetModels(needed, installed, downloads) { m -> app.models.download(m)?.let { vm.message(it) } }
                } else {
                    LinksState(
                        status = status,
                        funnel = funnel,
                        facts = factCounts.takeIf { it.claims > 0 }?.let { c -> factsText(c, clashes.size) },
                        busy = busy,
                        phase = (current?.takeIf { it.job is Job.Connections })?.phase ?: status.phase,
                        fraction = (current?.takeIf { it.job is Job.Connections })?.fraction ?: status.fraction,
                        waiting = waiting,
                        onFind = { app.jobs.findConnections() },
                        onStop = { current?.job?.takeIf { it is Job.Connections }?.let { app.jobs.cancel(it) } },
                    )
                }
            }
            // Long pieces wait here for an answer too, one at a time.
            if (ready && asking != null) {
                item(key = "links-question") { LinksQuestion(vm, asking!!, named = true) }
            }
            if (ready && shown.isEmpty() && status.madeAt > 0 && !busy) {
                item(key = "none") {
                    Text(
                        if (shownMaybe.isNotEmpty()) "No strong insights yet. The close calls below are the nearest it found."
                        else "No insights yet. One shows up when ideas from two different subjects share something specific, and the checker agrees it's worth your time.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("links-none"),
                    )
                }
            }
            items(shown, key = { it.link.a.key + "~" + it.link.b.key }) { s ->
                LinkCard(
                    s,
                    warn = s.link.a.source in flaggedKeys || s.link.b.source in flaggedKeys,
                    onOpen = { p -> vm.navigate(openPoint(p)) },
                    onKeep = { scope.launch(Dispatchers.IO) { links.keep(s.link) } },
                    onDismiss = { scope.launch(Dispatchers.IO) { links.dismiss(s.link) } },
                    onUndo = { scope.launch(Dispatchers.IO) { links.undo(s.link) } },
                )
            }
            if (shownMaybe.isNotEmpty() && !busy) {
                item(key = "maybe-head") {
                    Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp).testTag("links-maybe"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Maybe", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Close calls: the checker gave these 3 out of 5, one short of showing as an insight.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(shownMaybe, key = { "maybe:" + it.link.a.key + "~" + it.link.b.key }) { s ->
                    LinkCard(
                        s,
                        maybe = true,
                        warn = s.link.a.source in flaggedKeys || s.link.b.source in flaggedKeys,
                        onOpen = { p -> vm.navigate(openPoint(p)) },
                        onKeep = { scope.launch(Dispatchers.IO) { links.keep(s.link) } },
                        onDismiss = { scope.launch(Dispatchers.IO) { links.dismiss(s.link) } },
                        onUndo = { scope.launch(Dispatchers.IO) { links.undo(s.link) } },
                    )
                }
            }
        },
        right = checks.takeIf { !busy && (clashes.isNotEmpty() || checkedClaims.isNotEmpty()) },
    )
}

/** The fact checker's line on the Links tab. */
fun factsText(c: com.emilioeh.voicenotes.data.Facts.Counts, clashes: Int): String = buildString {
    append("Fact check: ").append(c.claims).append(if (c.claims == 1) " claim. " else " claims. ")
    append(c.checked).append(" looked up online: ")
    append(c.supported).append(" confirmed, ")
    append(c.contradicted).append(if (c.contradicted == 1) " disagrees, " else " disagree, ")
    append(c.unclear).append(" couldn't confirm")
    if (c.pending > 0) append(", ").append(c.pending).append(" still to look up")
    append('.')
    if (clashes > 0) append(' ').append(clashes).append(if (clashes == 1) " pair of your items disagrees." else " pairs of your items disagree.")
}

@Composable
private fun SectionHead(title: String, line: String, tag: String) {
    Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp).testTag(tag), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun claimPoint(c: com.emilioeh.voicenotes.data.Facts.Claim) = Links.Point(c.source, c.text, c.quote, c.atMs, c.block)

@Composable
private fun GroupHead(title: String, count: Int) {
    Text("$title ($count)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
}

/** "Wikipedia: Caffeine" for the card, without the kind in front when the title has none. */
private fun sourceName(c: com.emilioeh.voicenotes.data.Facts.Claim): String = when {
    c.sourceTitle.isNotBlank() -> c.sourceTitle
    else -> "No source"
}

/** A claim looked up online: where it is, what it says, what the source said, and the source to open. */
@Composable
private fun FactCard(c: com.emilioeh.voicenotes.data.Facts.Claim, title: String, onOpen: (Links.Point) -> Unit) {
    val dark = LocalLook.current.dark
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val tone = when (c.verdict) {
        com.emilioeh.voicenotes.data.FactCheck.Verdict.CONTRADICTED -> if (dark) NightGlow.Peach else Confetti.Coral
        com.emilioeh.voicenotes.data.FactCheck.Verdict.SUPPORTED -> if (dark) NightGlow.Mint else Confetti.Mint
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Panel(Modifier.fillMaxWidth().testTag("fact-card")) {
        Column(Modifier.clickable { onOpen(claimPoint(c)) }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                (if (c.source.startsWith("rec:")) "Recording" else "Reading") + " · " + title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(c.text, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (c.sourceTitle.isBlank()) c.says.ifBlank { "Nothing found online." } else sourceName(c) + " says: " + c.says,
                style = MaterialTheme.typography.bodyMedium,
                color = tone,
                modifier = Modifier.testTag("fact-source"),
            )
            if (c.mismatch) {
                Text("The notes say this, but the recording doesn't.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (c.sourceUrl.startsWith("https://")) {
                TextButton(onClick = { runCatching { uri.openUri(c.sourceUrl) } }, contentPadding = PaddingValues(0.dp)) {
                    Text("Open " + sourceName(c), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** On a recording's or reading's own page: the claims in it that the fact checker flagged. */
@Composable
fun FactFlags(claims: List<com.emilioeh.voicenotes.data.Facts.Claim>) {
    if (claims.isEmpty()) return
    val dark = LocalLook.current.dark
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val warn = if (dark) NightGlow.Peach else Confetti.Coral
    Panel(Modifier.fillMaxWidth().testTag("fact-flags")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (claims.size == 1) "Fact check: 1 claim to look at" else "Fact check: ${claims.size} claims to look at",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = warn,
            )
            for (c in claims) {
                Text(c.text, style = MaterialTheme.typography.bodyLarge)
                if (c.mismatch) Text(
                    "The notes say this, but the recording doesn't.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (c.verdict == com.emilioeh.voicenotes.data.FactCheck.Verdict.CONTRADICTED) Text(
                    c.sourceTitle.ifBlank { "A source" } + " says: " + c.says,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (c.verdict == com.emilioeh.voicenotes.data.FactCheck.Verdict.CONTRADICTED && c.sourceUrl.startsWith("https://")) {
                    TextButton(onClick = { runCatching { uri.openUri(c.sourceUrl) } }, contentPadding = PaddingValues(0.dp)) {
                        Text("Open " + c.sourceTitle.ifBlank { "the source" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Two claims that can't both be true, with the fact they disagree on. */
@Composable
private fun ClashCard(c: com.emilioeh.voicenotes.data.Facts.Clash, titleOf: (String) -> String?, onOpen: (Links.Point) -> Unit) {
    val dark = LocalLook.current.dark
    val chip = if (dark) NightGlow.Peach else Confetti.Coral
    val ta = titleOf(c.a.source) ?: return
    val tb = titleOf(c.b.source) ?: return
    Panel(Modifier.fillMaxWidth().testTag("clash-card")) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Row(Modifier.padding(horizontal = 16.dp)) {
                Box(Modifier.clip(CircleShape).background(chip.copy(alpha = 0.22f)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("Disagree on: " + c.fact, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(6.dp))
            LinkSide(claimPoint(c.a), ta, null, if (dark) NightGlow.Sky else Confetti.Sky) { onOpen(claimPoint(c.a)) }
            LinkSide(claimPoint(c.b), tb, null, if (dark) NightGlow.Rose else Confetti.Bubblegum) { onOpen(claimPoint(c.b)) }
        }
    }
}

/** Where a tap on one side of a link goes: the moment in the recording, or the paragraph in the reading. */
fun openPoint(p: Links.Point): Screen {
    val id = p.source.substringAfter(':')
    return if (p.source.startsWith("rec:")) {
        Screen.Detail(id, if (p.atMs >= 0) Jump(atMs = p.atMs, text = p.quote, play = true) else Jump(section = "Key points"))
    } else {
        Screen.Reading(id, Jump(block = p.block, text = p.quote))
    }
}

/** Before the first run: the models connections need, with one button for all. */
@Composable
private fun GetModels(needed: List<ModelInfo>, installed: Set<String>, downloads: Map<String, DownloadProgress>, onGet: (ModelInfo) -> Unit) {
    val look = LocalLook.current
    val accent = if (look.dark) NightGlow.Lavender else Confetti.Violet
    val missing = needed.filter { it.id !in installed }
    val total = missing.sumOf { it.sizeBytes }
    Panel(Modifier.fillMaxWidth().animateContentSize().testTag("links-models")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Get insights", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = accent)
            Text(
                "Four models do this on your phone: Gemma 4 E2B reads for the key ideas and labels them, " +
                    "EmbeddingGemma compares them, Qwen3 4B checks each insight and throws out weak ones, and " +
                    "Gemma 4 E4B writes how the two sides connect. Nothing leaves your phone.",
                style = MaterialTheme.typography.bodyLarge,
            )
            for (m in needed) {
                val d = downloads[m.id]
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.name.substringBefore(" ("), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(
                            when {
                                m.id in installed -> "Ready"
                                d?.failed != null -> "Didn't finish"
                                d != null -> d.note ?: ModelManager.formatBytes(d.downloaded) + " of " + ModelManager.formatBytes(m.sizeBytes)
                                else -> ModelManager.formatBytes(m.sizeBytes)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (d != null && m.id !in installed && d.failed == null) {
                        val f = d.fraction
                        if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    d?.failed?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
            val idle = missing.filter { downloads[it.id] == null || downloads[it.id]?.failed != null }
            if (idle.isNotEmpty()) {
                Button(onClick = { idle.forEach(onGet) }, modifier = Modifier.testTag("links-get")) {
                    Text(if (idle.size == missing.size) "Download all (${ModelManager.formatBytes(total)})" else "Download the rest")
                }
            }
        }
    }
}

/** What's ready, what's waiting, and the button to look now. */
@Composable
private fun LinksState(
    status: Connections.Status,
    funnel: Connections.Funnel?,
    facts: String? = null,
    busy: Boolean,
    phase: String?,
    fraction: Float?,
    waiting: Boolean,
    onFind: () -> Unit,
    onStop: () -> Unit,
) {
    val look = LocalLook.current
    val accent = if (look.dark) NightGlow.Lavender else Confetti.Violet
    Panel(Modifier.fillMaxWidth().animateContentSize().testTag("links-state")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                busy -> {
                    Text(phase ?: "Looking for insights", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = accent)
                    if (fraction != null) LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "This runs on your phone and can take a while the first time.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onStop) { Text("Stop") }
                    }
                }
                else -> {
                    val counts = buildString {
                        append(plural(status.points, "key idea")).append(" from ").append(plural(status.items, "recording or reading", "recordings and readings"))
                        if (status.mine > 0) append(". You highlighted ").append(status.mine).append(" of them")
                        if (status.waiting > 0) append(". ").append(status.waiting).append(" new or changed since the last look")
                        append('.')
                    }
                    Text(counts, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("links-counts"))
                    if (status.madeAt > 0) {
                        Text(
                            "Last looked " + whenText(status.madeAt) + ". It looks again while your phone charges and isn't in use.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        funnel?.let {
                            Text(
                                Connections.funnelText(it),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("links-funnel"),
                            )
                        }
                        facts?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("facts-counts"),
                            )
                        }
                    } else {
                        Text(
                            "It looks while your phone charges, or now if you like. The first look reads every note and saved piece, so it takes a while.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    status.error?.let { Text("The last look stopped: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = onFind, enabled = !waiting, modifier = Modifier.testTag("links-find")) {
                        Text(if (waiting) "Waiting for other work" else "Find insights now")
                    }
                }
            }
        }
    }
}

private fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

private fun whenText(ms: Long): String {
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(ms).atZone(zone)
    val time = at.toLocalTime().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    val day = at.toLocalDate()
    val today = LocalDate.now(zone)
    return when (day) {
        today -> "today at $time"
        today.minusDays(1) -> "yesterday at $time"
        else -> day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) + " at $time"
    }
}

/** One link: the shared idea on top, then each side with the words that back it. */
@Composable
fun LinkCard(
    s: Connections.Shown,
    maybe: Boolean = false,
    warn: Boolean = false,
    onOpen: (Links.Point) -> Unit,
    onKeep: () -> Unit = {},
    onDismiss: () -> Unit = {},
    onUndo: () -> Unit = {},
) {
    val dark = LocalLook.current.dark
    val chip = if (maybe) (if (dark) NightGlow.Peach else Confetti.Sunshine) else if (dark) NightGlow.Mint else Confetti.Mint
    val sideA = if (dark) NightGlow.Sky else Confetti.Sky
    val sideB = if (dark) NightGlow.Rose else Confetti.Bubblegum
    Panel(Modifier.fillMaxWidth().testTag(if (maybe) "maybe-card" else "link-card")) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(CircleShape).background(chip.copy(alpha = 0.22f)).padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        (if (maybe) "Maybe both about: " else "Both about: ") + s.link.shared,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (s.link.why.isNotBlank()) {
                Text(
                    s.link.why,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).testTag("link-why"),
                )
            }
            if (warn) {
                Text(
                    "A claim in one of these doesn't hold up. See Fact check below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (dark) NightGlow.Peach else Confetti.Coral,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).testTag("link-warn"),
                )
            }
            Spacer(Modifier.height(6.dp))
            LinkSide(s.link.a, s.titleA, s.folderA, sideA, s.markedA) { onOpen(s.link.a) }
            Row(Modifier.padding(start = 26.dp)) {
                Box(Modifier.width(3.dp).height(14.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.outlineVariant))
            }
            LinkSide(s.link.b, s.titleB, s.folderB, sideB, s.markedB) { onOpen(s.link.b) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (s.kept) {
                    Text("Kept", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onUndo, modifier = Modifier.testTag("link-undo")) { Text("Undo") }
                } else {
                    TextButton(onClick = onDismiss, modifier = Modifier.testTag("link-dismiss")) { Text("Dismiss") }
                    TextButton(onClick = onKeep, modifier = Modifier.testTag("link-keep")) { Text("Keep") }
                }
            }
        }
    }
}

@Composable
private fun LinkSide(p: Links.Point, title: String, folder: String?, color: Color, marked: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 6.dp).size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                (if (p.source.startsWith("rec:")) "Recording" else "Reading") + " · " + title + (folder?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(p.text, style = MaterialTheme.typography.bodyLarge)
            if (marked) {
                // The same yellow as in the text, so it reads as the person's own line without a word of explaining.
                Text("You highlighted", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                Text(
                    cut(p.quote), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.background(LocalLook.current.kept, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp).testTag("link-marked"),
                )
            } else if (p.quote.isNotBlank()) {
                Text(
                    "“" + cut(p.quote) + "”",
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The start of a long quote, ending at a whole word. */
private fun cut(t: String): String = t.trim().let { if (it.length <= 220) it else it.take(220).substringBeforeLast(' ').trimEnd(',', ';', ':', ' ') + "\u2026" }
