package com.emilioeh.voicenotes.listen

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.emilioeh.voicenotes.ai.LlamaEngine
import com.emilioeh.voicenotes.ai.TtsListener
import com.emilioeh.voicenotes.ai.TtsNative
import com.emilioeh.voicenotes.ai.VoiceScript
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ListenState(
    val readId: String? = null,
    val title: String = "",
    /** The words the voice says, sentence by sentence (numbers and units written out). */
    val sentences: List<String> = emptyList(),
    /** Sentence and word being heard now. */
    val sentence: Int = 0,
    val word: Int = 0,
    /** The listener asked to play (the audio may still be on its way, see [waiting]). */
    val playing: Boolean = false,
    /** Playing, but the next sentence isn't made yet. */
    val waiting: Boolean = false,
    /** Loudness of what's heard now, 0 to 1, for the voice visualization. */
    val level: Float = 0f,
    val finished: Boolean = false,
    /** Kokoro isn't on the phone yet. */
    val needsVoice: Boolean = false,
    /** Download progress of Kokoro, 0 to 1, while it downloads. */
    val downloading: Float? = null,
    val loadingVoice: Boolean = false,
    /** The page's text is being turned into sentences to say. */
    val preparing: Boolean = false,
    val voices: List<String> = emptyList(),
    val voice: String = DEFAULT_VOICE,
    val speed: Float = 1f,
    /** The script step (tone, pace and pauses from the summary model) is marking sentences. */
    val scriptOn: Boolean = false,
    /** Why the script step isn't used, when it isn't. */
    val scriptNote: String? = null,
    /** Sentences made ahead of what's heard. */
    val ahead: Int = 0,
    /** Sentences the script step has marked so far. */
    val marked: Int = 0,
    val error: String? = null,
    /** The page paragraph each sentence comes from, so the reading view can lay sentences out as paragraphs. */
    val paragraphs: List<Int> = emptyList(),
    /** Which sentences are headings (chapters and sections). */
    val headings: List<Boolean> = emptyList(),
    /** The PDF page each sentence is on, from 1; empty when the piece has no pages. */
    val pages: List<Int> = emptyList(),
    /** Seconds of speech per word, measured from what the voice has made (0 until it has made some). */
    val measuredSecPerWord: Float = 0f,
) {
    val words: List<String> get() = sentences.getOrNull(sentence)?.let { splitWords(it) }.orEmpty()

    /** Seconds of speech per word: measured once the voice has spoken a little, otherwise 150 words a minute. */
    val secPerWord: Float get() = if (measuredSecPerWord > 0f) measuredSecPerWord else 0.4f / speed.coerceAtLeast(0.25f)

    companion object {
        const val DEFAULT_VOICE = "af_heart"
        fun splitWords(s: String) = s.split(Regex("\\s+")).filter { it.isNotBlank() }
    }
}

/**
 * Reads a saved page aloud with Kokoro: it makes each sentence's audio a little ahead of the
 * listener, plays it as soon as it's ready, and knows which word is being heard. The script
 * step runs beside it: the summary model marks tone, pace and pauses a batch of sentences ahead,
 * and a sentence the script hasn't reached in time is read plainly, so listening starts at once.
 *
 * One page is open at a time. Kokoro, the summary model and the speaker each have their own
 * thread, because a loaded model isn't thread safe and making audio must never wait on playback.
 */
