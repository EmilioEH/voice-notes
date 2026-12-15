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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.listen.AskPassage
import com.emilioeh.voicenotes.listen.Asker
import com.emilioeh.voicenotes.listen.Asker.Phase
import kotlinx.coroutines.delay
import kotlin.math.ceil

/** What the Ask panel can do, so it can be drawn with made-up state in tests. */
internal class AskActions(
    val listen: () -> Unit = {},
    val doneSpeaking: () -> Unit = {},
    val typeInstead: () -> Unit = {},
    val ask: (String) -> Unit = {},
    val holdResume: () -> Unit = {},
    val keepListening: () -> Unit = {},
    val gemini: () -> Unit = {},
    val openSource: (AskPassage) -> Unit = {},
)

/** The Ask panel over the player: listens for a question, then shows and speaks the answer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AskSheet(vm: AppViewModel) {
    val asker = vm.core.asker
    val s by asker.state.collectAsStateWithLifecycle()
    if (!s.open) return
    val ctx = LocalContext.current
    val listener = vm.core.listener
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val actions = remember(asker) {
        AskActions(
            listen = asker::listen,
            doneSpeaking = asker::doneSpeaking,
            typeInstead = asker::typeInstead,
            ask = asker::ask,
            holdResume = asker::holdResume,
            keepListening = asker::keepListening,
            gemini = { asker.askGemini(ctx)?.let(vm::message) },
            openSource = { p ->
                val here = p.readId != null && p.readId == asker.state.value.readId
                val at = if (here && p.block >= 0) listener.sentenceOfBlock(p.block) else null
                if (here && at != null) {
                    asker.close(resume = false)
                    listener.seek(at)
                } else {
                    val jump = Jump(atMs = p.startMs, section = p.section, block = p.block, text = p.text)
                    asker.close(resume = false)
                    when {
                        p.recordingId != null -> vm.navigate(Screen.Detail(p.recordingId, jump))
                        p.readId != null -> vm.navigate(Screen.Reading(p.readId, jump))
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskContent(s: Asker.State, a: AskActions, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    var typed by remember(s.question) { mutableStateOf(if (s.phase == Phase.IDLE) s.question else "") }
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(min = 320.dp)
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
            .padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (s.title.isNotBlank()) "Ask about “${s.title}”" else "Ask about what you're hearing",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))

        if (s.question.isNotBlank() && s.phase != Phase.LISTENING && s.phase != Phase.HEARING) {
            QuestionBubble(s.question)
            Spacer(Modifier.height(16.dp))
        }

        AnimatedContent(
            targetState = s.phase,
            transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
            label = "ask-phase",
            modifier = Modifier.fillMaxWidth(),
        ) { phase ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (phase) {
                    Phase.LISTENING -> Listening(s, a)
                    Phase.HEARING -> Working("Working out your question")
                    Phase.LOOKING -> Working("Looking in this piece and its folder")
                    Phase.ANSWERING, Phase.DONE -> Answer(s)
                    Phase.IDLE -> Typing(s, typed, { typed = it }, a)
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

        if (s.sources.isNotEmpty() && (s.phase == Phase.ANSWERING || s.phase == Phase.DONE)) {
            Spacer(Modifier.height(16.dp))
            Text("Where this came from", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.sources.forEachIndexed { i, p -> SourceChip(p, look.speakers[i % look.speakers.size]) { a.holdResume(); a.openSource(p) } }
            }
        }

        if (s.phase == Phase.DONE) {
            Spacer(Modifier.height(20.dp))
            s.resumeAt?.let { ResumeCountdown(it, a) }
            ActionPill("Keep listening", a.keepListening, Modifier.fillMaxWidth().testTag("ask-keep-listening"), icon = R.drawable.ic_play)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (s.canHear) {
                    ActionPill("Ask again", { a.holdResume(); a.listen() }, Modifier.weight(1f).testTag("ask-again"), icon = R.drawable.ic_mic, main = false)
                } else {
                    ActionPill("Type again", { a.holdResume(); a.typeInstead() }, Modifier.weight(1f).testTag("ask-again"), main = false)
                }
                ActionPill("Ask Gemini", a.gemini, Modifier.weight(1f).testTag("ask-gemini"), main = false)
            }
        } else if (s.phase == Phase.ANSWERING || s.phase == Phase.IDLE) {
            Spacer(Modifier.height(20.dp))
            ActionPill(
                if (s.phase == Phase.ANSWERING) "Stop and keep listening" else "Keep listening",
                a.keepListening, Modifier.fillMaxWidth().testTag("ask-keep-listening"), main = false,
            )
        }
        Spacer(Modifier.height(16.dp))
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

/** Listening: rings of color that swell with the voice, and a way to finish early or type. */
@Composable
private fun Listening(s: Asker.State, a: AskActions) {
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
    Spacer(Modifier.height(20.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ActionPill("Done", a.doneSpeaking, Modifier.weight(1f).testTag("ask-done"))
        ActionPill("Type instead", a.typeInstead, Modifier.weight(1f).testTag("ask-type"), main = false)
    }
}

/** A short wait, with three bouncing dots in the look's colors. */
@Composable
private fun Working(text: String) {
    val look = LocalLook.current
    val t = rememberInfiniteTransition(label = "ask-dots")
    val p by t.animateFloat(0f, 3f, infiniteRepeatable(tween(1200)), label = "dots")
    Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(32.dp)) {
        for (i in 0 until 3) {
            val up = (1f - kotlin.math.abs(((p - i + 3f) % 3f) - 0.5f) * 2f).coerceIn(0f, 1f)
            Canvas(Modifier.offset(y = -(up * 10).dp).size(14.dp)) { drawCircle(look.speakers[i % look.speakers.size]) }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("ask-working"))
    Spacer(Modifier.height(24.dp))
}

/** The answer, with the sentence being spoken lit up. */
@Composable
private fun Answer(s: Asker.State) {
    val look = LocalLook.current
    if (s.sentences.isEmpty()) {
        if (s.phase == Phase.ANSWERING) Working("Thinking about it")
        return
    }
    val text = buildAnnotatedString {
        s.sentences.forEachIndexed { i, sentence ->
            if (i > 0) append(" ")
            if (i == s.speaking) withStyle(SpanStyle(background = look.highlight)) { append(sentence) } else append(sentence)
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

/** A place the answer drew on. Tapping it goes there. */
@Composable
private fun SourceChip(p: AskPassage, color: Color, onClick: () -> Unit) {
    val look = LocalLook.current
    val bg = lerp(MaterialTheme.colorScheme.surfaceContainerHighest, color, if (look.dark) 0.22f else 0.16f)
    Surface(onClick = onClick, shape = CircleShape, color = bg, modifier = Modifier.testTag("ask-source")) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(10.dp)) { drawCircle(color) }
            Spacer(Modifier.width(8.dp))
            Text(
                if (p.fromThisPiece) "This piece" else "${p.title} · ${p.where}",
                style = MaterialTheme.typography.labelLarge, maxLines = 1,
                modifier = Modifier.widthIn(max = 260.dp),
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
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
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Back to listening in $left",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).testTag("ask-resume"),
        )
        TextButton(onClick = a.holdResume, modifier = Modifier.testTag("ask-stay")) { Text("Stay here") }
    }
}

/** Typing a question, or the way back to speaking one. */
@Composable
private fun Typing(s: Asker.State, typed: String, onTyped: (String) -> Unit, a: AskActions) {
    OutlinedTextField(
        value = typed,
        onValueChange = onTyped,
        placeholder = { Text("Type your question") },
        modifier = Modifier.fillMaxWidth().testTag("ask-input"),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { a.ask(typed) }),
        shape = RoundedCornerShape(20.dp),
        minLines = 2,
    )
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ActionPill("Ask", { a.ask(typed) }, Modifier.weight(1f).testTag("ask-send"), enabled = typed.isNotBlank())
        if (s.canHear) ActionPill("Speak it", a.listen, Modifier.weight(1f).testTag("ask-speak"), icon = R.drawable.ic_mic, main = false)
    }
}
