package com.emilioeh.voicenotes.work

import android.os.Process
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.AudioLevel
import com.emilioeh.voicenotes.ai.LiveTranscriber
import com.emilioeh.voicenotes.ai.Nemotron
import com.emilioeh.voicenotes.ai.NemotronDiarizer
import com.emilioeh.voicenotes.ai.PieceCuts
import com.emilioeh.voicenotes.ai.SherpaEngine
import com.emilioeh.voicenotes.data.LiveTags
import com.emilioeh.voicenotes.data.LiveWords
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.Speakers
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.SpeechEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One line on the recording screen: finished (from Parakeet) or still a draft (from the live model). */
data class LiveLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    /** The speaker as the live pass hears them so far, or -1. Settles once recording stops. */
    val speaker: Int = -1,
    val tag: LiveTags.Tag? = null,
    /** Words to check (where the draft and the transcript heard different words), as character ranges. */
    val unsure: List<IntRange> = emptyList(),
    val draft: Boolean = false,
)

/** What the recording screen shows of the live words. */
data class LiveState(
    val recordingId: String? = null,
    /** True when the live text model is downloaded and turned on. */
    val words: Boolean = false,
    /** True when the transcript is being written while recording (Parakeet, a piece at a time). */
    val pieces: Boolean = false,
    val loading: Boolean = false,
    val lines: List<LiveLine> = emptyList(),
    /** The line being heard right now, not finished yet (already part of [lines]). */
    val current: String = "",
    /** The newest word, shown faded after the last line once it has settled; empty while it may still change. */
    val tail: String = "",
    /** When the newest word was said. */
    val tailAtMs: Long = -1,
    /** True when the phone can't keep up with the live model: the words run late, and they catch up. */
    val behind: Boolean = false,
    /** When the last word was heard, in ms from the start (to tell when sound has no words in it). */
    val lastWordAtMs: Long = -1,
    /** How much of the recording already has its finished transcript. */
    val doneMs: Long = 0,
    /** How many different voices have been heard so far. */
    val voices: Int = 0,
    val error: String? = null,
) {
    /** The last word said, for the big word on screen. */
    val lastWord: String get() = (current.ifBlank { lines.lastOrNull { it.draft }?.text ?: lines.lastOrNull()?.text ?: "" })
        .trim().split(Regex("\\s+")).lastOrNull().orEmpty()
}

/**
 * The work done while recording, so the words show as you talk and the transcript is ready when
 * you stop. Three parts, each on its own thread so recording itself never waits on them:
 *  - The live model (Nemotron Speech Streaming) turns audio into a quick draft of the words.
 *  - Parakeet, the speech model that writes the transcript, reads each 20 to 30 second piece once
 *    it's recorded. It cuts the pieces exactly where the whole-file pass would, so the words are
 *    the same as if it had run after you stopped.
 *  - The speaker model works through the audio a chunk at a time, as it's built to.
 * When recording stops, [finish] does the last piece and leaves what it found for the transcript
 * job, which then only has the speaker check and the notes left to do.
 */
class LiveSession(private val recordingId: String) {
    private val app = VoiceNotesApp.instance
    private val settings = app.settings.current
    private val liveModel = liveModelFor(app)?.takeIf { settings.liveText }
    private val pace = LivePace()
    private var lastPaceLog = 0L
    /** Words shown so far, to time each new one. */
    private var wordsShown = 0
    private val speech = app.models.selected(ModelKind.WHISPER)?.takeIf { it.engine == SpeechEngine.SHERPA_NEMO && settings.liveText }
    private val speakerModel = app.models.selected(ModelKind.SPEAKER)?.takeIf { settings.speakerLabels && speech != null }

    /** The recording as float32, written as it comes in: the pieces are read back from here. */
    val pcm: File = pcmFile(app, recordingId)
    private val out: RandomAccessFile
    @Volatile private var written = 0L
    private val energy = PieceCuts.Energy()
    private val lock = Object()

    private val queue = LinkedBlockingQueue<FloatArray>()
    @Volatile private var stopping = false
    private var wordsThread: Thread? = null
    private var piecesThread: Thread? = null