class Listener(
    private val context: Context,
    private val models: ModelManager,
    private val settings: Settings,
    private val reads: ReadStore,
) {
    private val voiceThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "listen-voice").apply { priority = Thread.MAX_PRIORITY }
    }.asCoroutineDispatcher()
    private val scriptThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "listen-script")
    }.asCoroutineDispatcher()
    private val voiceScope = CoroutineScope(SupervisorJob() + voiceThread)
    private val scriptScope = CoroutineScope(SupervisorJob() + scriptThread)

    /** An answer is being spoken: making the piece's audio ahead waits, so the answer comes quickly. */
    @Volatile private var asideBusy = false
    /** A question is being answered with the summary model: the script step waits its turn. */
    @Volatile private var askHold = false

    private val _state = MutableStateFlow(ListenState())
    val state: StateFlow<ListenState> = _state.asStateFlow()

    private class Made(val file: File, val speech: Int, val total: Int, val levels: FloatArray)

    @Volatile private var voiceHandle = 0L
    private var sampleRate = 24_000
    private var pairs: List<Pair<String, Boolean>> = emptyList()
    /** The page's paragraph each sentence comes from. */
    private var blockOf = IntArray(0)
    private val made = ConcurrentHashMap<Int, Made>()
    private val lines = ConcurrentHashMap<Int, VoiceScript.Line>()
    @Volatile private var epoch = 0
    @Volatile private var cursor = 0
    /** Speech made so far at this voice and speed, to tell how long the rest will take. */
    private var spokenSec = 0.0
    private var spokenWords = 0
    private var genJob: Job? = null
    /** Rests the voice, the script step and the player a minute after a pause (see [rest]). */
    private var restJob: Job? = null
    private val restScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scriptJob: Job? = null
    private val director = LlamaEngine("listening").also { e ->
        // Stop waiting for the job engine once the script step was stopped and no question waits.
        e.giveUp = { scriptJob?.isActive != true && !askHold }
    }
    private var player: SentencePlayer? = null
    private val cacheRoot = File(context.cacheDir, "listen")
    private val prefs = context.getSharedPreferences("listen", Context.MODE_PRIVATE)

    val kokoro get() = models.byId(KOKORO_ID)

    // ---------------- opening a page ----------------

    /** Opens [readId] for listening (does nothing if it's already open). */
    @Volatile private var opening: String? = null
    @Volatile private var loadedVoices: List<String> = emptyList()

    /** Opens a saved page for listening. The text is prepared off the main thread: a long page takes a while. */
    suspend fun open(readId: String) {
        if (_state.value.readId == readId) return
        val r = reads.get(readId) ?: run { note("open: no saved page $readId"); return }
        close()
        opening = readId
        _state.value = ListenState(title = r.title, preparing = true, voices = loadedVoices)
        val t0 = System.currentTimeMillis()
        val ps = withContext(Dispatchers.Default) {
            cacheRoot.deleteRecursively()
            val out = mutableListOf<Pair<String, Boolean>>()
            val from = mutableListOf<Int>()
            for ((bi, b) in r.blocks.withIndex()) {
                val spoken = Speakable.speak(b.text)
                if (spoken.isBlank()) continue
                if (b.heading) out += (spoken.trimEnd('.', ':') + ".") to true
                else out += VoiceScript.sentences(spoken)
                while (from.size < out.size) from += bi
            }
            out to from.toIntArray()
        }.let { (sentences, from) -> blockOf = from; sentences }
        if (opening != readId) return
        opening = null
        note("prepared ${r.blocks.size} blocks into ${ps.size} sentences in ${System.currentTimeMillis() - t0} ms")
        pairs = ps
        spokenSec = 0.0; spokenWords = 0
        cursor = r.position.coerceIn(0, maxOf(0, ps.size - 1))
        val installed = kokoro?.let { it.id in models.installed.value } == true
        _state.value = ListenState(
            readId = r.id, title = r.title, sentences = ps.map { it.first }, sentence = cursor,
            paragraphs = blockOf.toList(), headings = blockOf.map { r.blocks.getOrNull(it)?.heading == true },
            pages = if (r.blocks.any { it.page > 0 }) blockOf.map { r.blocks.getOrNull(it)?.page ?: 0 } else emptyList(),
            needsVoice = !installed, voice = prefs.getString(PREF_VOICE, ListenState.DEFAULT_VOICE) ?: ListenState.DEFAULT_VOICE,
            speed = prefs.getFloat(PREF_SPEED, 1f), voices = loadedVoices,
        )
        reads.setPosition(r.id, cursor, ps.size)
        if (installed) loadVoice()
    }

    /** Downloads Kokoro (about 270 MB) inside the app. */
    fun downloadVoice() {
        val m = kokoro ?: return
        models.download(m)?.let { err -> _state.update { it.copy(error = err) } }
        voiceScope.launch {
            while (isActive) {
                val p = models.downloads.value[m.id]
                if (m.id in models.installed.value && p == null) break
                if (p?.failed != null) {
                    _state.update { it.copy(downloading = null, error = p.failed) }
                    return@launch
                }
                _state.update { it.copy(downloading = p?.fraction ?: 0f) }
                delay(300)
            }
            _state.update { it.copy(downloading = null, needsVoice = false) }
            loadVoice()
        }
    }

    private fun loadVoice() {
        if (voiceHandle != 0L) return
        val m = kokoro ?: return
        _state.update { it.copy(loadingVoice = true, error = null) }
        voiceScope.launch {
            val dir = models.dir(m)
            note("loading Kokoro from $dir")
            val h = TtsNative.nativeLoad(models.file(m).absolutePath, File(dir, m.extraFiles.first()).absolutePath, 2048, settings.current.threads)
            if (h == 0L) {
                val why = TtsNative.nativeLoadError().ifBlank { "unknown error" }
                note("Kokoro failed to load: $why")
                _state.update { it.copy(loadingVoice = false, error = "Kokoro couldn't load: $why") }
                return@launch
            }
            voiceHandle = h
            sampleRate = TtsNative.nativeSampleRate(h)
            val voices = TtsNative.nativeVoices(h).toList()
            loadedVoices = voices
            _state.update { s ->
                s.copy(
                    loadingVoice = false, voices = voices,
                    voice = if (s.voice in voices) s.voice else voices.firstOrNull { it == ListenState.DEFAULT_VOICE } ?: voices.firstOrNull() ?: s.voice,
                )
            }
            note("Kokoro loaded, ${voices.size} voices, $sampleRate Hz")
        }
    }

    // ---------------- controls ----------------

    fun play() {
        val s = _state.value
        if (s.readId == null || s.sentences.isEmpty()) return
        if (s.needsVoice) return
        if (s.finished) seek(0)
        restJob?.cancel(); restJob = null
        if (voiceHandle == 0L) loadVoice()
        _state.update { it.copy(playing = true, finished = false, error = null) }
        startMaking()
        val p = player ?: SentencePlayer().also { player = it; it.start(cursor) }
        p.paused = false
        ListenService.start(context)
    }

    fun pause() {
        player?.paused = true
        _state.update { it.copy(playing = false, waiting = false) }
        restLater()
    }

    private fun restLater() {
        restJob?.cancel()
        restJob = restScope.launch {
            delay(REST_AFTER_MS)
            // An answer being worked out or spoken keeps the models: wait for it.
            while (asideBusy || askHold) delay(5_000)
            if (!_state.value.playing) rest()
        }
    }

    /**
     * Stops all work while paused: making the voice ahead, the script step (which frees its model) and
     * the player's thread. What was already made is kept, and Play starts it all again from here, so a
     * paused piece uses no processor time in the background.
     */
    private fun rest() {
        note("resting while paused")
        player?.stop()
        player = null
        genJob?.cancel(); genJob = null
        scriptJob?.cancel(); scriptJob = null
        director.abort()
        scriptScope.launch { director.release() }
        // The reading voice goes too, so a paused piece holds no model while the app is in the background.
        voiceHandle.takeIf { it != 0L }?.let { TtsNative.nativeAbort(it) }
        voiceScope.launch {
            val h = voiceHandle
            voiceHandle = 0L
            if (h != 0L) TtsNative.nativeFree(h)
            // Play pressed just as it rested: load the voice again.
            if (_state.value.playing) loadVoice()
        }
    }

    fun toggle() = if (_state.value.playing) pause() else play()

    /** Back to the start of this sentence, or to the one before when just past its start. */
    fun back() {
        val p = player
        val s = _state.value
        val target = if (p != null && p.heardOffset > sampleRate * 2) s.sentence else s.sentence - 1
        seek(target.coerceAtLeast(0))
    }

    fun forward() = seek((_state.value.sentence + 1).coerceAtMost(maxOf(0, pairs.size - 1)))

    fun seek(sentence: Int) {
        if (pairs.isEmpty()) return
        cursor = sentence.coerceIn(0, pairs.size - 1)
        _state.update { it.copy(sentence = cursor, word = 0, finished = false) }
        player?.seek(cursor)
        _state.value.readId?.let { reads.setPosition(it, cursor, pairs.size) }
    }

    /**
     * Skips about [seconds] of listening (negative goes back). Reading moves a sentence at a time, so
     * it lands on the start of the sentence nearest that point.
     */
    fun skip(seconds: Float) {
        val s = _state.value
        if (pairs.isEmpty()) return
        val words = IntArray(pairs.size) { ListenState.splitWords(pairs[it].first).size }
        var budget = kotlin.math.abs(seconds) / s.secPerWord
        var i = s.sentence
        if (seconds < 0) {
            budget -= s.word
            while (budget > 0 && i > 0) { i--; budget -= words[i] }
        } else {
            budget -= (words[i] - s.word).coerceAtLeast(0)
            i++
            while (budget > 0 && i < pairs.size - 1) { budget -= words[i]; i++ }
            i = i.coerceAtMost(pairs.size - 1)
        }
        seek(i)
    }

    fun setVoice(v: String) {
        prefs.edit().putString(PREF_VOICE, v).apply()
        _state.update { it.copy(voice = v) }
        remake()
    }

    fun setSpeed(x: Float) {
        prefs.edit().putFloat(PREF_SPEED, x).apply()
        _state.update { it.copy(speed = x) }
        remake()
    }

    /** The voice or speed changed: what was made ahead no longer fits. */
    private fun remake() {
        epoch++
        spokenSec = 0.0; spokenWords = 0
        _state.update { it.copy(measuredSecPerWord = 0f) }
        made.clear()
        cacheRoot.listFiles()?.forEach { it.deleteRecursively() }
        if (player != null) player?.seek(cursor)
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /**
     * Saves the paragraph being read as a moment. Just after a sentence starts, the one before is
     * what the listener reacted to, so that one counts.
     */
    fun markMoment(reuse: Boolean = false): Moment? {
        val s = _state.value
        val id = s.readId ?: return null
        val r = reads.get(id) ?: return null
        if (pairs.isEmpty()) return null
        val sentence = (if (s.word < 3 && s.sentence > 0) s.sentence - 1 else s.sentence).coerceIn(0, pairs.size - 1)
        // A note on a passage just marked goes with that moment, rather than making a second one.
        if (reuse) r.moments.lastOrNull { it.sentence == sentence && it.noteId == null }?.let { return it }
        val text = r.blocks.getOrNull(blockOf.getOrElse(sentence) { -1 })?.text ?: pairs[sentence].first
        val m = Moment(
            id = "m" + System.currentTimeMillis().toString(36), sentence = sentence,
            text = text.take(1500), at = System.currentTimeMillis(),
        )
        reads.addMoment(id, m)
        note("moment saved at sentence $sentence")
        return m
    }

    /** Stops listening and frees the models (the page stays saved). */
    fun close() {
        opening = null
        restJob?.cancel(); restJob = null
        player?.stop()
        player = null
        genJob?.cancel(); genJob = null
        scriptJob?.cancel(); scriptJob = null
        director.abort()
        voiceHandle.takeIf { it != 0L }?.let { TtsNative.nativeAbort(it) }
        made.clear()
        lines.clear()
        scriptScope.launch { director.release() }
        _state.update { it.copy(playing = false, waiting = false, readId = null) }
    }

    /** Frees Kokoro too, e.g. before deleting it. */
    fun unloadVoice() {
        close()
        voiceScope.launch {
            val h = voiceHandle
            voiceHandle = 0L
            if (h != 0L) TtsNative.nativeFree(h)
        }
    }

    // ---------------- asking about what's heard ----------------

    /** Roughly the last [count] sentences heard, ending with the one being heard now. */
    fun recentText(count: Int = 8): String {
        val s = _state.value
        if (s.sentences.isEmpty()) return ""
        val end = s.sentence.coerceIn(0, s.sentences.size - 1)
        return s.sentences.subList(maxOf(0, end - count + 1), end + 1).joinToString(" ")
    }

    /** The first sentence of paragraph [block] of the open piece, to jump to it. */
    fun sentenceOfBlock(block: Int): Int? = blockOf.indexOfFirst { it >= block }.takeIf { it >= 0 }

    /** The summary model is on the phone, so questions can be answered. */
    val canAnswer: Boolean get() = models.selected(ModelKind.LLM) != null

    /**
     * Runs [block] with the summary model loaded, on the thread that owns it. The script step waits
     * meanwhile and finds the model still loaded afterwards. Null when there's no summary model.
     */
    suspend fun <T> withAnswerModel(block: (LlamaEngine) -> T): T? {
        val llm = models.selected(ModelKind.LLM) ?: return null
        askHold = true
        try {
            return withContext(scriptThread) {
                // Same settings as the script step, so neither has to load the model again.
                val shared = maxOf(2, settings.current.threads / 2)
                director.load(models.file(llm).absolutePath, 4096, shared)
                // The voice waits while a question is answered, so the answer can have all the cores.
                director.setThreads(maxOf(shared, settings.current.threads))
                try {
                    block(director)
                } finally {
                    director.setThreads(shared)
                }
            }
        } finally {
            askHold = false
        }
    }

    /** Stops an answer being written. */
    fun stopAnswer() = director.abort()

    /** Waits (up to [timeoutMs]) for Kokoro to be loaded, loading it if it's on the phone. False if it can't be. */
    suspend fun voiceReady(timeoutMs: Long = 30_000): Boolean {
        if (voiceHandle != 0L) return true
        if (kokoro?.let { it.id in models.installed.value } != true) return false
        loadVoice()
        val until = System.currentTimeMillis() + timeoutMs
        while (voiceHandle == 0L && System.currentTimeMillis() < until) {
            if (_state.value.error != null && !_state.value.loadingVoice) return false
            delay(100)
        }
        return voiceHandle != 0L
    }

    /**
     * Speaks each sentence that arrives on [text] with [voice], one after the other, while the piece
     * stays paused. Making a sentence's audio overlaps with playing the one before. [onSpeaking] tells
     * which sentence (counted from 0) is being heard. Returns when the last one has been heard, or
     * when cancelled.
     */
    suspend fun speakAside(text: ReceiveChannel<String>, voice: String, onSpeaking: (Int) -> Unit) = coroutineScope {
        if (!voiceReady()) throw IllegalStateException("The reading voice isn't ready")
        asideBusy = true
        val speed = _state.value.speed
        val pcm = Channel<FloatArray>(capacity = 3)
        try {
            launch(voiceThread) {
                try {
                    for (sentence in text) {
                        val spoken = Speakable.speak(sentence).trim()
                        if (spoken.isEmpty()) continue
                        val out = TtsNative.nativeGenerate(
                            voiceHandle, spoken.toByteArray(Charsets.UTF_8), voice, "", speed, 1234, 0,
                            object : TtsListener { override fun onFrames(frames: Int) {} },
                        )
                        if (out == null) {
                            note("answer sentence failed: ${TtsNative.nativeLastError(voiceHandle)}")
                            continue
                        }
                        pcm.send(out)
                    }
                } finally {
                    pcm.close()
                }
            }
            withContext(Dispatchers.IO) {
                val rate = sampleRate
                val track = speechTrack(rate)
                var written = 0L
                try {
                    track.play()
                    var i = 0
                    for (p in pcm) {
                        val startFrame = written
                        // Report the sentence once its first sound is actually heard.
                        var reported = false
                        var off = 0
                        val gap = FloatArray(rate / 4)
                        val all = p + gap
                        while (off < all.size && isActive) {
                            val n = minOf(all.size - off, rate / 20)
                            val w = track.write(all, off, n, AudioTrack.WRITE_BLOCKING)
                            if (w < 0) throw IllegalStateException("AudioTrack write failed: $w")
                            off += w; written += w
                            if (!reported && (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) >= startFrame) {
                                onSpeaking(i); reported = true
                            }
                        }
                        if (!reported) onSpeaking(i)
                        i++
                    }
                    // Let the last sentence finish playing.
                    while (isActive && (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < written) delay(30)
                } finally {
                    runCatching { track.pause() }; runCatching { track.flush() }; runCatching { track.release() }
                }
            }
        } finally {
            asideBusy = false
        }
    }

    // ---------------- making audio ----------------

    private fun startMaking() {
        if (genJob?.isActive != true) genJob = voiceScope.launch { makeLoop() }
        if (scriptJob?.isActive != true) scriptJob = scriptScope.launch { scriptLoop() }
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.makeLoop() {
        while (voiceHandle == 0L && isActive) delay(100)
        val dir = File(cacheRoot, _state.value.readId ?: "x").apply { mkdirs() }
        while (isActive) {
            // Making the piece's voice ahead waits while a question is answered or its answer spoken,
            // so the answer gets the phone's full power.
            if (asideBusy || askHold) { delay(60); continue }
            val cur = cursor
            val i = (cur until minOf(pairs.size, cur + AHEAD)).firstOrNull { !made.containsKey(it) }
            _state.update { it.copy(ahead = (cur until pairs.size).takeWhile { made.containsKey(it) }.count()) }
            if (i == null) { delay(120); continue }
            var line = lines[i]
            if (line == null) {
                // Wait for the script a moment, unless the listener is about to reach this sentence.
                if (_state.value.scriptOn && i - cur > URGENT) { delay(80); continue }
                line = VoiceScript.line(pairs[i])
            }
            val e = epoch
            val t0 = System.currentTimeMillis()
            val s = _state.value
            val voice = if (line.tone != VoiceScript.Tone.NEUTRAL) VoiceScript.kokoroVoice(s.voice, line.tone, s.voices) else s.voice
            val text = VoiceScript.spoken(line)
            val pcm = TtsNative.nativeGenerate(
                voiceHandle, text.toByteArray(Charsets.UTF_8), voice, "", VoiceScript.speed(line, s.speed), 1234, 0,
                object : TtsListener { override fun onFrames(frames: Int) {} },
            )
            if (!isActive) break
            if (pcm == null) {
                val why = TtsNative.nativeLastError(voiceHandle).ifBlank { "unknown error" }
                note("sentence $i failed: $why")
                // Leave a short silence so reading goes on past a sentence the voice can't say.
                if (e == epoch) made[i] = write(dir, e, i, FloatArray(sampleRate / 4), sampleRate / 4)
                continue
            }
            if (e != epoch) continue // voice or speed changed while making it
            val gap = sampleRate * line.pause.ms / 1000
            made[i] = write(dir, e, i, pcm, gap)
            spokenSec += pcm.size.toDouble() / sampleRate
            spokenWords += ListenState.splitWords(pairs[i].first).size
            if (spokenWords >= 8) _state.update { it.copy(measuredSecPerWord = (spokenSec / spokenWords).toFloat()) }
            if (i < cur + 3) note("sentence $i: ${pcm.size * 1000L / sampleRate} ms of speech in ${System.currentTimeMillis() - t0} ms${if (lines.containsKey(i)) " (scripted)" else ""}")
        }
    }

    private fun write(dir: File, e: Int, i: Int, pcm: FloatArray, gap: Int): Made {
        // A voice or speed change clears the cache while a sentence is being made: make the folder again.
        dir.mkdirs()
        val f = File(dir, "${e}_$i.f32")
        val total = pcm.size + gap
        val bb = ByteBuffer.allocate(total * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asFloatBuffer().put(pcm)
        f.writeBytes(bb.array())
        val win = sampleRate / 50 // 20 ms
        val levels = FloatArray((total + win - 1) / win) { w ->
            val from = w * win
            if (from >= pcm.size) 0f else {
                val to = minOf(pcm.size, from + win)
                var sum = 0.0
                for (k in from until to) sum += pcm[k] * pcm[k]
                Math.sqrt(sum / (to - from)).toFloat()
            }
        }
        val peak = levels.maxOrNull()?.takeIf { it > 0f } ?: 1f
        for (k in levels.indices) levels[k] = (levels[k] / peak).coerceIn(0f, 1f)
        return Made(f, pcm.size, total, levels)
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.scriptLoop() {
        val llm = models.selected(ModelKind.LLM)
        if (llm == null) {
            _state.update { it.copy(scriptOn = false, scriptNote = "Reading without the script step: no summary model is on the phone.") }
            return
        }
        _state.update { it.copy(scriptOn = true, scriptNote = null) }
        try {
            note("script step: loading ${llm.id}")
            director.load(models.file(llm).absolutePath, 4096, maxOf(2, settings.current.threads / 2))
            note("script step: loaded")
            var first = true
            while (isActive) {
                if (askHold) { delay(150); continue }
                val cur = cursor
                val start = (cur until pairs.size).firstOrNull { !lines.containsKey(it) && !made.containsKey(it) }
                if (start == null || start - cur > SCRIPT_AHEAD) { delay(300); continue }
                val size = if (first) 4 else 10
                val idx = (start until minOf(pairs.size, start + size)).takeWhile { !lines.containsKey(it) }
                val t0 = System.currentTimeMillis()
                val marked = VoiceScript.mark(director, pairs, idx) ?: break
                note("script step: marked ${idx.size} sentences in ${System.currentTimeMillis() - t0} ms")
                lines.putAll(marked)
                _state.update { it.copy(marked = lines.size) }
                first = false
            }
        } catch (t: Throwable) {
            note("script step stopped: $t")
            _state.update { it.copy(scriptOn = false, scriptNote = "The script step stopped (${t.message ?: t.javaClass.simpleName}); reading plainly.") }
        } finally {
            director.release()
        }
    }

    // ---------------- playback ----------------

    private fun onHeard(sentence: Int, offset: Int, waiting: Boolean, ended: Boolean) {
        val m = made[sentence]
        val words = ListenState.splitWords(pairs.getOrNull(sentence)?.first ?: "")
        var word = 0
        var level = 0f
        if (m != null && words.isNotEmpty()) {
            level = m.levels.getOrElse(offset / (sampleRate / 50)) { 0f }
            val frac = (offset.toFloat() / m.speech.coerceAtLeast(1)).coerceIn(0f, 1f)
            val weights = words.map { it.count(Char::isLetterOrDigit) + 2 }
            val target = frac * weights.sum()
            var acc = 0
            word = words.lastIndex
            for ((k, w) in weights.withIndex()) { acc += w; if (acc >= target) { word = k; break } }
        }
        val before = _state.value
        if (sentence != before.sentence) {
            cursor = sentence
            before.readId?.let { reads.setPosition(it, sentence, pairs.size) }
            // Audio already heard can go.
            made.keys.filter { it < sentence - 1 }.forEach { k -> made.remove(k)?.file?.delete() }
        }
        if (ended) {
            player?.paused = true
            restLater()
            before.readId?.let { reads.setPosition(it, 0, pairs.size) }
        }
        _state.update {
            it.copy(sentence = sentence, word = word, level = level, waiting = waiting && it.playing,
                playing = it.playing && !ended, finished = ended || it.finished && sentence == it.sentence)
        }
    }

    /**
     * Plays the made sentences in order from its own thread, which owns the AudioTrack (only it
     * writes, pauses and releases it). It reports which sentence and sample is being heard.
     */
    private inner class SentencePlayer {
        @Volatile var paused = true
        @Volatile private var stopped = false
        @Volatile private var seekTo: Int? = null
        @Volatile var heardOffset = 0
        private lateinit var thread: Thread

        private inner class Seg(val frame: Long, val sentence: Int)

        fun start(from: Int) {
            seekTo = from
            thread = Thread({ run() }, "listen-player").apply { start() }
        }

        fun seek(sentence: Int) { seekTo = sentence }

        fun stop() {
            stopped = true
            if (::thread.isInitialized) thread.interrupt()
        }

        private fun newTrack(rate: Int): AudioTrack = speechTrack(rate)

        private fun run() {
            var track: AudioTrack? = null
            var written = 0L
            val segs = ArrayList<Seg>()
            var wSentence = 0
            var wOffset = 0
            var buf: FloatArray? = null
            var bufFor = -1 to -1 // sentence, epoch
            var lastSentence = -1
            try {
                while (!stopped) {
                    seekTo?.let { s ->
                        seekTo = null
                        track?.let { t -> runCatching { t.pause() }; runCatching { t.flush() }; runCatching { t.release() } }
                        track = null
                        written = 0; segs.clear(); wSentence = s; wOffset = 0; buf = null
                        heardOffset = 0
                        onHeard(s, 0, waiting = false, ended = false)
                    }
                    val t = track ?: newTrack(sampleRate).also { track = it }
                    if (paused) {
                        if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                        Thread.sleep(30)
                        continue
                    }
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()

                    // What's being heard now.
                    val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val seg = segs.lastOrNull { it.frame <= head }
                    val starving = head >= written
                    if (seg != null) {
                        heardOffset = (head - seg.frame).toInt()
                        val ended = wSentence >= pairs.size && starving
                        onHeard(seg.sentence, heardOffset, waiting = false, ended = ended)
                        if (ended) continue
                        if (seg.sentence != lastSentence) {
                            lastSentence = seg.sentence
                            segs.removeAll { it.frame < seg.frame }
                        }
                    }

                    if (wSentence >= pairs.size) { Thread.sleep(30); continue }
                    val m = made[wSentence]
                    if (m == null) {
                        if (starving) onHeard(seg?.sentence ?: wSentence, heardOffset, waiting = true, ended = false)
                        Thread.sleep(30)
                        continue
                    }
                    if (bufFor != wSentence to epoch || buf == null) {
                        val bytes = runCatching { m.file.readBytes() }.getOrNull()
                        if (bytes == null) { made.remove(wSentence); continue }
                        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                        buf = FloatArray(fb.remaining()).also { fb.get(it) }
                        bufFor = wSentence to epoch
                    }
                    val b = buf!!
                    if (wOffset == 0) segs += Seg(written, wSentence)
                    val n = minOf(b.size - wOffset, sampleRate / 20)
                    val w = if (n > 0) t.write(b, wOffset, n, AudioTrack.WRITE_BLOCKING) else 0
                    if (w < 0) throw IllegalStateException("AudioTrack write failed: $w")
                    written += w
                    wOffset += w
                    if (wOffset >= b.size) { wSentence++; wOffset = 0; buf = null }
                }
            } catch (_: InterruptedException) {
            } catch (e: Throwable) {
                note("playback stopped: $e")
                _state.update { it.copy(playing = false, error = "Playback stopped: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                track?.let { t -> runCatching { t.pause() }; runCatching { t.flush() }; runCatching { t.release() } }
            }
        }
    }

    private fun note(text: String) {
        android.util.Log.i("VoiceNotesListen", text)
        CrashReporter.crumb("listen: $text")
    }

    companion object {
        const val KOKORO_ID = "kokoro-82m"
        /** Sentences made ahead of the listener. */
        private const val AHEAD = 24
        private const val REST_AFTER_MS = 60_000L
        /** A sentence this close to the listener is read plainly if the script hasn't reached it. */
        private const val URGENT = 2
        /** How far the script step runs ahead of the listener. */
        private const val SCRIPT_AHEAD = 60
        private const val PREF_VOICE = "listen_voice"
        private const val PREF_SPEED = "listen_speed"
    }
}

/** A track that plays mono float speech at [rate], as media (so it follows the media volume and earbuds). */
internal fun speechTrack(rate: Int): AudioTrack {
    val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
    return AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        )
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setBufferSizeInBytes(maxOf(min, rate * 4 / 4))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
}
