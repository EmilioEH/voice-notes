package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.VoiceScript
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Said
import com.emilioeh.voicenotes.listen.Sentences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Gets pieces ready to be read aloud with feeling, while the phone charges: the notes model marks how each
 * sentence should sound, and settles words with two sounds ("lead" the metal, or to lead). Done in parts of
 * [PART] sentences, from where the listener is, and saved after each part beside the piece. A part that isn't
 * ready is read plainly.
 */
class Aloud(private val app: VoiceNotesApp) {
    private val dir get() = File(app.filesDir, "reads")
    private fun file(id: String) = File(dir, "$id$ENDING")

    /** What's worked out for a piece so far. [marks] holds only sentences that aren't read plainly. */
    class Ready(val stamp: String, val parts: Set<Int>, val marks: Map<Int, String>, val here: Map<Int, Map<Int, String>>) {
        /** How sentence [i] should sound; its words are left out. */
        fun line(i: Int): VoiceScript.Line? = marks[i]?.let { m ->
            VoiceScript.Line("", VoiceScript.Tone.entries[m[0] - 'a'], VoiceScript.Pace.entries[m[1] - 'a'], VoiceScript.Pause.entries[m[2] - 'a'])
        }
    }

    private val kept = ConcurrentHashMap<String, Ready>()
    private val _version = MutableStateFlow(0)
    /** Changes whenever a part is ready. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /** What's ready for [id], or null when nothing is or the text isn't the one it was worked out for. */
    fun ready(id: String, sentences: List<Pair<String, Boolean>>): Ready? = load(id)?.takeIf { it.stamp == stampOf(sentences) }

    private fun load(id: String): Ready? = kept[id] ?: runCatching {
        val o = JSONObject(file(id).readText())
        val parts = o.getJSONArray("parts")
        val marks = o.getJSONObject("marks")
        val here = o.getJSONObject("here")
        Ready(
            o.getString("stamp"), (0 until parts.length()).map { parts.getInt(it) }.toSet(),
            marks.keys().asSequence().associate { it.toInt() to marks.getString(it) },
            here.keys().asSequence().associate { s -> s.toInt() to here.getJSONObject(s).let { w -> w.keys().asSequence().associate { it.toInt() to w.getString(it) } } },
        )
    }.getOrNull()?.also { kept[id] = it }