    // Live words.
    @Volatile private var heardMs = 0L
    private val finished = ArrayList<LiveTranscriber.Utterance>()
    @Volatile private var current: LiveTranscriber.Utterance? = null
    private val level = com.emilioeh.voicenotes.ai.LiveGain()
    /** The newest word as last shown, to tell when it has settled. */
    private var lastTail: Pair<Long, String>? = null

    // Finished transcript so far.
    private var cutAt = 0L
    private val segments = ArrayList<Segment>()
    private val unsure = ArrayList<LiveWords.Unsure>()
    private var engine: SherpaEngine? = null
    private var diarizer: NemotronDiarizer? = null
    private var stepper: NemotronDiarizer.Stepper? = null
    private var gain = 0f
    private var turns: List<Triple<Long, Long, Int>> = emptyList()
    @Volatile private var failed: String? = null

    init {
        pcm.parentFile?.mkdirs()
        out = RandomAccessFile(pcm, "rw").apply { setLength(0) }
        _state.value = LiveState(recordingId = recordingId, words = liveModel != null, pieces = speech != null, loading = liveModel != null)
        if (liveModel != null) wordsThread = thread(name = "live-words") { runWords() }
        if (speech != null) piecesThread = thread(name = "live-pieces") { runPieces() }
    }

    /** Takes the audio just written to the recording (called on the recorder's thread). */
    fun onAudio(shorts: ShortArray, n: Int) {
        val f = FloatArray(n) { shorts[it] / 32768f }
        val bytes = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asFloatBuffer().put(f)
        synchronized(lock) {
            runCatching { out.seek(written * 4); out.write(bytes.array(), 0, n * 4) }
            written += n
            energy.add(f)
        }
        // The live model never skips sound: if the phone is busy it falls behind for a moment and
        // catches up, rather than leaving a gap in the words.
        if (liveModel != null) queue.offer(f.copyOf())
    }

