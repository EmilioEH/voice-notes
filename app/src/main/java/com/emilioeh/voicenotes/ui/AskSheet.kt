package com.emilioeh.voicenotes.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.AskPassage
import com.emilioeh.voicenotes.listen.AskPrompt
import com.emilioeh.voicenotes.listen.Asker
import com.emilioeh.voicenotes.listen.Asker.Phase
import com.emilioeh.voicenotes.listen.LineAsk
import kotlinx.coroutines.delay
import kotlin.math.ceil

/** What the Ask panel can do, so it can be drawn with made-up state in tests. */
internal class AskActions(
    val listen: () -> Unit = {},
    val doneSpeaking: () -> Unit = {},
    val typeInstead: () -> Unit = {},
    val ask: (String) -> Unit = {},
    val stop: () -> Unit = {},
    val holdResume: () -> Unit = {},
    val keepListening: () -> Unit = {},
    val close: () -> Unit = {},
    val gemini: () -> Unit = {},
    val openSource: (AskPassage) -> Unit = {},
    val askLine: (LineAsk) -> Unit = {},
)

/**
 * The Ask panel over the player. Typed questions get written answers; spoken ones are answered out
 * loud. Each sentence of the answer is marked with where it came from; tapping a mark or a source
 * goes there, and the Ask pill (now "Answer") brings the panel back. [onHere] goes to a sentence of the text
 * it was asked from; the player moves by itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AskSheet(vm: AppViewModel, onHere: (Int) -> Unit = {}) {
    val asker = vm.core.asker
    val s by asker.state.collectAsStateWithLifecycle()
    if (!s.open || !s.shown) return
    val ctx = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val actions = remember(asker) {
        AskActions(
            listen = asker::listen,
            doneSpeaking = asker::doneSpeaking,
            typeInstead = asker::typeInstead,
            ask = asker::ask,
            stop = asker::stop,
            holdResume = asker::holdResume,
            keepListening = asker::keepListening,
            close = { asker.close(resume = asker.state.value.wasPlaying) },
            gemini = { asker.askGemini(ctx)?.let(vm::message) },
            askLine = asker::ask,
            openSource = { p ->
                val reading = asker.state.value.line != null
                if (asker.peek(p)) { if (reading) onHere(p.sentence) }
                else {
                    val jump = Jump(atMs = p.startMs, section = p.section, block = p.block, text = p.snippet ?: p.text)
                    when {
                        p.recordingId != null -> vm.navigate(Screen.Detail(p.recordingId, jump))
                        p.readId != null -> vm.navigate(Screen.Reading(p.readId, jump))
                        else -> asker.show() // nowhere to go
                    }
                }
            },
        )
    }
    ModalBottomSheet(
        onDismissRequest = { asker.close(resume = asker.state.value.wasPlaying) },
        sheetState = sheet,
        modifier = Modifier.testTag("ask-sheet"),
    ) {
        AskContent(s, actions)
    }
}

@Composable
internal fun AskContent(s: Asker.State, a: AskActions, modifier: Modifier = Modifier) {
    var typed by remember(s.question) { mutableStateOf(if (s.phase == Phase.IDLE) s.question else "") }
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(min = 280.dp)
            .imePadding()
            .navigationBarsPadding()
            // Any touch means the person is reading: don't go back to listening under them.
            .pointerInput(s.resumeAt != null) {
                if (s.resumeAt == null) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        a.holdResume()
                    }
                }
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (s.line != null) "Ask about this line" else if (s.title.isNotBlank()) "Ask about “${s.title}”" else "Ask about what you're hearing",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (s.phase != Phase.DONE) TextButton(onClick = a.close, modifier = Modifier.testTag("ask-close")) { Text("Close") }
            else Spacer(Modifier.height(48.dp))
        }
        Spacer(Modifier.height(8.dp))

        s.line?.let {
            QuoteBox(it, LocalLook.current.highlight, Modifier.testTag("ask-line"))
            Spacer(Modifier.height(12.dp))
        }

        if (s.question.isNotBlank() && s.phase != Phase.LISTENING && s.phase != Phase.HEARING && s.phase != Phase.IDLE) {
            QuestionBubble(s.question)
            Spacer(Modifier.height(16.dp))
        }

        // One wait from the end of the question to the first words of the answer, so the shape jumps
        // on through it instead of starting again at each step.
        val waiting = s.phase == Phase.HEARING || s.phase == Phase.LOOKING || (s.phase == Phase.ANSWERING && s.lines.isEmpty())
        AnimatedContent(
            targetState = if (waiting) null else s.phase,
            transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
            label = "ask-phase",
            modifier = Modifier.fillMaxWidth(),
        ) { phase ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (phase) {
                    Phase.LISTENING -> Listening(s)
                    null -> Working(
                        when (s.phase) {
                            Phase.HEARING -> "Working out your question"
                            Phase.LOOKING -> "Looking in this piece and its folder"
                            else -> "Thinking about it"
                        },
                        going = waiting,
                        under = if (s.phase == Phase.ANSWERING && s.lines.isEmpty()) readingLine(s.read) else null,
                    )
                    Phase.HEARING, Phase.LOOKING -> Unit
                    Phase.ANSWERING, Phase.DONE -> Answer(s) { n -> s.sources.getOrNull(n - 1)?.let(a.openSource) }
                    Phase.IDLE -> {
                        if (s.line != null) Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LineAsk.entries.forEach { q ->
                                Surface(onClick = { a.askLine(q) }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().testTag("ask-line-" + q.name.lowercase())) {
                                    Text(q.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
                                }
                            }
                        }
                        Typing(typed, { typed = it }, a, line = s.line != null)
                    }
                }
            }
        }

        s.error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.fillMaxWidth().testTag("ask-error"))
        }
        s.note?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().testTag("ask-note"))
        }

        if (s.phase == Phase.DONE && s.sources.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Text("Sources", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.sources.forEachIndexed { i, p -> SourceRow(i + 1, p, s.line != null) { a.holdResume(); a.openSource(p) } }
            }
        } else if (s.phase == Phase.DONE && s.read.isNotEmpty()) {
            // The answer named no passage (often "this doesn't seem to cover it"): show what was read,
            // so the person can check for themselves.
            Spacer(Modifier.height(18.dp))
            Text("Passages I read", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().testTag("ask-read-title"))
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.read.take(READ_SHOWN).forEachIndexed { i, p -> SourceRow(i + 1, p, s.line != null) { a.holdResume(); a.openSource(p) } }
            }
        }

        // Buttons: the one to press next is always the big one at bottom right, under the thumb.
        Spacer(Modifier.height(20.dp))
        when (s.phase) {
            Phase.IDLE -> {
                val ask: @Composable (Modifier) -> Unit = { ActionPill("Ask", { a.ask(typed) }, it.testTag("ask-send"), enabled = typed.isNotBlank(), side = 12.dp) }
                if (s.canHear) ButtonRow(second = { ActionPill("Speak instead", a.listen, it.testTag("ask-speak"), icon = R.drawable.ic_mic, main = false, side = 12.dp) }, main = ask)
                else ButtonRow(second = null, main = ask)
            }
            Phase.LISTENING -> ButtonRow(
                second = { ActionPill("Type instead", a.typeInstead, it.testTag("ask-type"), main = false, side = 12.dp) },
                main = { ActionPill("Done", a.doneSpeaking, it.testTag("ask-done"), side = 12.dp) },
            )
            Phase.HEARING, Phase.LOOKING, Phase.ANSWERING -> ButtonRow(
                second = null,
                main = { ActionPill("Stop", a.stop, it.testTag("ask-stop"), icon = R.drawable.ic_stop, main = false, side = 12.dp) },
            )
            Phase.DONE -> {
                s.resumeAt?.let { ResumeCountdown(it, a) }
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = a.gemini, modifier = Modifier.testTag("ask-gemini")) { Text("Not enough? Ask Gemini") }
                }
                Spacer(Modifier.height(6.dp))
                ButtonRow(
                    second = {
                        if (s.spoken && s.canHear) ActionPill("Ask another", { a.holdResume(); a.listen() }, it.testTag("ask-again"), icon = R.drawable.ic_mic, main = false, side = 12.dp)
                        else ActionPill("Ask another", { a.holdResume(); a.typeInstead() }, it.testTag("ask-again"), main = false, side = 12.dp)
                    },
                    main = {
                        if (s.line != null) ActionPill("Back to reading", a.close, it.testTag("ask-back-to-reading"), side = 12.dp)
                        else ActionPill("Keep listening", a.keepListening, it.testTag("ask-keep-listening"), icon = R.drawable.ic_play, side = 12.dp)
                    },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Two buttons in reading order: the other choice on the left, the main one on the right. */
