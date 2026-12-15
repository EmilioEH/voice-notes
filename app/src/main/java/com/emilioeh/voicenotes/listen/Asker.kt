package com.emilioeh.voicenotes.listen

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import androidx.core.content.ContextCompat
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.SherpaEngine
import com.emilioeh.voicenotes.ai.WhisperEngine
import com.emilioeh.voicenotes.audio.EarbudsMic
import com.emilioeh.voicenotes.data.KnowledgeIndex
import com.emilioeh.voicenotes.data.Scope
import com.emilioeh.voicenotes.data.Tier
import com.emilioeh.voicenotes.data.VectorSearch
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.SpeechEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Ask: a question about what's being heard, answered on the phone and spoken back.
 *
 * Tapping Ask pauses the piece and listens for a spoken question (the earbuds' mic when earbuds are
 * in). The selected speech model turns it into text. The answer comes from what was just heard and
 * the knowledge index: this piece first, then its folder, and only when those don't cover it, the
 * other folders. The summary model writes a short answer; each sentence is spoken as soon as it's
 * written. Then the piece carries on by itself. Nothing leaves the phone unless the user taps
 * Ask Gemini.
 */
class Asker(private val app: VoiceNotesApp) {

    enum class Phase { IDLE, LISTENING, HEARING, LOOKING, ANSWERING, DONE }

    data class State(
        val open: Boolean = false,
        val readId: String? = null,
        val title: String = "",
        val phase: Phase = Phase.IDLE,
        val question: String = "",
        /** The answer, sentence by sentence, as it's written. */
        val sentences: List<String> = emptyList(),
        /** The answer sentence being heard now, or -1. */
        val speaking: Int = -1,
        val sources: List<AskPassage> = emptyList(),
        /** A plain line about how the answer was found, e.g. that other folders were searched. */
        val note: String? = null,
        val error: String? = null,
        /** Mic loudness 0..1 while listening. */
        val level: Float = 0f,
        /** The earbuds listening for the question, or null for the phone's own mic. */
        val mic: String? = null,
        /** When listening picks up again by itself (clock millis), or null. */
        val resumeAt: Long? = null,
        val wasPlaying: Boolean = false,
        /** A speech model is on the phone, so questions can be spoken. */
        val canHear: Boolean = true,
        /** A summary model is on the phone, so questions can be answered here. */
        val canAnswer: Boolean = true,
    ) {
        val answer: String get() = sentences.joinToString(" ")
        val busy: Boolean get() = phase == Phase.HEARING || phase == Phase.LOOKING || phase == Phase.ANSWERING
    }

