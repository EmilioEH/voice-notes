package com.emilioeh.voicenotes.ui

import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration

/** Gray wipe of a word: 0.12 s plus 0.025 s a letter. */
internal fun wipeNanos(letters: Int): Long = 120_000_000L + 25_000_000L * letters
/** Words handed over together start this far apart, left to right. */
internal const val SWEEP_STAGGER_NANOS = 55_000_000L
/** Letters added to a word already on screen ("finish" to "finished") wipe in over this long. */
internal const val GROW_NANOS = 120_000_000L

private fun ease(x: Float): Float { val c = x.coerceIn(0f, 1f); return 1 - (1 - c) * (1 - c) }

/**
 * The word-by-word timing of one paragraph, kept between updates. Each word has its own wipe (in
 * the faded color) and fill (in the ink color, once the word has settled), both left to right.
 * Each runs to its end whatever updates arrive. Words already on screen keep their place: a
 * word that grows only wipes in its new letters, a corrected word changes in place.
 */
internal class SweepWords {
    class Word(var text: String, var settled: Boolean) {
        /** Frame time the gray wipe starts; -1 = at the next frame, Long.MIN_VALUE = already there. */
        var appear = -1L
        /** Frame time the word settled; -1 = at the next frame, Long.MIN_VALUE = not yet. */
        var settle = Long.MIN_VALUE
        /** How much of the word was there before it grew. */
        var from = 0f
        var grownAt = Long.MIN_VALUE
        var done = false
    }

    val words = ArrayList<Word>()
    /** False once the paragraph has been shown; words there on first sight don't move. */
    var fresh = true
    /** Bumped when a word starts or ends moving, so the plain text is redrawn without it. */
    var version by mutableIntStateOf(0)
    var now by mutableLongStateOf(0L)

    /** Takes the paragraph's new words; the first [settledCount] of them have settled. */
    fun update(next: List<String>, settledCount: Int, animate: Boolean): Boolean {
        var changed = false
        for ((i, t) in next.withIndex()) {
            val settled = i < settledCount
            if (i < words.size) {
                val w = words[i]
                if (w.text != t) {
                    if (animate && t.startsWith(w.text) && w.text.isNotEmpty()) {
                        // The word grew: keep what's shown, wipe in the new letters.
                        w.from = w.text.length.toFloat() / t.length
                        w.grownAt = -1L
                        w.done = false
                        changed = true
                    }
                    w.text = t
                }
                if (settled && !w.settled) {
                    w.settled = true
                    if (animate) { w.settle = -1L; w.done = false; changed = true }
                }
            } else {
                val w = Word(t, settled)
                if (animate) {
                    if (settled) w.settle = -1L
                } else { w.appear = Long.MIN_VALUE; w.done = true }
                words += w
                changed = true
            }
        }
        while (words.size > next.size) { words.removeAt(words.size - 1); changed = true }
        fresh = false
        return changed
    }

    /** Starts what waits for the next frame and finishes what has run its course. True while anything moves. */
    fun frame(t: Long): Boolean {
        now = t
        var k = 0
        var moving = false
        var ended = false
        for (w in words) {
            if (w.done) continue
            if (w.appear == -1L) w.appear = t + SWEEP_STAGGER_NANOS * k++
            if (w.grownAt == -1L) w.grownAt = t
            if (w.settle == -1L) w.settle = t
            val (r, p) = progress(w, t)
            val finished = r >= 1f && (!w.settled || p >= 1f)
            if (finished) { w.done = true; ended = true } else moving = true
        }
        if (ended) version++
        return moving
    }

    /** How far the gray wipe and the ink fill have got, 0 to 1 each. */
    fun progress(w: Word, t: Long): Pair<Float, Float> {
        if (w.appear == Long.MIN_VALUE && w.grownAt == Long.MIN_VALUE && w.settle == Long.MIN_VALUE) return 1f to if (w.settled) 1f else 0f
        if (w.appear < 0 && w.appear != Long.MIN_VALUE) return 0f to 0f
        val wipe = wipeNanos(w.text.length)
        var r = if (w.appear == Long.MIN_VALUE) 1f else ease((t - w.appear).toFloat() / wipe)
        if (w.grownAt >= 0) r = minOf(r, w.from + (1 - w.from) * ease((t - w.grownAt).toFloat() / GROW_NANOS))
        else if (w.grownAt == -1L) r = minOf(r, w.from)
        val p = when {
            !w.settled -> 0f
            w.settle == Long.MIN_VALUE -> 1f
            w.settle < 0 -> 0f
            else -> {
                val start = if (w.appear == Long.MIN_VALUE) w.settle else maxOf(w.settle, w.appear + 120_000_000L)
                ease((t - start).toFloat() / (wipe + 120_000_000L))
            }
        }
        return r to minOf(p, r)
    }
}