@Composable
private fun ButtonRow(second: (@Composable (Modifier) -> Unit)?, main: @Composable (Modifier) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (second != null) second(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
        main(Modifier.weight(1.15f))
    }
}

/** The question, as a bright speech bubble. */
@Composable
private fun QuestionBubble(text: String) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = look.action,
            contentColor = look.onAction,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp),
            modifier = Modifier.widthIn(max = 520.dp).testTag("ask-question"),
        ) {
            Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
        }
    }
}

/** Listening: rings of color that swell with the voice. */
@Composable
private fun Listening(s: Asker.State) {
    val look = LocalLook.current
    val level by animateFloatAsState(s.level, spring(dampingRatio = 0.55f, stiffness = 380f), label = "ask-level")
    val t = rememberInfiniteTransition(label = "ask-breathe")
    val breathe by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    val colors = look.speakers
    Box(
        Modifier.size(200.dp).semantics { contentDescription = "Listening for your question" }.testTag("ask-listening"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(200.dp)) {
            val c = Offset(size.width / 2, size.height / 2)
            val base = size.minDimension / 2
            // Three soft rings, each a different confetti color, pushed out by the voice.
            for (i in 2 downTo 0) {
                val r = base * (0.42f + 0.16f * i) * (0.92f + 0.08f * breathe + 0.35f * level * (1f - 0.25f * i))
                drawCircle(colors[(i + 1) % colors.size].copy(alpha = if (look.dark) 0.30f else 0.26f), r.coerceAtMost(base), c)
            }
            drawCircle(look.action, base * 0.36f * (1f + 0.12f * level), c)
        }
        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_mic), null, Modifier.size(40.dp), tint = look.onAction)
    }
    Spacer(Modifier.height(12.dp))
    Text("Ask your question", style = MaterialTheme.typography.headlineSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        s.mic?.let { "Listening through $it. I'll stop when you pause." } ?: "I'll stop when you pause.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * A short wait: the recording's shape jumps with a brush ring sweeping round it, as Cudo's sparkle
 * does while it thinks. It starts as one petal, and two more pop out as it goes.
 */
@Composable
private fun Working(text: String, going: Boolean, under: String?) {
    val look = LocalLook.current
    Spacer(Modifier.height(30.dp))
    PetalShape(
        people = remember { listOf(0, 1, 2) }, colors = look.speakers, ring = MaterialTheme.colorScheme.onSurfaceVariant,
        size = 60.dp, working = going, still = animationsOff(), from = 1, trail = true,
        modifier = Modifier.testTag("ask-shape"),
    )
    Spacer(Modifier.height(26.dp))
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("ask-working"))
    under?.let {
        Spacer(Modifier.height(6.dp))
        Text(
            it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().testTag("ask-reading"),
        )
    }
    Spacer(Modifier.height(24.dp))
}

