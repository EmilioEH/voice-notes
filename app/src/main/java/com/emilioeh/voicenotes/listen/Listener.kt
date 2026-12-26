package com.emilioeh.voicenotes.listen

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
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
    /** Why Kokoro's download stopped, when it did. */
    val downloadFailed: String? = null,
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

    /**
     * A sentence's sound. It can be played while it's still being made: [ready] samples of [live] are
     * there so far. Once [complete], it's kept in [file] and [ready] counts the pause after it too.
     */
    private class Made(@Volatile var speech: Int, @Volatile var live: FloatArray?) {
        @Volatile var ready = 0
        @Volatile var complete = false
        @Volatile var file: File? = null
        /** Loudness of every 20 ms, 0 to 1. */
        @Volatile var levels = FloatArray(0)
        /** Quiet samples before the first word, passed over when someone is waiting for it. */
        @Volatile var quietStart = 0
        /** Seconds of speech made in a second, going by its own windows after the first; 0 until there are two. */
        @Volatile var rate = 0f
    }

    @Volatile private var voiceHandle = 0L
    private var sampleRate = 24_000
    private var pairs: List<Pair<String, Boolean>> = emptyList()
    /** The page's paragraph each sentence comes from. */
    private var blockOf = IntArray(0)
    private val made = ConcurrentHashMap<Int, Made>()
    private val lines = ConcurrentHashMap<Int, VoiceScript.Line>()
    @Volatile private var epoch = 0
    @Volatile private var cursor = 0
    /** The sentence whose sound is being made, or -1. */
    @Volatile private var making = -1
    /** The summary model is marking sentences now. */
    @Volatile private var marking = false
    /** Seconds of speech the voice makes in a second on this phone, measured as it goes: whole sentences, and bit by bit. */
    @Volatile private var pace = 0f
    @Volatile private var bitPace = 0f
    /** When the listener asked for sound (a press of play, a skip), until it's heard; for the log. */
    @Volatile private var asked: Asked? = null
    private class Asked(val what: String, val at: Long)
    private var openedAt = 0L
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

    init {
        // The voice can be downloaded or deleted from settings too, while a piece is open.
        restScope.launch {
            combine(models.installed, models.downloads) { there, loads -> there to loads }.collect { followVoice() }
        }
    }

    /** Brings the open piece in line with Kokoro being on the phone, on its way or gone. */
    private fun followVoice() {
        val there = KOKORO_ID in models.installed.value
        val p = models.downloads.value[KOKORO_ID].takeIf { !there }
        val open = _state.value.readId != null
        val came = there && open && _state.value.needsVoice
        if (!there && open && _state.value.playing) pause()
        _state.update {
            it.copy(
                needsVoice = if (it.readId != null) !there else it.needsVoice,
                downloading = if (p != null && p.failed == null) p.fraction ?: 0f else null,
                downloadFailed = p?.failed,
            )
        }
        if (came) loadVoice()
    }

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
        asked = Asked("opening", t0)
        val installed = kokoro?.let { it.id in models.installed.value } == true
        // The voice loads while the text is prepared.
        if (installed) loadVoice()
        val ps = withContext(Dispatchers.Default) {
            cacheRoot.deleteRecursively()
            prepare(r.blocks)
        }.let { (sentences, from) -> if (opening == readId) blockOf = from; sentences }
        if (opening != readId) return
        opening = null
        note("prepared ${r.blocks.size} blocks into ${ps.size} sentences in ${System.currentTimeMillis() - t0} ms")
        pairs = ps
        spokenSec = 0.0; spokenWords = 0
        cursor = r.position.coerceIn(0, maxOf(0, ps.size - 1))
        val there = KOKORO_ID in models.installed.value // it may have come while the text was prepared
        _state.value = ListenState(
            readId = r.id, title = r.title, sentences = ps.map { it.first }, sentence = cursor,
            paragraphs = blockOf.toList(), headings = blockOf.map { r.blocks.getOrNull(it)?.heading == true },
            pages = if (r.blocks.any { it.page > 0 }) blockOf.map { r.blocks.getOrNull(it)?.page ?: 0 } else emptyList(),
            needsVoice = !there, voice = prefs.getString(PREF_VOICE, ListenState.DEFAULT_VOICE) ?: ListenState.DEFAULT_VOICE,
            speed = prefs.getFloat(PREF_SPEED, 1f), voices = loadedVoices,
            loadingVoice = there && voiceHandle == 0L,
        )
        openedAt = System.currentTimeMillis()
        reads.setPosition(r.id, cursor, ps.size)
        if (there) loadVoice()
        followVoice() // shows a download that's already going
    }

    /** The sentences to say and the block each comes from. A book is prepared in parts, side by side. */
    private suspend fun prepare(blocks: List<Block>): Pair<List<Pair<String, Boolean>>, IntArray> = coroutineScope {
        val parts = blocks.withIndex().chunked(200).map { part ->
            async {
                part.map { (bi, b) ->
                    val spoken = Speakable.speak(b.text)
                    bi to when {
                        spoken.isBlank() -> emptyList()
                        b.heading -> listOf((spoken.trimEnd('.', ':') + ".") to true)
                        else -> VoiceScript.sentences(spoken)
                    }
                }
            }
        }.awaitAll().flatten()
        parts.flatMap { it.second } to parts.flatMap { (bi, ss) -> List(ss.size) { bi } }.toIntArray()
    }

    /** Downloads Kokoro (about 270 MB) inside the app. */
    fun downloadVoice() {
        val m = kokoro ?: return
        models.clearFailure(m)
        models.download(m)?.let { err -> _state.update { it.copy(downloadFailed = err) } }
    }

    private fun loadVoice() {
        if (voiceHandle != 0L) return
        val m = kokoro ?: return
        _state.update { it.copy(loadingVoice = true, error = null) }
        voiceScope.launch {
            // Asked for twice, as when a piece opens and plays at once: the first one did it.
            if (voiceHandle != 0L) {
                _state.update { it.copy(loadingVoice = false, voices = loadedVoices) }
                return@launch
            }
            val t0 = System.currentTimeMillis()
            val dir = models.dir(m)
            note("loading Kokoro from $dir")
            val (h, why) = try {
                val h = TtsNative.nativeLoad(models.file(m).absolutePath, File(dir, m.extraFiles.first()).absolutePath, 2048, settings.current.threads)
                h to if (h == 0L) TtsNative.nativeLoadError().ifBlank { "unknown error" } else ""
            } catch (t: LinkageError) { // the engine itself isn't there
                0L to (t.message ?: t.javaClass.simpleName)
            }
            if (h == 0L) {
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
            note("Kokoro loaded in ${System.currentTimeMillis() - t0} ms, ${voices.size} voices, $sampleRate Hz")
        }
    }

    // ---------------- controls ----------------

    fun play() {
        val s = _state.value
        if (s.readId == null || s.sentences.isEmpty()) return
        if (s.needsVoice) return
        if (s.finished) seek(0)
        restJob?.cancel(); restJob = null
        val now = System.currentTimeMillis()
        if (!s.playing && (asked == null || now - openedAt > 1_500)) asked = Asked("play", now)
        if (voiceHandle == 0L) loadVoice()
        _state.update { it.copy(playing = true, finished = false, error = null) }
        startMaking()
        val p = player ?: SentencePlayer().also { player = it; it.start(cursor) }
        p.paused = false
        ListenService.start(context)
    }

    fun pause() {
        player?.paused = true
        asked = null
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
        if (_state.value.playing) asked = Asked("skip", System.currentTimeMillis())
        player?.seek(cursor)
        // Work for the old place stops, so the new one starts right away.
        if (!made.containsKey(cursor)) {
            if (making >= 0 && making != cursor) voiceHandle.takeIf { it != 0L }?.let { TtsNative.nativeAbort(it) }
            if (marking) director.abort()
        }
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
        asked = null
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
                            voiceHandle, spoken.toByteArray(Charsets.UTF_8), voice, "", speed, 1234, 0, 0, 0,
                            object : TtsListener {},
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

    /** Seconds of finished sound from the listener's place on, without a gap. */
    private fun aheadSec(): Float {
        val cur = cursor
        var n = 0L
        for (i in cur until pairs.size) {
            val m = made[i] ?: break
            if (!m.complete) break
            n += m.ready
        }
        // What was already heard of this sentence doesn't count.
        if (made[cur]?.complete == true) n -= player?.heardOffset ?: 0
        return n.coerceAtLeast(0) / sampleRate.toFloat()
    }

    /** Seconds of sound ready before the script step may take part of the phone's power, or be waited for. Tests change it. */
    @Volatile internal var cushionSec = 12f

    /** Enough sound is ready for the script step to use the phone too without the reading running dry. */
    private fun comfortable(): Boolean {
        if (aheadSec() >= cushionSec) return true
        val cur = cursor
        return (cur until minOf(pairs.size, cur + AHEAD)).all { made[it]?.complete == true }
    }

    /** Sentence [i] is still worth making: it's the one waited for, or that one is there already. */
    private fun wanted(i: Int): Boolean {
        val cur = cursor
        return i == cur || (i in cur until cur + AHEAD && made.containsKey(cur))
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.makeLoop() {
        while (voiceHandle == 0L && isActive) delay(20)
        if (pace <= 0f) { pace = prefs.getFloat(PREF_PACE, 1f); bitPace = prefs.getFloat(PREF_BIT_PACE, 0.7f) }
        val dir = File(cacheRoot, _state.value.readId ?: "x").apply { mkdirs() }
        while (isActive) {
            // Making the piece's voice ahead waits while a question is answered or its answer spoken,
            // so the answer gets the phone's full power.
            if (asideBusy || askHold) { delay(60); continue }
            val cur = cursor
            val i = (cur until minOf(pairs.size, cur + AHEAD)).firstOrNull { !made.containsKey(it) }
            _state.update { it.copy(ahead = (cur until pairs.size).takeWhile { made.containsKey(it) }.count()) }
            if (i == null) { delay(60); continue }
            var line = lines[i]
            if (line == null) {
                // Wait for the script a moment, unless the listener is about to run out of sound.
                if (_state.value.scriptOn && i > cur && comfortable()) { delay(80); continue }
                line = VoiceScript.line(pairs[i])
            }
            val e = epoch
            val t0 = System.currentTimeMillis()
            val s = _state.value
            val voice = if (line.tone != VoiceScript.Tone.NEUTRAL) VoiceScript.kokoroVoice(s.voice, line.tone, s.voices) else s.voice
            val text = VoiceScript.spoken(line)
            val sound = Recording(i, e)
            // Someone waits for it, or will before it's done: hand it over bit by bit. With time to spare
            // it's made in one go, which is less work and sounds the most even.
            val takes = ListenState.splitWords(pairs[i].first).size * s.secPerWord / pace.coerceAtLeast(0.1f)
            val soon = i == cur || aheadSec() < takes * 1.3f
            making = i
            val done = if (!wanted(i)) null else TtsNative.nativeGenerate(
                voiceHandle, text.toByteArray(Charsets.UTF_8), voice, "", VoiceScript.speed(line, s.speed), 1234, 0,
                if (soon) FIRST_WINDOW else WHOLE, if (soon) WINDOW else WHOLE, sound,
            )
            making = -1
            if (!isActive) { sound.drop(); break }
            if (e != epoch) { sound.drop(); continue } // voice or speed changed while making it
            if (done == null) {
                sound.drop()
                val why = TtsNative.nativeLastError(voiceHandle)
                if (why.isBlank()) continue // stopped for a skip
                note("sentence $i failed: $why")
                // Leave a short silence so reading goes on past a sentence the voice can't say.
                made[i] = finish(dir, e, i, Made(sampleRate / 4, FloatArray(sampleRate / 4)).apply { ready = speech }, 0)
                continue
            }
            val m = sound.made ?: continue
            finish(dir, e, i, m, sampleRate * line.pause.ms / 1000)
            val took = System.currentTimeMillis() - t0
            spokenSec += m.speech.toDouble() / sampleRate
            spokenWords += ListenState.splitWords(pairs[i].first).size
            if (spokenWords >= 8) _state.update { it.copy(measuredSecPerWord = (spokenSec / spokenWords).toFloat()) }
            if (m.speech > sampleRate) {
                val now = m.speech * 1000f / sampleRate / took.coerceAtLeast(1)
                if (soon) bitPace = bitPace * 0.6f + now * 0.4f else pace = pace * 0.6f + now * 0.4f
                prefs.edit().putFloat(PREF_PACE, pace).putFloat(PREF_BIT_PACE, bitPace).apply()
            }
            if (i < cur + 3) note("sentence $i: ${m.speech * 1000L / sampleRate} ms of speech in $took ms, the first of it after ${sound.firstAfter} ms${if (lines.containsKey(i)) " (scripted)" else ""}")
        }
    }

    /** Takes in a sentence's sound as the voice makes it, so it can be heard before it's whole. */
    private inner class Recording(private val i: Int, private val e: Int) : TtsListener {
        var made: Made? = null
            private set
        var firstAfter = 0L
            private set
        private val t0 = System.currentTimeMillis()
        private var peak = 0f
        private var firstAt = 0L
        private var firstReady = 0

        override fun onAudio(samples: FloatArray, total: Int): Boolean {
            if (e != epoch || !wanted(i)) return false
            val m = made ?: Made(total, FloatArray(maxOf(total, samples.size)))
            val room = maxOf(total, m.ready + samples.size)
            if (m.live!!.size < room) m.live = m.live!!.copyOf(room)
            samples.copyInto(m.live!!, m.ready)
            val ready = m.ready + samples.size
            m.speech = maxOf(total, ready)
            // Loudness follows the loudest moment so far, from this sentence or the ones before it.
            val win = sampleRate / 50
            val levels = m.levels.copyOf(ready / win)
            for (w in m.levels.size until levels.size) levels[w] = loudness(m.live!!, w * win, (w + 1) * win)
            m.levels = levels
            peak = maxOf(peak, levels.maxOrNull() ?: 0f)
            loudest = maxOf(loudest * 0.98f, peak)
            if (made == null) {
                m.quietStart = quietStart(m.live!!, ready)
                firstAfter = System.currentTimeMillis() - t0
            }
            // The first window also holds the work for the whole sentence, so it tells little about the rest.
            val now = System.currentTimeMillis()
            if (made == null) { firstAt = now; firstReady = ready }
            else m.rate = (ready - firstReady) * 1000f / sampleRate / (now - firstAt).coerceAtLeast(1)
            m.ready = ready
            if (made == null) {
                made = m
                this@Listener.made[i] = m
            }
            return true
        }

        /** Stopped halfway: what's there is forgotten, and it's made again when it's needed. */
        fun drop() { made?.let { this@Listener.made.remove(i, it) } }
    }

    /** The loudest 20 ms lately, so a sentence that's still being made shows a steady level. */
    @Volatile private var loudest = 0f

    private fun loudness(pcm: FloatArray, from: Int, to: Int): Float {
        var sum = 0.0
        for (k in from until to) sum += pcm[k] * pcm[k]
        return Math.sqrt(sum / (to - from)).toFloat()
    }

    /** Samples of near silence at the start, less a short lead-in so the first sound isn't clipped. */
    private fun quietStart(pcm: FloatArray, n: Int): Int {
        val win = sampleRate / 100
        var w = 0
        while ((w + 1) * win <= n && loudness(pcm, w * win, (w + 1) * win) < 0.004f) w++
        return (w * win - sampleRate / 20).coerceIn(0, sampleRate / 2)
    }

    /** The whole sentence is made: adds the pause after it and keeps it in a file instead of in memory. */
    private fun finish(dir: File, e: Int, i: Int, m: Made, gap: Int): Made {
        val speech = m.ready
        val total = speech + gap
        // A voice or speed change clears the cache while a sentence is being made: make the folder again.
        dir.mkdirs()
        val f = File(dir, "${e}_$i.f32")
        val bb = ByteBuffer.allocate(total * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asFloatBuffer().put(m.live!!, 0, speech)
        f.writeBytes(bb.array())
        m.speech = speech
        m.file = f
        m.ready = total
        m.complete = true
        m.live = null // the player goes on from the file, at the same place
        return m
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.scriptLoop() {
        val llm = models.selected(ModelKind.LLM)
        if (llm == null) {
            _state.update { it.copy(scriptOn = false, scriptNote = "Reading without the script step: no summary model is on the phone.") }
            return
        }
        _state.update { it.copy(scriptOn = true, scriptNote = null) }
        try {
            // The first words come first: loading and running this model beside the voice slows both.
            _state.update { it.copy(scriptOn = false) }
            while (isActive && (askHold || !comfortable())) delay(150)
            if (!isActive) return
            _state.update { it.copy(scriptOn = true) }
            note("script step: loading ${llm.id}")
            director.load(models.file(llm).absolutePath, 4096, maxOf(2, settings.current.threads / 2))
            note("script step: loaded")
            var first = true
            while (isActive) {
                if (askHold || !comfortable()) { delay(150); continue }
                val cur = cursor
                val start = (cur until pairs.size).firstOrNull { !lines.containsKey(it) && !made.containsKey(it) }
                if (start == null || start - cur > SCRIPT_AHEAD) { delay(300); continue }
                val size = if (first) 4 else 10
                val idx = (start until minOf(pairs.size, start + size)).takeWhile { !lines.containsKey(it) }
                val t0 = System.currentTimeMillis()
                marking = true
                val marked = try { VoiceScript.mark(director, pairs, idx) } finally { marking = false }
                if (marked == null) {
                    if (!isActive) break
                    continue // stopped for a skip: it goes on from there once there's sound again
                }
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
            level = (m.levels.getOrElse(offset / (sampleRate / 50)) { 0f } / loudest.coerceAtLeast(0.001f)).coerceIn(0f, 1f)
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
        /** Set after a jump: the quiet before the first word is passed over, since someone is waiting for it. */
        private var fresh = true
        @Volatile var paused = true
        @Volatile private var stopped = false
        @Volatile private var seekTo: Int? = null
        @Volatile var heardOffset = 0
        private lateinit var thread: Thread

        /** From [frame] of the track on, [sentence] is heard, starting [offset] samples into it. */
        private inner class Seg(val frame: Long, val sentence: Int, val offset: Int)

        /** Enough of [m] is there from [at] on to play it to its end while the rest is made. */
        private fun enough(m: Made, at: Int): Boolean {
            if (m.complete) return true
            // How fast this very sentence comes, or the ones before it; a little slower than measured, to be safe.
            val speed = (m.rate.takeIf { it > 0f } ?: bitPace).coerceAtLeast(0.1f) / 1.15f
            val rate = sampleRate.toFloat()
            val left = (m.speech - at) / rate
            val have = (m.ready - at) / rate
            // The next window must arrive before this runs out, and so must all the ones after it.
            return have >= minOf(left, WINDOW * 0.025f / speed) && have >= left - left * speed
        }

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
            // False until enough of a sentence is there to say it without stopping halfway.
            var flowing = false
            try {
                while (!stopped) {
                    seekTo?.let { s ->
                        seekTo = null
                        track?.let { t -> runCatching { t.pause() }; runCatching { t.flush() }; runCatching { t.release() } }
                        track = null
                        written = 0; segs.clear(); wSentence = s; wOffset = 0; buf = null
                        heardOffset = 0; fresh = true; flowing = false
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
                    val m = made[wSentence]
                    if (starving) flowing = false
                    // Nothing to hear until more of the sentence is made.
                    val held = wSentence < pairs.size && starving && (m == null || !enough(m, wOffset))
                    if (seg != null && !(held && head == 0L)) {
                        heardOffset = seg.offset + (head - seg.frame).toInt()
                        val ended = wSentence >= pairs.size && starving
                        onHeard(seg.sentence, heardOffset, waiting = held, ended = ended)
                        if (head > 0) asked?.let { q ->
                            asked = null
                            note("first sound ${System.currentTimeMillis() - q.at} ms after ${q.what}, sentence ${seg.sentence} of ${ListenState.splitWords(pairs[seg.sentence].first).size} words")
                        }
                        if (ended) continue
                        if (seg.sentence != lastSentence) {
                            lastSentence = seg.sentence
                            segs.removeAll { it.frame < seg.frame }
                        }
                    } else if (held) onHeard(wSentence, 0, waiting = true, ended = false)

                    if (wSentence >= pairs.size) { Thread.sleep(30); continue }
                    if (m == null || !flowing && !enough(m, wOffset)) { Thread.sleep(15); continue }
                    flowing = true
                    if (fresh) { fresh = false; wOffset = m.quietStart }
                    val b: FloatArray
                    val end: Int
                    if (m.complete) {
                        if (bufFor != wSentence to epoch || buf == null) {
                            val bytes = runCatching { m.file!!.readBytes() }.getOrNull()
                            if (bytes == null) { made.remove(wSentence, m); continue }
                            val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                            buf = FloatArray(fb.remaining()).also { fb.get(it) }
                            bufFor = wSentence to epoch
                        }
                        b = buf!!
                        end = b.size
                    } else {
                        // Still being made: [ready] first, since the sound before it is there by then.
                        end = m.ready
                        b = m.live ?: continue
                    }
                    if (segs.lastOrNull()?.sentence != wSentence || written == 0L) segs += Seg(written, wSentence, wOffset)
                    val n = minOf(end - wOffset, sampleRate / 20)
                    if (n <= 0 && !m.complete) { Thread.sleep(10); continue }
                    val w = if (n > 0) t.write(b, wOffset, n, AudioTrack.WRITE_BLOCKING) else 0
                    if (w < 0) throw IllegalStateException("AudioTrack write failed: $w")
                    written += w
                    wOffset += w
                    if (m.complete && wOffset >= m.ready) { wSentence++; wOffset = 0; buf = null }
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
        /** Kokoro hands over its sound in windows this long, in frames of 25 ms; the first is short to start soon. */
        private const val FIRST_WINDOW = 40
        private const val WINDOW = 80
        /** Longer than any sentence. */
        private const val WHOLE = 100_000
        /** How far the script step runs ahead of the listener. */
        private const val SCRIPT_AHEAD = 60
        private const val PREF_VOICE = "listen_voice"
        private const val PREF_SPEED = "listen_speed"
        private const val PREF_PACE = "listen_pace"
        private const val PREF_BIT_PACE = "listen_bit_pace"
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
        // Sound starts once a twentieth of a second is in, rather than a full buffer.
        .also { if (Build.VERSION.SDK_INT >= 31) runCatching { it.setStartThresholdInFrames(rate / 20) } }
}