    private fun keep(id: String, r: Ready) {
        // Deleted meanwhile: nothing to keep.
        if (app.reads.get(id) == null) return
        val o = JSONObject().put("stamp", r.stamp).put("parts", JSONArray(r.parts.sorted()))
            .put("marks", JSONObject().apply { r.marks.forEach { (i, m) -> put(i.toString(), m) } })
            .put("here", JSONObject().apply { r.here.forEach { (i, ws) -> put(i.toString(), JSONObject().apply { ws.forEach { (w, s) -> put(w.toString(), s) } }) } })
        val tmp = File(dir, "$id$ENDING.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file(id))
        kept[id] = r
        _version.value++
    }

    /** Takes everything in again after it came back from the saved folder. */
    fun reload() { kept.clear(); _version.value++ }

    /** Sentences from [from] on that are ready without a gap. */
    fun readyAhead(id: String, sentences: List<Pair<String, Boolean>>, from: Int): Int {
        val r = ready(id, sentences) ?: return 0
        var p = from / PART
        while (p in r.parts) p++
        return (minOf(p * PART, sentences.size) - from).coerceAtLeast(0)
    }

    /** Pieces worth getting ready, the one heard last first: all of a piece that was started, the opening of the others. */
    private fun pieces(): List<Read> = app.reads.reads.value.filter { it.sentences == 0 || it.position < it.sentences - 1 }
        .sortedWith(compareByDescending<Read> { it.heardDays.maxOrNull() ?: 0L }.thenByDescending { it.createdAt })

    private fun wanted(r: Read, count: Int): List<Int> {
        val all = (count + PART - 1) / PART
        if (r.position == 0 && r.heardDays.isEmpty()) return (0 until minOf(all, OPENING)).toList()
        val at = (r.position / PART).coerceAtMost(all - 1)
        return (at until all).toList() + (0 until at).toList()
    }

    /**
     * Works through what isn't ready, at most [most] parts, until [stop]. [ask] is the notes model; null from it
     * means it was stopped. Returns true when there's more to do.
     */
    suspend fun work(most: Int, stop: () -> Boolean, ask: (system: String, user: String, maxTokens: Int) -> String?): Boolean {
        var did = 0
        for (r in pieces()) {
            if (stop()) return true
            val ss = Sentences.of(r.blocks).first
            if (ss.isEmpty()) continue
            val stamp = stampOf(ss)
            for (p in wanted(r, ss.size)) {
                val now = ready(r.id, ss) ?: Ready(stamp, emptySet(), emptyMap(), emptyMap())
                if (p in now.parts) continue
                if (did >= most || stop()) return true
                val idx = (p * PART until minOf(ss.size, (p + 1) * PART)).toList()
                val (marks, here) = part(ss, idx, ask) ?: return true
                keep(r.id, Ready(stamp, now.parts + p, now.marks + marks, now.here + here))
                did++
            }
        }
        return false
    }

    /** Something isn't ready yet, going by what's known without cutting the pieces up. */
    fun waiting(): Boolean = pieces().any { r ->
        val done = load(r.id)?.parts.orEmpty()
        r.blocks.isNotEmpty() && if (r.sentences == 0) done.isEmpty() else wanted(r, r.sentences).any { it !in done }
    }

    private fun part(ss: List<Pair<String, Boolean>>, idx: List<Int>, ask: (String, String, Int) -> String?): Pair<Map<Int, String>, Map<Int, Map<Int, String>>>? {
        val marked = VoiceScript.mark(ss, idx) { system, user, most -> ask(system, user, most) } ?: return null
        val marks = marked.filter { (i, l) -> VoiceScript.line(ss[i]).let { it.tone != l.tone || it.pace != l.pace || it.pause != l.pause } }
            .mapValues { (_, l) -> "${'a' + l.tone.ordinal}${'a' + l.pace.ordinal}${'a' + l.pause.ordinal}" }
        // Words with two sounds, a few to a question.
        val alike = idx.flatMap { i -> ListenState.splitWords(ss[i].first).mapIndexedNotNull { w, t -> Said.bare(t)?.let(Said::senses)?.let { Alike(i, w, Said.bare(t)!!, it) } } }
        val here = HashMap<Int, MutableMap<Int, String>>()
        for (few in alike.chunked(QUESTIONS)) {
            val said = ask(ALIKE_SYSTEM, alikePrompt(few.map { Triple(ss[it.sentence].first, it.word, it.senses) }), 12 * few.size + 12) ?: return null
            val picks = alikePicks(said)
            few.forEachIndexed { k, a -> picks[k]?.let { a.senses.getOrNull(it) }?.let { here.getOrPut(a.sentence) { mutableMapOf() }[a.at] = it.sound } }
        }
        return marks to here
    }

    private class Alike(val sentence: Int, val at: Int, val word: String, val senses: List<Said.Sense>)

    companion object {
        const val ENDING = ".aloud"
        /** Sentences asked about together. */
        const val PART = 20
        /** Parts of a piece that wasn't started yet: about ten minutes. */
        const val OPENING = 5
        /** Parts done before the longer work on links: a couple of hours of listening. */
        const val FIRST = 60
        private const val QUESTIONS = 8

        fun stampOf(ss: List<Pair<String, Boolean>>): String = "${ss.size}:${ss.fold(7) { h, s -> h * 31 + s.first.hashCode() }}"

        private const val ALIKE_SYSTEM = "You help prepare a book to be read aloud. Answer only in the form asked."

        /** One question for a few words with two sounds. Measured on the voice-bench branch: 90 of 94 right with Gemma 4 E2B. */
        internal fun alikePrompt(few: List<Triple<String, String, List<Said.Sense>>>) = buildString {
            append("Each sentence below has a word with two meanings. For each, say which meaning it has here.\n")
            append("Reply with one line per sentence, in this form and nothing else: number | A or B\n\n")
            append(few.withIndex().joinToString("\n") { (k, q) ->
                val (sentence, word, senses) = q
                "${k + 1}. \"$sentence\" Here, ${word.lowercase()} means: ${senses.withIndex().joinToString(" or ") { (n, s) -> "${'A' + n} (${s.meaning})" }}?"
            })
        }

        /** Question (from 0) to the sense picked (from 0). */
        internal fun alikePicks(reply: String): Map<Int, Int> =
            Regex("""(?m)^\s*(\d+)\s*[|.:)]*\s*\(?([A-C])\b""").findAll(reply).associate { it.groupValues[1].toInt() - 1 to it.groupValues[2][0] - 'A' }
    }
}