/**
 * The answer. Each sentence ends with small numbers for its sources; tapping one goes there. When
 * the answer is spoken, the sentence being heard is lit up.
 */
@Composable
private fun Answer(s: Asker.State, onSource: (Int) -> Unit) {
    val look = LocalLook.current
    if (s.lines.isEmpty()) return
    val mark = TextLinkStyles(SpanStyle(color = look.action, fontWeight = FontWeight.Bold, fontSize = 13.sp, baselineShift = BaselineShift(0.35f)))
    val text = buildAnnotatedString {
        s.lines.forEachIndexed { i, line ->
            if (i > 0) append(" ")
            if (i == s.speaking) withStyle(SpanStyle(background = look.highlight)) { append(line.text) } else append(line.text)
            line.sources.forEachIndexed { k, n ->
                if (k == 0) append("\u2009") else withStyle(mark.style!!) { append(",") }
                withLink(LinkAnnotation.Clickable("source-$n", mark) { onSource(n) }) { append(n.toString()) }
            }
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 24.dp),
        modifier = Modifier.fillMaxWidth().testTag("ask-answer"),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
    }
}

private const val READ_SHOWN = 5

/** "Reading 5 passages from chapters 1, 5 and 9", or null before there's anything to read. */
internal fun readingLine(read: List<AskPassage>): String? {
    if (read.isEmpty()) return null
    val n = if (read.size == 1) "1 passage" else "${read.size} passages"
    val places = read.mapNotNull { p -> p.section?.takeIf { it.isNotBlank() }?.let(AskPrompt::chapterName) ?: p.title.takeIf { !p.fromThisPiece } }
        .distinct()
    if (places.isEmpty()) return "Reading $n"
    val shown = places.take(3)
    val more = places.size - shown.size
    val list = when {
        more > 0 -> shown.joinToString(", ") + " and more"
        shown.size == 1 -> shown[0]
        else -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
    }
    return "Reading $n from $list"
}