    private fun runWords() {
        // The words on screen come first: the transcript pieces wait for them, not the other way.
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND) }
        val m = liveModel ?: return
        val live = try {
            // The fast model does about three times the work per second of the half-second one, so
            // it gets a third core (the speed check: about 0.4 of each second busy on two cores of a
            // server CPU, 0.6 on one).
            LiveTranscriber(app.models.dir(m), if (m.id == com.emilioeh.voicenotes.models.ModelCatalog.LIVE_ID) 3 else 2)
        } catch (t: Throwable) {
            CrashReporter.crumb("live words: $t")
            _state.value = _state.value.copy(words = false, loading = false, error = t.message)
            return
        }
        _state.value = _state.value.copy(loading = false)
        try {
            var fed = 0L
            while (true) {
                val f = queue.poll(200, TimeUnit.MILLISECONDS)
                if (f == null) { if (stopping) break else continue }
                val t0 = System.nanoTime()
                val us = live.accept(level.apply(f))
                val busy = (System.nanoTime() - t0) / 1_000_000
                fed += f.size
                heardMs = fed * 1000 / PieceCuts.RATE
                pace.step(f.size * 1000L / PieceCuts.RATE, busy, queue.size * f.size * 1000L / PieceCuts.RATE, heardMs)
                paceCheck(m.id)
                synchronized(finished) {
                    us.filter { it.done }.forEach { finished += it }
                    current = us.lastOrNull { !it.done }
                }
                publish()
            }
            live.finish()?.let { u -> synchronized(finished) { finished += u; current = null } }
            CrashReporter.crumb(pace.line(modelName(m.id)))
            heardMs = Long.MAX_VALUE
            publish()
        } catch (t: Throwable) {
            CrashReporter.crumb("live words failed: $t")
            _state.value = _state.value.copy(words = false, error = "Live text stopped: ${t.message}")
        } finally {
            live.close()
        }
    }

    /**
     * Every half minute, a line for the engine log on how live text keeps up. The first time the
     * phone clearly can't keep up with the fast model, the half-second model is fetched so the next
     * recording uses it; this one catches up as it can (no sound is skipped).
     */
    private fun paceCheck(id: String) {
        val now = heardMs
        if (now - lastPaceLog >= 30_000) {
            lastPaceLog = now
            CrashReporter.crumb(pace.line(modelName(id)))
        }
        if (pace.slow && !_state.value.behind) {
            _state.value = _state.value.copy(behind = true)
            CrashReporter.crumb("live text: the phone can't keep up with the ${modelName(id)} model; " + pace.line(modelName(id)))
            if (id == com.emilioeh.voicenotes.models.ModelCatalog.LIVE_ID) {
                markSlow(app)
                app.models.byId(com.emilioeh.voicenotes.models.ModelCatalog.LIVE_FALLBACK_ID)?.let { fb ->
                    if (fb.id !in app.models.installed.value) runCatching { app.models.download(fb) }
                }
            }
        }
    }

    private fun runPieces() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            val m = speech ?: return
            val e = SherpaEngine()
            val f = m.allFiles
            e.load(app.models.dir(m), f[0], f[1], f[2], f[3], 2)
            engine = e
            speakerModel?.let { sm ->
                runCatching {
                    val d = NemotronDiarizer(app.models.dir(sm), 2)
                    diarizer = d
                    stepper = d.Stepper()
                }.onFailure { CrashReporter.crumb("live speakers: $it") }
            }
            while (!stopping) {
                val next = synchronized(lock) { PieceCuts.nextLive(energy.frames, energy.done, cutAt) }
                if (next == null) { Thread.sleep(500); continue }
                // Give the live draft a moment to reach the end of this piece, so the two can be compared.
                val waitUntil = System.currentTimeMillis() + 8_000
                while (liveModel != null && _state.value.words && heardMs < next * 1000 / PieceCuts.RATE + 1_500 &&
                    System.currentTimeMillis() < waitUntil && !stopping) Thread.sleep(200)
                if (stopping) break
                piece(cutAt, next)
                cutAt = next
                speakers(last = false)
                publish()
            }
        } catch (t: Throwable) {
            failed = t.message ?: t.toString()
            CrashReporter.crumb("live pieces failed: $t")
        }
    }

    /** Transcribes the piece of the recording from sample [from] to [to]. */
    private fun piece(from: Long, to: Long) {
        val e = engine ?: return
        val samples = synchronized(lock) { read(from, (to - from).toInt()) }
        val p = e.decodePiece(samples, from, to)
        val a = from * 1000 / PieceCuts.RATE
        val b = to * 1000 / PieceCuts.RATE
        val draft = draftWords().filter { it.first >= a - 200 && it.first < b }
        synchronized(segments) {
            segments += p.segments
            unsure += LiveWords.unsure(p.words, draft)
        }
    }

    /** The speaker model, as far as the audio allows. */
    private fun speakers(last: Boolean) {
        val st = stepper ?: return
        val total = synchronized(lock) { written }
        if (gain == 0f) {
            if (!last && total < 20L * PieceCuts.RATE) return
            // The whole-file pass evens the level of the whole recording; here the first half
            // minute sets it, since the rest isn't in yet.
            gain = AudioLevel.gainFor(synchronized(lock) { read(0, minOf(total, 30L * PieceCuts.RATE).toInt()) })
        }
        val g = gain
        st.advance(total, last, read = { from, count ->
            val v = synchronized(lock) { read(from.toLong(), count) }
            if (g > 1.01f) for (i in v.indices) v[i] *= g
            v
        })
        turns = Nemotron.turns(st.probabilities(), st.framesDone)
    }

    private fun read(from: Long, count: Int): FloatArray {
        val bytes = ByteArray(count * 4)
        out.seek(from * 4)
        out.readFully(bytes)
        val v = FloatArray(count)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(v)
        return v
    }

    private fun draftWords(): List<Pair<Long, String>> = synchronized(finished) {
        finished.flatMap { it.words } + (current?.words ?: emptyList())
    }

    /** Puts what's known so far on screen. */
    @Synchronized
    private fun publish() {
        val segs = synchronized(segments) { segments.toList() }
        val uns = synchronized(segments) { unsure.toList() }
        val doneMs = segs.lastOrNull()?.endMs?.let { maxOf(it, cutAt * 1000 / PieceCuts.RATE) } ?: (cutAt * 1000 / PieceCuts.RATE)
        val withSpeakers = if (turns.isNotEmpty()) Speakers.assignRaw(segs, turns) else segs
        val bits = ArrayList<LiveLines.Bit>(withSpeakers.size + 8)
        for (s in withSpeakers) bits += LiveLines.Bit(s.startMs, s.endMs, s.text.trim(), s.speaker, LiveWords.ranges(s, uns))
        // The draft for what Parakeet hasn't reached yet.
        val (done, cur) = synchronized(finished) { finished.toList() to current }
        var lastAt = -1L
        for (u in done) {
            val words = u.words.filter { it.first >= doneMs }
            if (words.isEmpty()) continue
            bits += LiveLines.Bit(words.first().first, words.last().first + 400, words.joinToString(" ") { it.second }, draft = true)
            lastAt = maxOf(lastAt, words.last().first)
        }
        val curWords = cur?.words?.filter { it.first >= doneMs }.orEmpty()
        val (shown, tail, keep) = LiveLines.settled(curWords, lastTail)
        lastTail = keep
        if (shown.isNotEmpty()) {
            bits += LiveLines.Bit(shown.first().first, shown.last().first + 400, shown.joinToString(" ") { it.second }, draft = true)
        }
        curWords.lastOrNull()?.let { lastAt = maxOf(lastAt, it.first) }
        if (lastAt < 0) lastAt = segs.lastOrNull()?.endMs ?: -1L
        // How late each newly shown word is: from when it was said to now (the sound written so far).
        val curAll = cur?.words.orEmpty()
        val all = done.flatMap { it.words } + (if (tail.isNotEmpty()) curAll else curAll.dropLast(1))
        if (all.size > wordsShown) {
            val nowMs = synchronized(lock) { written } * 1000 / PieceCuts.RATE
            all.drop(wordsShown).forEach { pace.shown(nowMs - it.first) }
        }
        wordsShown = all.size
        _state.value = _state.value.copy(
            lines = LiveLines.group(bits),
            current = shown.joinToString(" ") { it.second },
            tail = tail,
            tailAtMs = if (tail.isNotEmpty()) keep?.first ?: -1 else -1,
            lastWordAtMs = maxOf(_state.value.lastWordAtMs, lastAt),
            doneMs = doneMs,
            voices = turns.map { it.third }.distinct().size,
        )
    }

    /**
     * Recording has stopped and every sample is written: does the rest and saves what the transcript
     * job needs. Returns true when the whole recording has its transcript this way.
     */
    fun finish(): Boolean {
        stopping = true
        runCatching { wordsThread?.join(15_000) }
        runCatching { piecesThread?.join(60_000) }
        var ok = false
        try {
            val e = engine
            val total = synchronized(lock) { written }
            if (e != null && failed == null && total > 0) {
                val all = synchronized(lock) { energy.all() }
                var pos = cutAt
                while (total - pos > PieceCuts.MAX_CHUNK) {
                    val next = PieceCuts.next(all, all.size, pos)
                    piece(pos, next)
                    pos = next
                }
                if (total > pos) piece(pos, total)
                cutAt = total
                runCatching { speakers(last = true) }.onFailure { stepper = null; CrashReporter.crumb("live speakers end: $it") }
                save(total)
                ok = true
            }
        } catch (t: Throwable) {
            CrashReporter.crumb("live finish failed: $t")
        } finally {
            runCatching { engine?.release() }
            runCatching { diarizer?.close() }
            runCatching { out.close() }
            engine = null
            diarizer = null
            _state.value = LiveState()
        }
        if (!ok) pcm.delete()
        return ok
    }

    /** Leaves the transcript (and the speaker model's work) for the transcript job. */
    private fun save(total: Long) {
        val dir = app.store.dir(recordingId)
        val segs = JSONArray()
        synchronized(segments) {
            for (s in segments) segs.put(JSONObject().put("s", s.startMs).put("e", s.endMs).put("t", s.text))
        }
        val st = stepper
        val o = JSONObject()
            .put("version", 1)
            .put("model", speech?.name ?: "")
            .put("samples", total)
            .put("segments", segs)
            .put("gain", gain.toDouble())
            .put("frames", st?.framesDone ?: 0)
        if (st != null) {
            val probs = st.probabilities()
            val bb = ByteBuffer.allocate(probs.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.asFloatBuffer().put(probs)
            File(dir, PROBS).writeBytes(bb.array())
        }
        File(dir, UNSURE).writeText(LiveWords.toJson(synchronized(segments) { unsure.toList() }))
        File(dir, RESULT).writeText(o.toString())
    }

    /** Stops everything without saving (the recording failed to start, or was thrown away). */
    fun cancel() {
        stopping = true
        queue.clear()
        runCatching { piecesThread?.join(5_000) }
        runCatching { engine?.release() }
        runCatching { diarizer?.close() }
        runCatching { out.close() }
        pcm.delete()
        _state.value = LiveState()
    }

    /** What the live pass left for the transcript job. */
    data class Result(val model: String, val samples: Long, val segments: List<Segment>, val gain: Float, val frames: Int, val probs: FloatArray?)

    companion object {
        const val RESULT = "live.json"
        const val PROBS = "live-probs.f32"
        const val UNSURE = "unsure.json"

        private val _state = MutableStateFlow(LiveState())
        val state: StateFlow<LiveState> = _state.asStateFlow()

        /** For the screen checks: puts a made-up live state on screen. */
        internal fun show(s: LiveState) { _state.value = s }

        fun pcmFile(app: VoiceNotesApp, id: String) = File(app.cacheDir, "live/$id.f32")

        private fun modelName(id: String) = when (id) {
            com.emilioeh.voicenotes.models.ModelCatalog.LIVE_ID -> "fast (0.16 s)"
            com.emilioeh.voicenotes.models.ModelCatalog.LIVE_FALLBACK_ID -> "half-second"
            else -> id
        }

        private fun prefs(app: VoiceNotesApp) = app.getSharedPreferences("live", android.content.Context.MODE_PRIVATE)

        /** Remembers that this phone can't keep up with the fast live model. */
        fun markSlow(app: VoiceNotesApp) { prefs(app).edit().putBoolean("slow_fast_model", true).apply() }

        /**
         * The live model to use: the fast one, unless this phone has fallen behind with it before and
         * the half-second one is there.
         */
        fun liveModelFor(app: VoiceNotesApp): com.emilioeh.voicenotes.models.ModelInfo? {
            val have = app.models.installedOf(ModelKind.LIVE)
            val fast = have.firstOrNull { it.id == com.emilioeh.voicenotes.models.ModelCatalog.LIVE_ID }
            val slow = have.firstOrNull { it.id == com.emilioeh.voicenotes.models.ModelCatalog.LIVE_FALLBACK_ID }
            return if (prefs(app).getBoolean("slow_fast_model", false)) slow ?: fast else fast ?: slow
        }

        /** True when there's something to do while recording: live text is on and its model or Parakeet is there. */
        fun wanted(app: VoiceNotesApp): Boolean {
            if (!app.settings.current.liveText) return false
            return app.models.installedOf(ModelKind.LIVE).isNotEmpty() ||
                app.models.selected(ModelKind.WHISPER)?.engine == SpeechEngine.SHERPA_NEMO
        }

        fun result(dir: File): Result? = runCatching {
            val f = File(dir, RESULT)
            if (!f.exists()) return null
            val o = JSONObject(f.readText())
            val a = o.getJSONArray("segments")
            val segs = List(a.length()) { a.getJSONObject(it).let { s -> Segment(s.getLong("s"), s.getLong("e"), s.getString("t")) } }
            val pf = File(dir, PROBS)
            val probs = if (pf.exists()) {
                val fb = ByteBuffer.wrap(pf.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                FloatArray(fb.remaining()).also { fb.get(it) }
            } else null
            Result(o.optString("model"), o.getLong("samples"), segs, o.optDouble("gain", 1.0).toFloat(), o.optInt("frames"), probs)
        }.getOrNull()

        /** Removes what the live pass left, once the transcript is saved (the words to check stay). */
        fun clear(app: VoiceNotesApp, id: String) {
            val dir = app.store.dir(id)
            File(dir, RESULT).delete()
            File(dir, PROBS).delete()
            pcmFile(app, id).delete()
        }
    }
}
