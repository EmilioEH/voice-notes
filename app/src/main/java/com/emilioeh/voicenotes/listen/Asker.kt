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
 * Tapping Ask pauses the piece. In the player it opens for typing; in focus mode it listens for a
 * spoken question (the earbuds' mic when earbuds are in), which the selected speech model turns into
 * text. The answer comes back the way the question was asked: written for a typed question, spoken
 * for a spoken one (then the piece carries on by itself). It comes from what was just heard and the
 * knowledge index: this piece first, then its folder, and only when those don't cover it, the other
 * folders. Each sentence shows which of those it came from; tapping one goes there, and the Ask pill
 * brings the question and answer back. Nothing leaves the phone unless the user taps Ask Gemini.
 */
class Asker(private val app: VoiceNotesApp) {

    enum class Phase { IDLE, LISTENING, HEARING, LOOKING, ANSWERING, DONE }

    data class State(
        val open: Boolean = false,
        val readId: String? = null,
        val title: String = "",
        val phase: Phase = Phase.IDLE,
        val question: String = "",
        /** The question was spoken, so the answer is spoken too. A typed question gets a written answer. */
        val spoken: Boolean = false,
        /** The answer, sentence by sentence, as it's written, each with the sources it came from. */
        val lines: List<AnswerLine> = emptyList(),
        /** The answer sentence being heard now, or -1. */
        val speaking: Int = -1,
        /** The places the answer came from, in the order its sentences first name them (number = index + 1). */
        val sources: List<AskPassage> = emptyList(),
        /**
         * The passages of the piece and its folder the model is reading for this answer (not what was
         * just heard), best first. Shown while it reads, and kept to look through when the answer names none.
         */
        val read: List<AskPassage> = emptyList(),
        /** The panel is showing. It's hidden (with the question kept) while a source is being looked at. */
        val shown: Boolean = true,
        /** A source in another note or page is open; coming back to the player brings the answer back. */
        val away: Boolean = false,
        /** A source in this piece was looked at, so listening moved from where the question was asked. */
        val peeked: Boolean = false,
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
        /** The line picked in the text that this is about, when it was asked from there. */
        val line: String? = null,
    ) {
        val sentences: List<String> get() = lines.map { it.text }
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
    /** What was just heard when the question was asked, sentence by sentence (for the prompt and for Gemini). */
    private var recent: List<String> = emptyList()
    /** The piece's sentence that [recent] starts at. */
    private var recentAt = -1
    /** Where listening was when Ask opened, to go back there after looking at a source. */
    private var askedAt = -1
    /** The passages found for the last question, including ones that didn't fit the prompt. */
    private var found: List<AskPassage> = emptyList()
    /** The passages in the model's prompt, numbered from 1 in this order. */
    private var numbered: List<AskPassage> = emptyList()
    /** The text a line was picked in, when Ask was opened there, and the sentence the line starts in. */
    private var text: ListenState? = null
    private var lineAt = -1
    /** The piece as it's laid out in sentences: the text being read, or what's being listened to. */
    private val piece: ListenState get() = text ?: listener.state.value
    private fun sentenceOfBlock(block: Int): Int? =
        text?.let { t -> t.paragraphs.indexOfFirst { it >= block }.takeIf { it >= 0 } } ?: if (text == null) listener.sentenceOfBlock(block) else null
    /** A passage's number in the prompt to its number as shown. */
    private val shownAs = HashMap<Int, Int>()

    // ---------------------------------------------------------------- what the screen calls

    /**
     * Opens Ask for the piece being listened to and pauses it. With [speak] (focus mode) it listens
     * for a spoken question; otherwise the question is typed.
     */
    fun open(readId: String, speak: Boolean) {
        val ls = listener.state.value
        if (ls.readId != readId) return
        cancelWork()
        text = null
        val wasPlaying = ls.playing
        askedAt = ls.sentence
        listener.pause()
        val hasModel = app.models.selected(ModelKind.WHISPER) != null
        val micAllowed = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val canHear = hasModel && micAllowed
        _state.value = State(
            open = true, readId = readId, title = ls.title, wasPlaying = wasPlaying,
            canHear = canHear, canAnswer = listener.canAnswer, spoken = speak && canHear,
            note = when {
                !speak -> null
                !hasModel -> "Speaking a question needs a speech model (Models, then Speech). You can type it for now."
                !micAllowed -> "Speaking a question needs the microphone, which is turned off for this app. You can type it for now."
                else -> null
            },
        )
        if (speak && canHear) listen()
    }

    /** Opens Ask about [line], picked in the [page]'s text at sentence [at]. The question is typed, or one of [LineAsk]. */
    fun openAbout(page: ListenState, line: String, at: Int) {
        cancelWork()
        // Something else may be playing meanwhile: it waits, and goes on after.
        val wasPlaying = listener.state.value.playing
        listener.pause()
        text = page
        lineAt = at
        _state.value = State(open = true, readId = page.readId, title = page.title, wasPlaying = wasPlaying, canHear = false, canAnswer = listener.canAnswer, line = line)
    }

    /** One of the questions offered for a line. */
    fun ask(which: LineAsk) {
        if (!_state.value.open || _state.value.line == null) return
        cancelWork()
        job = scope.launch { answer(which.label, which) }
    }

    /** Brings back the question and answer after looking at a source. */
    fun show() {
        if (!_state.value.open) return
        _state.update { it.copy(shown = true, away = false) }
    }

    /**
     * Goes to a source of the answer and hides the panel, keeping the question and answer for the Ask
     * pill to bring back. A source in this piece moves listening there (still paused) and returns true;
     * for one elsewhere it returns false and the screen opens it.
     */
    fun peek(p: AskPassage): Boolean {
        holdResume()
        val s = _state.value
        val here = p.readId == null && p.fromThisPiece || p.readId == s.readId
        if (text != null && here && p.sentence >= 0) {
            _state.update { it.copy(shown = false, peeked = true) }
            return true
        }
        if (here && p.sentence >= 0 && listener.state.value.readId == s.readId) {
            listener.pause()
            listener.seek(p.sentence)
            _state.update { it.copy(shown = false, peeked = true) }
            return true
        }
        _state.update { it.copy(shown = false, away = true) }
        return false
    }

    /** Listens for a spoken question (again). */
    fun listen() {
        if (!_state.value.open || !_state.value.canHear) return
        cancelWork()
        _state.update { it.copy(phase = Phase.LISTENING, spoken = true, error = null, note = null, level = 0f, question = "", lines = emptyList(), speaking = -1, sources = emptyList(), read = emptyList(), resumeAt = null) }
        job = scope.launch { hear() }
    }

    /** The question is finished: stop listening now instead of waiting for quiet. */
    fun doneSpeaking() { stopEar = true }

    /** Stops listening so the question can be typed. */
    fun typeInstead() {
        cancelWork()
        _state.update { it.copy(phase = Phase.IDLE, spoken = false, level = 0f, error = null, resumeAt = null) }
    }

    /** Answers a typed question, in writing. */
    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || !_state.value.open) return
        cancelWork()
        _state.update { it.copy(spoken = false) }
        job = scope.launch { answer(q) }
    }

    /** Stops the answer where it is. */
    fun stop() {
        if (!_state.value.busy) return
        cancelWork()
        _state.update {
            it.copy(
                phase = Phase.DONE, speaking = -1, level = 0f,
                note = if (it.lines.isEmpty()) "Stopped before there was an answer." else it.note,
            )
        }
    }

    /** The user is looking at the answer: don't go back to listening by itself. */
    fun holdResume() {
        resumeJob?.cancel(); resumeJob = null
        _state.update { it.copy(resumeAt = null) }
    }

    /** Closes Ask and goes back to listening, from where the question was asked. */
    fun keepListening() {
        val was = _state.value
        if (was.peeked && askedAt >= 0 && listener.state.value.readId == was.readId) listener.seek(askedAt)
        close(resume = true)
    }

    /** Closes Ask; listening carries on only when [resume]. */
    fun close(resume: Boolean = false) {
        cancelWork()
        val was = _state.value
        _state.value = State()
        val reading = text != null
        text = null
        if (resume && was.readId != null && (reading && was.wasPlaying || !reading && listener.state.value.readId == was.readId)) listener.play()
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
        val text = AskPrompt.forGemini(s.question, s.title, recent.joinToString(" "), found.take(5), s.line)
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
        _state.update { it.copy(spoken = true) }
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

    private suspend fun answer(question: String, which: LineAsk? = null) {
        val readId = _state.value.readId ?: return
        _state.update { it.copy(phase = Phase.LOOKING, question = question, error = null, note = null, lines = emptyList(), speaking = -1, sources = emptyList(), read = emptyList(), resumeAt = null) }
        val ls = piece
        val line = _state.value.line
        if (ls.sentences.isNotEmpty()) {
            // Around a line that was picked, a little of what comes after it helps too.
            val end = (if (line != null) lineAt + AFTER_LINE else ls.sentence).coerceIn(0, ls.sentences.size - 1)
            recentAt = maxOf(0, end - RECENT_SENTENCES + 1)
            recent = ls.sentences.subList(recentAt, end + 1).toList()
        } else {
            recentAt = -1
            recent = emptyList()
        }
        numbered = emptyList()
        shownAs.clear()
        val tAsked = System.currentTimeMillis()
        val passages = try {
            if (line != null) aboutLine(question, line, which, readId) else findPassages(question, readId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            note("search failed: $t")
            emptyList()
        }
        found = passages
        // Nothing to read for these two means there's nothing to tell.
        if (which != null && which != LineAsk.EXPLAIN && passages.isEmpty()) {
            _state.update {
                it.copy(
                    phase = Phase.DONE,
                    note = when {
                        which == LineAsk.AGAIN -> "I didn’t find this again in the piece."
                        app.knowledge.modelReady -> "I didn’t find anything like it in your recordings."
                        else -> "Looking through your recordings needs the search model (Settings, then Models)."
                    },
                )
            }
            return
        }
        // What was just heard gets a third of the model's reading when the question is about it, and
        // only its last few sentences otherwise, leaving room for more of the piece.
        val recentShare = when {
            line != null || recent.isEmpty() || AskPrompt.aboutWhatWasHeard(question) -> 3
            (runCatching { app.knowledge.closeness(question, recent.joinToString(" ")) }.getOrNull() ?: 1f) >= VectorSearch.RELEVANT -> 3
            else -> 8
        }

        if (!listener.canAnswer) {
            _state.update {
                it.copy(phase = Phase.DONE, error = "Answering here needs a summary model (Models, then Summary). You can still use Ask Gemini.")
            }
            return
        }

        val spoken = _state.value.spoken
        _state.update { it.copy(phase = Phase.ANSWERING) }
        val title = _state.value.title
        // Someone else answers, so an answer never sounds like the piece itself.
        val voice = Voices.other(listener.state.value.voice)
        val toSay = Channel<String>(Channel.UNLIMITED)
        var spoke = spoken
        val t0 = System.currentTimeMillis()
        var tModel = -1L; var tRead = -1L; var tFirst = -1L; var promptTokens = 0
        val written = try { coroutineScope {
            val speaker = if (!spoken) null else launch {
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
                for (raw in list) {
                    val line = AskPrompt.parse(raw)
                    var nums = line.sources.filter { it in 1..numbered.size }
                    if (line.text.isEmpty()) {
                        // A source mark on its own belongs to the sentence before it.
                        val last = _state.value.lines.lastOrNull()
                        if (nums.isNotEmpty() && last != null) {
                            val more = nums.map { shownNumber(it, last.text, question) }
                            _state.update { st ->
                                st.copy(lines = st.lines.dropLast(1) + st.lines.last().let { l -> l.copy(sources = (l.sources + more).distinct()) })
                            }
                        }
                        continue
                    }
                    // The model sometimes answers, then adds "this doesn't seem to cover it" anyway. Once
                    // there's an answer, that line only contradicts it.
                    if (_state.value.lines.isNotEmpty() && AskPrompt.saysNotCovered(line.text)) continue
                    if (nums.isEmpty()) AskPrompt.guessSource(line.text, numbered)?.let { nums = listOf(it) }
                    val shown = nums.map { shownNumber(it, line.text, question) }.distinct()
                    if (spoken) toSay.trySend(line.text)
                    _state.update { it.copy(lines = it.lines + AnswerLine(line.text, shown)) }
                }
            }
            val out = try {
                listener.withAnswerModel { llm ->
                    tModel = System.currentTimeMillis()
                    val (prompt, kept) = AskPrompt.build(which?.toModel ?: question, title, recent, passages, llm::countTokens, budget = PROMPT_TOKENS, recentAt = recentAt, recentShare = recentShare, line = line)
                    numbered = kept
                    val reading = kept.filter { it.where != AskPrompt.JUST_HEARD && it.where != AskPrompt.THE_LINE }.map { locate(it, question) }
                    _state.update { it.copy(read = reading) }
                    promptTokens = llm.countTokens(prompt)
                    llm.generate(
                        AskPrompt.system(spoken, reading = line != null), prompt, MAX_ANSWER_TOKENS, 0.2f,
                        { done, total -> if (done >= total && tRead < 0) tRead = System.currentTimeMillis() },
                        { if (tFirst < 0) tFirst = System.currentTimeMillis(); add(stream.feed(it)) },
                    )
                }
            } finally {
                add(stream.finish())
                toSay.close()
            }
            speaker?.join()
            out
        } } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive() // stopped on purpose: nothing to say
            note("answer failed: $t")
            _state.update { it.copy(phase = Phase.DONE, speaking = -1, error = "The summary model couldn't answer (${t.message ?: "error"}). Try again, or use Ask Gemini.") }
            return
        }
        val tEnd = System.currentTimeMillis()
        fun since(a: Long, b: Long) = if (a < 0 || b < 0) "?" else "${(b - a) / 1000.0}s"
        note(
            "answered in ${tEnd - t0} ms (${_state.value.lines.size} sentences, ${_state.value.sources.size} sources, spoken=$spoke): " +
                "search ${since(tAsked, t0)}, waited for the model ${since(t0, tModel)}, read $promptTokens tokens in ${since(tModel, tRead)}, " +
                "first words ${since(tRead, tFirst)}, wrote ${since(tFirst, tEnd)}",
        )
        if (written == null && _state.value.lines.isEmpty()) {
            _state.update { it.copy(phase = Phase.DONE, error = "No answer came back. Try asking again, or use Ask Gemini.") }
            return
        }
        _state.update {
            it.copy(
                phase = Phase.DONE, speaking = -1,
                note = it.note ?: if (spoken && !spoke) "The reading voice isn't ready, so the answer is only shown." else null,
            )
        }
        // A spoken answer goes back to listening by itself; a written one waits to be read.
        if (spoken && _state.value.wasPlaying) {
            val at = System.currentTimeMillis() + RESUME_MS
            _state.update { it.copy(resumeAt = at) }
            resumeJob = scope.launch {
                delay(RESUME_MS)
                if (_state.value.resumeAt == at) close(resume = true)
            }
        }
    }

    /**
     * The number a source shows with: the next free one the first time a sentence names it. Also
     * works out the words shown for it and the sentence of the piece a tap goes to.
     */
    private fun shownNumber(n: Int, sentence: String, question: String): Int {
        shownAs[n]?.let { return it }
        val p = numbered[n - 1]
        val about = "$sentence $question"
        val src = when {
            (p.where == AskPrompt.JUST_HEARD || p.where == AskPrompt.THE_LINE) && p.sentence >= 0 -> {
                val window = recent.drop((p.sentence - recentAt).coerceAtLeast(0))
                val i = AskPrompt.bestSentence(window, about)
                p.copy(snippet = window.getOrNull(i), sentence = p.sentence + i)
            }
            else -> locate(p, about)
        }
        val shown = _state.value.sources.size + 1
        shownAs[n] = shown
        _state.update { it.copy(sources = it.sources + src.copy(snippet = src.snippet?.let(::short))) }
        return shown
    }

    /** [p] with the words shown for it (the sentence closest to [about]) and, in this piece, the sentence a tap goes to. */
    private fun locate(p: AskPassage, about: String): AskPassage {
        val sentences = piece.sentences
        val parts = AskPrompt.sentencesOf(p.text)
        val snippet = parts.getOrNull(AskPrompt.bestSentence(parts, about)) ?: p.text
        val base = if (p.readId != null && p.readId == _state.value.readId && p.block >= 0) sentenceOfBlock(p.block) else null
        val at = base?.let { b -> b + AskPrompt.bestSentence(sentences.subList(b, minOf(sentences.size, b + 40)), snippet) } ?: -1
        return p.copy(snippet = short(snippet), sentence = at)
    }

    private fun short(t: String): String {
        val s = t.trim().replace(Regex("\\s+"), " ")
        if (s.length <= SNIPPET_CHARS) return s
        val cut = s.lastIndexOf(' ', SNIPPET_CHARS).takeIf { it > SNIPPET_CHARS / 2 } ?: SNIPPET_CHARS
        return s.substring(0, cut).trimEnd(',', ';', ':') + "…"
    }

    /** What the answer may use: this piece first, then its folder, then (only if needed) everything else. */
    private suspend fun findPassages(question: String, readId: String, wide: Boolean = true): List<AskPassage> = withContext(Dispatchers.Default) {
        val rd = app.reads.get(readId) ?: return@withContext emptyList()
        val key = "read:$readId"
        val k = app.knowledge
        val out = ArrayList<AskPassage>()
        var indexed = false
        if (k.modelReady) {
            indexed = k.isIndexed(key)
            if (!indexed && rd.words <= INDEX_NOW_WORDS) {
                _state.update { it.copy(note = "Adding this to your search first, so it can be searched by meaning. That only happens once.") }
                k.indexPending(which = { it.key == key })
                indexed = k.isIndexed(key)
                _state.update { it.copy(note = null) }
            }
            val near = k.scopeFor(key, rd.folderId, onlyInScope = true)
            var hits = k.search(question, near, limit = PIECE_PASSAGES, minScore = MIN_SCORE, pieceLimit = PIECE_PASSAGES)
            if (wide && hits.none { it.hit.score >= VectorSearch.RELEVANT }) {
                val others = k.search(question, Scope(key, near.folderIds), limit = 6, minScore = VectorSearch.RELEVANT)
                    .filter { it.hit.tier == Tier.ELSEWHERE }
                if (others.isNotEmpty()) {
                    _state.update { it.copy(note = "This piece and its folder didn't seem to cover it, so I looked in your other folders too.") }
                    hits = hits + others
                }
            }
            out += hits.map { toPassage(it) }
        }
        if (!indexed) {
            // Not in the index (yet): look for the question's words in the piece itself.
            val blocks = rd.blocks.map { it.text }
            val words = AskPrompt.keywordBlocks(blocks, question)
            out.addAll(0, words.map { b ->
                val (chapter, page) = AskPrompt.placeOf(rd.blocks, b)
                AskPassage(blocks[b], rd.title, AskPrompt.THIS_PIECE, block = b, readId = readId, section = chapter, page = page)
            })
        }
        out.distinctBy { it.text.trim() }
    }

    /**
     * What helps with a question about [line]: for [LineAsk.AGAIN] other places in this piece, for [LineAsk.SAID]
     * the person's own recordings, and otherwise what any question gets, looked for with the line's words too.
     */
    private suspend fun aboutLine(question: String, line: String, which: LineAsk?, readId: String): List<AskPassage> = withContext(Dispatchers.Default) {
        val about = line.take(400)
        fun itself(t: String) = line.trim().take(60).let { t.replace('\n', ' ').contains(it.replace('\n', ' ')) }
        when (which) {
            LineAsk.SAID -> app.knowledge.search(about, Scope(), limit = 400, minScore = VectorSearch.RELEVANT).filter { it.recordingId != null }.take(5).map { toPassage(it) }
            LineAsk.AGAIN -> findPassages(about, readId, wide = false).filter { it.readId == readId && !itself(it.text) && (it.score == 0f || it.score >= VectorSearch.RELEVANT) }.take(6)
            else -> findPassages(if (which == LineAsk.EXPLAIN) about else "$question $about", readId, wide = which == null).filter { !itself(it.text) }
        }
    }

    private fun toPassage(f: KnowledgeIndex.Found): AskPassage {
        val c = f.hit.chunk
        val where = when (f.hit.tier) {
            Tier.THIS_PIECE -> AskPrompt.THIS_PIECE
            else -> f.folderName ?: AskPrompt.ELSEWHERE
        }
        // A page or book: name the chapter and printed page it's from.
        val (chapter, page) = f.readId?.takeIf { c.block >= 0 }?.let { id -> app.reads.get(id)?.let { AskPrompt.placeOf(it.blocks, c.block) } }
            ?: (c.section to c.page)
        return AskPassage(
            text = c.text, title = f.title, where = where, score = f.hit.score,
            block = c.block,
            recordingId = f.recordingId, readId = f.readId, startMs = c.startMs, section = chapter, page = page,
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
        /** Sentences after a picked line that are read with it. */
        private const val AFTER_LINE = 3
        private const val SNIPPET_CHARS = 180
        private const val MAX_ANSWER_TOKENS = 220
        private const val MIN_SCORE = 0.15f
        /**
         * How many passages of the piece itself the search may bring (best first; as many as fit in
         * [PROMPT_TOKENS] are read). In a whole book the one that answers is often 4th to 6th.
         */
        private const val PIECE_PASSAGES = 8
        /** How much the model reads for an answer, in its own tokens: what was just heard plus passages. */
        private const val PROMPT_TOKENS = 1800
        /** A piece not yet in the index is added right away when it's at most this long (about 3 hours of listening). */
        private const val INDEX_NOW_WORDS = 250_000
        const val RESUME_MS = 3_000L
        private const val SPEECH_IDLE_MS = 120_000L
    }
}