/** One place the answer came from: its number, where it is, and the words the answer leaned on. */
@Composable
private fun SourceRow(n: Int, p: AskPassage, reading: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().testTag("ask-source").semantics { contentDescription = "Source $n" + p.label.ifEmpty { null }?.let { ": $it" }.orEmpty() + ". Tap to go there." },
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
            Surface(shape = CircleShape, color = look.action, contentColor = look.onAction, modifier = Modifier.size(26.dp)) {
                Box(contentAlignment = Alignment.Center) { Text(n.toString(), style = MaterialTheme.typography.labelLarge) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // In the piece being asked about, only the chapter and page are named; with neither, the words stand alone.
                val named = p.label.isNotEmpty()
                if (named) Text(p.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                (p.snippet ?: p.text.take(180).takeIf { !named })?.let {
                    if (named) Spacer(Modifier.height(2.dp))
                    Text(
                        "“$it”", style = MaterialTheme.typography.bodyMedium,
                        color = if (named) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        maxLines = if (named) 2 else 3, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            androidx.compose.material3.Icon(
                androidx.compose.ui.res.painterResource(if (p.fromThisPiece && reading) R.drawable.ic_read else if (p.fromThisPiece) R.drawable.ic_play else R.drawable.ic_link), null,
                Modifier.padding(top = 2.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Back to listening in 3", with a way to stay. */
@Composable
private fun ResumeCountdown(at: Long, a: AskActions) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) {
        while (System.currentTimeMillis() < at) { now = System.currentTimeMillis(); delay(200) }
    }
    val left = ceil((at - now).coerceAtLeast(0) / 1000.0).toInt()
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Back to listening in $left",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).testTag("ask-resume"),
        )
        TextButton(onClick = a.holdResume, modifier = Modifier.testTag("ask-stay")) { Text("Stay here") }
    }
}

/**
 * Ask over the text to read: leaving the page ends a question in progress, unless it was left to look at a
 * source of the answer. Coming back brings the answer back.
 */
@Composable
internal fun AskHere(vm: AppViewModel, id: String) {
    val asker = vm.core.asker
    androidx.compose.runtime.DisposableEffect(id) {
        onDispose { asker.state.value.let { if (it.open && it.readId == id && it.line != null && !it.away) asker.close(resume = it.wasPlaying) } }
    }
    LaunchedEffect(id) { asker.state.value.let { if (it.open && it.readId == id && it.line != null && it.away) asker.show() } }
}

/** Typing a question. The keyboard comes up by itself. */
@Composable
private fun Typing(typed: String, onTyped: (String) -> Unit, a: AskActions, line: Boolean = false) {
    val focus = remember { FocusRequester() }
    // With questions to tap, the keyboard waits to be asked for.
    LaunchedEffect(Unit) { if (!line) runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = typed,
        onValueChange = onTyped,
        placeholder = { Text(if (line) "Or ask your own" else "Type your question") },
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("ask-input"),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { a.ask(typed) }),
        shape = RoundedCornerShape(20.dp),
        minLines = if (line) 1 else 2,
    )
}