/** True when the phone's "remove animations" setting is on. */
@Composable
internal fun animationsOff(): Boolean {
    val ctx = LocalContext.current
    return remember { runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
}

/**
 * A paragraph of live words that sweep in left to right: each new word wipes in faded, then
 * once it settles the ink fills it from the left. [tail] is the newest word, still faded after
 * [text]. The plain text is laid out once per update; the moving words are drawn over it each
 * frame, clipped to their own box, so nothing is laid out again while they move.
 */
@Composable
internal fun SweepText(
    text: String,
    tail: String,
    unsure: List<IntRange>,
    style: TextStyle,
    ink: Color,
    faded: Color,
    underline: Color,
    animateFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val full = if (tail.isBlank()) text else if (text.isEmpty()) tail else "$text $tail"
    val spans = remember(full) { wordSpans(full) }
    val still = animationsOff()
    val sweep = remember { SweepWords() }
    val words = spans.map { full.substring(it.first, it.last + 1) }
    val settledCount = if (tail.isBlank()) words.size else words.size - 1
    // Keep the words in step with what's shown (done in composition so the first frame is right).
    remember(full, settledCount) {
        sweep.update(words, settledCount, animate = !still && (!sweep.fresh || (animateFirst && words.size <= 3)))
    }
    val version = sweep.version
    LaunchedEffect(version, full, settledCount) {
        while (true) {
            var more = false
            withFrameNanos { more = sweep.frame(it) }
            if (!more) break
        }
    }
    val tailAt = full.length - tail.trim().length
    val base = remember(full, settledCount, unsure, ink, faded, underline, version) {
        buildAnnotatedString(full) {
            for (u in unsure) {
                if (u.first >= 0 && u.last < text.length && u.last >= u.first) {
                    addStyle(SpanStyle(textDecoration = TextDecoration.Underline, color = underline), u.first, u.last + 1)
                }
            }
            if (tail.isNotBlank()) addStyle(SpanStyle(color = faded), tailAt, full.length)
            // Words still moving are drawn over the text instead, so leave their place clear.
            for ((i, w) in sweep.words.withIndex()) {
                if (!w.done && i < spans.size) addStyle(SpanStyle(color = Color.Transparent), spans[i].first, spans[i].last + 1)
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val measurer = rememberTextMeasurer()
    Text(
        base,
        style = style,
        color = ink,
        onTextLayout = { layout = it },
        modifier = modifier.drawWithContent {
            drawContent()
            val l = layout ?: return@drawWithContent
            val t = sweep.now
            val moving = sweep.words.withIndex().filter { !it.value.done && it.index < spans.size }
            if (moving.isEmpty() || l.layoutInput.text.text != full) return@drawWithContent
            val plain = measurer.measure(AnnotatedString(full), style, constraints = l.layoutInput.constraints, density = this)
            for ((i, w) in moving) {
                val s = spans[i]
                val line = l.getLineForOffset(s.first)
                val left = l.getBoundingBox(s.first).left
                val right = l.getBoundingBox(s.last).right
                val top = l.getLineTop(line)
                val bottom = l.getLineBottom(line)
                val width = right - left
                val (r, p) = sweep.progress(w, t)
                // Ink on the filled part, gray only on the rest: never one over the other, or the
                // soft glyph edges add up and the word looks bold while it fills.
                val split = left + width * p
                if (r > p) clipRect(split, top, left + width * r, bottom) { drawText(plain, color = faded, topLeft = Offset.Zero) }
                if (p > 0f) clipRect(left, top, split, bottom) { drawText(plain, color = ink, topLeft = Offset.Zero) }
            }
        },
    )
}

/** Where each word of [s] starts and ends. */
internal fun wordSpans(s: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    var i = 0
    while (i < s.length) {
        while (i < s.length && s[i] == ' ') i++
        if (i >= s.length) break
        val start = i
        while (i < s.length && s[i] != ' ') i++
        out += start until i
    }
    return out
}

private inline fun buildAnnotatedString(text: String, block: AnnotatedString.Builder.() -> Unit): AnnotatedString =
    AnnotatedString.Builder(text).apply(block).toAnnotatedString()