    private val listener get() = app.listener
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t ->
        note("ask failed: $t")
        _state.update { it.copy(phase = Phase.DONE, speaking = -1, error = "Something went wrong answering that (${t.message ?: t.javaClass.simpleName}). Try again, or use Ask Gemini.") }
    })
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var resumeJob: Job? = null
    @Volatile private var stopEar = false
    /** What was just heard when the question was asked (for the prompt and for Gemini). */
    private var recent = ""
    /** The passages found for the last question, including ones that didn't fit the prompt. */
    private var found: List<AskPassage> = emptyList()

    // ---------------------------------------------------------------- what the screen calls

    /** Opens Ask for the piece being listened to: pauses it and listens for the question. */
    fun open(readId: String) {
        val ls = listener.state.value
        if (ls.readId != readId) return
        cancelWork()
        val wasPlaying = ls.playing
        listener.pause()
        val hasModel = app.models.selected(ModelKind.WHISPER) != null
        val micAllowed = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val canHear = hasModel && micAllowed
        _state.value = State(
            open = true, readId = readId, title = ls.title, wasPlaying = wasPlaying,
            canHear = canHear, canAnswer = listener.canAnswer,
            note = when {
                !hasModel -> "Speaking a question needs a speech model (Models, then Speech). You can type it for now."
                !micAllowed -> "Speaking a question needs the microphone, which is turned off for this app. You can type it for now."
                else -> null
            },
        )
        if (canHear) listen()
    }

    /** Listens for a spoken question (again). */
    fun listen() {
        if (!_state.value.open || !_state.value.canHear) return
        cancelWork()
        _state.update { it.copy(phase = Phase.LISTENING, error = null, note = null, level = 0f, question = "", sentences = emptyList(), speaking = -1, sources = emptyList(), resumeAt = null) }
        job = scope.launch { hear() }
    }

    /** The question is finished: stop listening now instead of waiting for quiet. */
    fun doneSpeaking() { stopEar = true }

    /** Stops listening so the question can be typed. */
    fun typeInstead() {
        cancelWork()
        _state.update { it.copy(phase = Phase.IDLE, level = 0f, error = null, resumeAt = null) }
    }

    /** Answers a typed question. */
    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || !_state.value.open) return
        cancelWork()
        job = scope.launch { answer(q) }
    }

    /** The user is looking at the answer: don't go back to listening by itself. */
    fun holdResume() {
        resumeJob?.cancel(); resumeJob = null
        _state.update { it.copy(resumeAt = null) }
    }

    /** Closes Ask and goes back to listening. */
    fun keepListening() = close(resume = true)

    /** Closes Ask; listening carries on only when [resume]. */
    fun close(resume: Boolean = false) {
        cancelWork()
        val was = _state.value
        _state.value = State()
        if (resume && was.readId != null && listener.state.value.readId == was.readId) listener.play()
    }

    /**
     * Hands the question, what was just heard and the passages found to the Gemini app. Gemini gets
     * the text as if shared to it; the text is also copied, in case Gemini opens without it.
     * Returns a line to show, or null.
     */
    fun askGemini(ctx: Context): String? {
        holdResume()
        val s = _state.value
        if (s.question.isBlank()) return "Ask your question first."
        val text = AskPrompt.forGemini(s.question, s.title, recent, found.take(5))
        runCatching {
            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Question for Gemini", text))
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            setPackage(GEMINI)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            ctx.startActivity(send)
            "Sent to Gemini. It's also copied, in case Gemini opens empty: just paste."
        } catch (_: ActivityNotFoundException) {
            // No Gemini app: let the user pick where it goes.
            runCatching {
                ctx.startActivity(Intent.createChooser(send.setPackage(null), "Ask with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "The Gemini app isn't on this phone, so pick another app. Your question is copied too."
        }
    }

    // ---------------------------------------------------------------- listening

    private suspend fun hear() {
        val pcm = try {
            withContext(Dispatchers.IO) { record() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            note("mic failed: $t")
            _state.update { it.copy(phase = Phase.IDLE, level = 0f, error = "The microphone couldn't start. You can type your question instead.") }
            return
        }
        if (pcm == null) {
            _state.update { it.copy(phase = Phase.IDLE, level = 0f, error = "I didn't hear a question. Tap the mic to try again, or type it.") }
            return
        }
        _state.update { it.copy(phase = Phase.HEARING, level = 0f) }
        val text = try {
            withContext(Dispatchers.Default) { transcribe(pcm) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            note("question transcription failed: $t")
            _state.update { it.copy(phase = Phase.IDLE, error = "I couldn't make out the question (${t.message ?: "speech model error"}). Try again or type it.") }
            return
        }
        if (text.isBlank()) {
            _state.update { it.copy(phase = Phase.IDLE, error = "I couldn't make out the question. Try again, or type it.") }
            return
        }
        answer(text)
    }

    /** Records until the question is over. Null when nothing was said. 16 kHz mono floats. */
    @SuppressLint("MissingPermission") // the app asks for the mic before anything can be listened to
    private suspend fun record(): FloatArray? {
        stopEar = false
        val am = app.getSystemService(AudioManager::class.java)
        val buds = EarbudsMic.connect(am)
        try {
            // A short tone says "go ahead", which matters with the phone in a pocket or a car mount.
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 35)
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                delay(180)
                tone.release()
            }
            val rate = RATE
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val source = if (buds != null) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val rec = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5 * 2))
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "mic not ready" }
            if (buds != null) rec.setPreferredDevice(buds)
            _state.update { it.copy(mic = buds?.let { b -> EarbudsMic.label(b) }) }
            val frame = rate / 50 // 20 ms
            val shorts = ShortArray(frame)
            val out = FloatArray(rate * 31)
            var n = 0
            val end = SpeechEnd()
            var result = SpeechEnd.Result.GOING
            rec.startRecording()
            try {
                while (result == SpeechEnd.Result.GOING && n + frame <= out.size) {
                    kotlinx.coroutines.yield()
                    val got = rec.read(shorts, 0, frame)
                    if (got <= 0) { delay(10); continue }
                    var sum = 0.0
                    for (k in 0 until got) {
                        val v = shorts[k] / 32768f
                        out[n + k] = v
                        sum += v * v
                    }
                    n += got
                    val level = sqrt(sum / got).toFloat()
                    _state.update { it.copy(level = (level * 8f).coerceIn(0f, 1f)) }
                    result = end.feed(level)
                    if (stopEar) result = if (end.heardSpeech || n > rate) SpeechEnd.Result.ENDED else SpeechEnd.Result.NOTHING_HEARD
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
            if (result == SpeechEnd.Result.NOTHING_HEARD) return null
            return out.copyOf(n)
        } finally {
            EarbudsMic.release(am)
        }
    }

    // ---------------------------------------------------------------- question to text

    private val speechLock = Mutex()
    private var sherpa: SherpaEngine? = null
    private var whisper: WhisperEngine? = null
    private var idleRelease: Job? = null

    private suspend fun transcribe(pcm: FloatArray): String = speechLock.withLock {
        idleRelease?.cancel()
        val model = app.models.selected(ModelKind.WHISPER) ?: throw IllegalStateException("no speech model")
        val threads = app.settings.current.threads
        val f = File(app.cacheDir, "ask-question.f32")
        val bb = ByteBuffer.allocate(pcm.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asFloatBuffer().put(pcm)
        f.writeBytes(bb.array())
        val t0 = System.currentTimeMillis()
        val segs = when (model.engine) {
            SpeechEngine.SHERPA_NEMO -> {
                val e = sherpa ?: SherpaEngine().also { sherpa = it }
                val files = model.allFiles
                e.load(app.models.dir(model), files[0], files[1], files[2], files[3], threads)
                e.transcribe(f.absolutePath, {}, {})
            }
            SpeechEngine.WHISPER_CPP -> {
                val e = whisper ?: WhisperEngine().also { whisper = it }
                e.load(app.models.file(model).absolutePath)
                e.transcribe(f.absolutePath, "en", threads, 1, {}, {})?.first
            }
        }
        f.delete()
        note("question heard in ${System.currentTimeMillis() - t0} ms")
        // Keep the speech model for a follow-up question, then let its memory go.
        idleRelease = scope.launch {
            delay(SPEECH_IDLE_MS)
            withContext(Dispatchers.Default) { speechLock.withLock { sherpa?.release(); sherpa = null; whisper?.release(); whisper = null } }
        }
        segs.orEmpty().joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()
    }

    // ---------------------------------------------------------------- answering

    private suspend fun answer(question: String) {
        val readId = _state.value.readId ?: return
        _state.update { it.copy(phase = Phase.LOOKING, question = question, error = null, note = null, sentences = emptyList(), speaking = -1, sources = emptyList(), resumeAt = null) }
        recent = listener.recentText(RECENT_SENTENCES)
        val passages = try {
            findPassages(question, readId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            note("search failed: $t")
            emptyList()
        }
        found = passages
        _state.update { it.copy(sources = passages.take(MAX_SOURCES)) }

        if (!listener.canAnswer) {
            _state.update {
                it.copy(phase = Phase.DONE, error = "Answering here needs a summary model (Models, then Summary). You can still use Ask Gemini.")
            }
            return
        }

        _state.update { it.copy(phase = Phase.ANSWERING) }
        val title = _state.value.title
        val voices = listener.state.value.voices
        val voice = AskPrompt.answerVoice(listener.state.value.voice, voices)
        val toSay = Channel<String>(Channel.UNLIMITED)
        var spoke = true
        val t0 = System.currentTimeMillis()
        val written = try { coroutineScope {
            val speaker = launch {
                try {
                    listener.speakAside(toSay, voice) { i -> _state.update { it.copy(speaking = i) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    note("answer not spoken: $t")
                    spoke = false
                }
            }
            val stream = SentenceStream()
            fun add(list: List<String>) {
                for (s in list) {
                    toSay.trySend(s)
                    _state.update { it.copy(sentences = it.sentences + s) }
                }
            }
            val out = try {
                listener.withAnswerModel { llm ->
                    val (prompt, kept) = AskPrompt.build(question, title, recent, passages, llm::countTokens)
                    _state.update { st -> st.copy(sources = (kept + passages).distinct().take(MAX_SOURCES)) }
                    llm.generate(AskPrompt.system, prompt, MAX_ANSWER_TOKENS, 0.2f, { _, _ -> }, { add(stream.feed(it)) })
                }
            } finally {
                add(stream.finish())
                toSay.close()
            }
            speaker.join()
            out
        } } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive() // stopped on purpose: nothing to say
            note("answer failed: $t")
            _state.update { it.copy(phase = Phase.DONE, speaking = -1, error = "The summary model couldn't answer (${t.message ?: "error"}). Try again, or use Ask Gemini.") }
            return
        }
        note("answered in ${System.currentTimeMillis() - t0} ms (${_state.value.sentences.size} sentences, spoken=$spoke)")
        if (written == null && _state.value.sentences.isEmpty()) {
            _state.update { it.copy(phase = Phase.DONE, error = "No answer came back. Try asking again, or use Ask Gemini.") }
            return
        }
        _state.update {
            it.copy(
                phase = Phase.DONE, speaking = -1,
                note = it.note ?: if (!spoke) "The reading voice isn't ready, so the answer is only shown." else null,
            )
        }
        if (_state.value.wasPlaying) {
            val at = System.currentTimeMillis() + RESUME_MS
            _state.update { it.copy(resumeAt = at) }
            resumeJob = scope.launch {
                delay(RESUME_MS)
                if (_state.value.resumeAt == at) close(resume = true)
            }
        }
    }

    /** What the answer may use: this piece first, then its folder, then (only if needed) everything else. */
    private suspend fun findPassages(question: String, readId: String): List<AskPassage> = withContext(Dispatchers.Default) {
        val rd = app.reads.get(readId) ?: return@withContext emptyList()
        val key = "read:$readId"
        val k = app.knowledge
        val out = ArrayList<AskPassage>()
        var indexed = false
        if (k.modelReady) {
            indexed = k.isIndexed(key)
            if (!indexed && rd.words <= INDEX_NOW_WORDS) {
                _state.update { it.copy(note = "Adding this piece to your search first. That only happens once.") }
                k.indexPending(which = { it.key == key })
                indexed = k.isIndexed(key)
                _state.update { it.copy(note = null) }
            }
            val near = k.scopeFor(key, rd.folderId, onlyInScope = true)
            var hits = k.search(question, near, limit = 8, minScore = MIN_SCORE)
            if (hits.none { it.hit.score >= VectorSearch.RELEVANT }) {
                val wide = k.search(question, Scope(key, near.folderIds), limit = 6, minScore = VectorSearch.RELEVANT)
                    .filter { it.hit.tier == Tier.ELSEWHERE }
                if (wide.isNotEmpty()) {
                    _state.update { it.copy(note = "This piece and its folder didn't seem to cover it, so I looked in your other folders too.") }
                    hits = hits + wide
                }
            }
            out += hits.map { toPassage(it) }
        }
        if (!indexed) {
            // Not in the index (yet): look for the question's words in the piece itself.
            val blocks = rd.blocks.map { it.text }
            val words = AskPrompt.keywordBlocks(blocks, question)
            out.addAll(0, words.map { b -> AskPassage(blocks[b], rd.title, AskPrompt.THIS_PIECE, block = b, readId = readId) })
        }
        out.distinctBy { it.text.trim() }
    }

    private fun toPassage(f: KnowledgeIndex.Found): AskPassage {
        val c = f.hit.chunk
        val where = when (f.hit.tier) {
            Tier.THIS_PIECE -> AskPrompt.THIS_PIECE
            else -> f.folderName ?: AskPrompt.ELSEWHERE
        }
        return AskPassage(
            text = c.text, title = f.title, where = where, score = f.hit.score,
            block = if (f.hit.tier == Tier.THIS_PIECE) c.block else -1,
            recordingId = f.recordingId, readId = f.readId, startMs = c.startMs, section = c.section,
        )
    }

    private fun cancelWork() {
        stopEar = true
        resumeJob?.cancel(); resumeJob = null
        if (job?.isActive == true) listener.stopAnswer()
        job?.cancel(); job = null
    }

    private fun note(text: String) {
        android.util.Log.i("VoiceNotesAsk", text)
        CrashReporter.crumb("ask: $text")
    }

    companion object {
        const val GEMINI = "com.google.android.apps.bard"
        private const val RATE = 16_000
        private const val RECENT_SENTENCES = 8
        private const val MAX_SOURCES = 5
        private const val MAX_ANSWER_TOKENS = 220
        private const val MIN_SCORE = 0.15f
        /** A piece not yet in the index is added right away when it's at most this long (about 3 hours of listening). */
        private const val INDEX_NOW_WORDS = 30_000
        const val RESUME_MS = 3_000L
        private const val SPEECH_IDLE_MS = 120_000L
    }
}
