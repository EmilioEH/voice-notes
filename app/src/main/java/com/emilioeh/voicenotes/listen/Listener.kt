package com.emilioeh.voicenotes.listen

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import com.emilioeh.voicenotes.ai.LlamaEngine
import com.emilioeh.voicenotes.ai.Phonon
import com.emilioeh.voicenotes.ai.PhononListener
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    /** The reading voice isn't on the phone yet. */
    val needsVoice: Boolean = false,
    /** How far the reading voice's download is, 0 to 1, while it downloads. */
    val downloading: Float? = null,
    /** Why that download stopped, when it did. */
    val downloadFailed: String? = null,
    val loadingVoice: Boolean = false,
    /** The page's text is being turned into sentences to say. */
    val preparing: Boolean = false,
    /** Who reads, by id (see [Voices]). */
    val voice: String = Voices.DEFAULT,
    /** The voice saying who it is, from the list of voices. */
    val trying: String? = null,
    val speed: Float = 1f,
    /** Sentences made ahead of what's heard. */
    val ahead: Int = 0,
    val error: String? = null,
    /** The page paragraph each sentence comes from, so the reading view can lay sentences out as paragraphs. */
    val paragraphs: List<Int> = emptyList(),
    /** Which sentences are headings (chapters and sections). */
    val headings: List<Boolean> = emptyList(),
    /** What the outline lists (see [Contents.of]). */
    val chapters: List<ChapterAt> = emptyList(),
    /** Which sentences a chapter starts at. */
    val starts: List<Boolean> = emptyList(),
    /** The PDF page each sentence is on, from 1; empty when the piece has no pages. */
    val pages: List<Int> = emptyList(),
    /** Seconds of speech per word at normal speed, measured from what the voice has made (0 until it has made some). */
    val measuredSecPerWord: Float = 0f,
) {
    val words: List<String> get() = sentences.getOrNull(sentence)?.let { splitWords(it) }.orEmpty()

    /** Seconds of listening per word: measured once the voice has spoken a little, otherwise 150 words a minute. */
    val secPerWord: Float get() = (if (measuredSecPerWord > 0f) measuredSecPerWord else 0.4f) / speed.coerceAtLeast(0.25f)

    companion object {
        /** What there is to know of [r]'s text, cut into [sentences] that come from the blocks [blockOf]; paused, at its place. */
        fun of(r: Read, sentences: List<String>, blockOf: IntArray): ListenState {
            val chapters = Contents.at(Contents.of(r), blockOf)
            val begins = BooleanArray(sentences.size).also { b -> chapters.forEach { b[it.sentence] = true } }
            // A chapter's title is a heading, also in a book that only shows it by its size.
            val titled = chapters.filter { c -> r.blocks.getOrNull(blockOf[c.sentence])?.text?.let { Contents.same(c.title, it) } == true }.mapTo(HashSet()) { blockOf[it.sentence] }
            return ListenState(
                readId = r.id, title = r.title, sentences = sentences, sentence = r.position.coerceIn(0, maxOf(0, sentences.size - 1)),
                paragraphs = blockOf.toList(), headings = blockOf.map { it in titled || r.blocks.getOrNull(it)?.heading == true },
                chapters = chapters, starts = begins.asList(),
                pages = if (r.blocks.any { it.page > 0 }) blockOf.map { r.blocks.getOrNull(it)?.page ?: 0 } else emptyList(),
            )
        }

        fun splitWords(s: String) = s.split(Regex("\\s+")).filter { it.isNotBlank() }
    }
}

/**
 * Reads a saved page aloud with Phonon: it makes each sentence's sound a little ahead of the listener,
 * plays it while it's still being made, and knows which word is being heard.
 *
 * One page is open at a time. The voice, the model that answers questions and the speaker each have
 * their own thread, because a loaded model isn't thread safe and making sound must never wait on
 * playing it. No large model works while a page is being read (see BigModel.reading).
 */
class Listener(
    private val context: Context,
    private val models: ModelManager,
    private val settings: Settings,
    private val reads: ReadStore,
    /** Voices beyond the ones that come with the app. */
    val shelf: VoiceShelf,
    /** How sentences should sound, worked out ahead. */
    private val aloud: com.emilioeh.voicenotes.data.Aloud,
) {
    private val voiceThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "listen-voice").apply { priority = Thread.MAX_PRIORITY }
    }.asCoroutineDispatcher()
    private val answerThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "listen-answer")
    }.asCoroutineDispatcher()
    private val voiceScope = CoroutineScope(SupervisorJob() + voiceThread)
    private val answerScope = CoroutineScope(SupervisorJob() + answerThread)

    /** An answer is being spoken: making the piece's audio ahead waits, so the answer comes quickly. */
    @Volatile private var asideBusy = false
    /** A question is being answered with the summary model: making the piece's sound ahead waits. */
    @Volatile private var askHold = false

    private val _state = MutableStateFlow(ListenState())
    val state: StateFlow<ListenState> = _state.asStateFlow()

    /**
     * A sentence's sound, without the quiet around it. It can be played while it's still being made:
     * [ready] samples of [live] are there so far. Once [complete], it's kept in [file] and [ready]
     * counts the pause after it too.
     */
    private class Made(@Volatile var speech: Int, @Volatile var live: FloatArray?) {
        @Volatile var ready = 0
        @Volatile var complete = false
        @Volatile var file: File? = null
        /** Loudness of every 20 ms, 0 to 1. */
        @Volatile var levels = FloatArray(0)
    }

    @Volatile private var phonon: Phonon? = null
    private var sampleRate = 24_000
    private var pairs: List<Pair<String, Boolean>> = emptyList()
    /** The page's paragraph each sentence comes from. */
    private var blockOf = IntArray(0)
    private val made = ConcurrentHashMap<Int, Made>()
    @Volatile private var epoch = 0
    @Volatile private var cursor = 0
    /** The sentence whose sound is being made, or -1. */
    @Volatile private var making = -1
    /** Seconds of speech the voice makes in a second on this phone, measured as it goes. */
    @Volatile private var pace = 0f
    /** When the listener asked for sound (a press of play, a skip), until it's heard; for the log. */
    @Volatile private var asked: Asked? = null
    private class Asked(val what: String, val at: Long)
    private var openedAt = 0L
    /** Speech made so far with this voice, to tell how long the rest will take. */
    private var spokenSec = 0.0
    private var spokenWords = 0
    private var genJob: Job? = null
    /** Rests the voice and the player a minute after a pause (see [rest]). */
    private var restJob: Job? = null
    private val restScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val director = LlamaEngine(LlamaEngine.LISTENING).also { e ->
        // Stop waiting for the job engine once no question waits.
        e.giveUp = { !askHold }
    }
    private var player: SentencePlayer? = null
    /** Held while the place moves, so what the player still says of the old one never undoes a skip. */
    private val placing = Any()
    private val cacheRoot = File(context.cacheDir, "listen")
    private val prefs = context.getSharedPreferences("listen", Context.MODE_PRIVATE)

    /** The reading voice: Phonon, with every voice in [Voices]. */
    val voiceModel get() = models.byId(VOICE_ID)

    init {
        _state.update { it.copy(voice = Voices.known(prefs.getString(PREF_VOICE, null))) }
        // The voice can be downloaded or deleted from settings too, while a piece is open.
        restScope.launch {
            combine(models.installed, models.downloads) { there, loads -> there to loads }.collect { followVoice() }
        }
    }

    /** Brings the open piece in line with the voice being on the phone, on its way or gone. */
    private fun followVoice() {
        val there = VOICE_ID in models.installed.value
        val p = models.downloads.value[VOICE_ID].takeIf { !there }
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

    /** Opens a saved page for listening. The text is prepared off the main thread: a long page takes a while. */
    suspend fun open(readId: String) {
        if (_state.value.readId == readId) return
        val r = reads.get(readId) ?: run { note("open: no saved page $readId"); return }
        close()
        opening = readId
        _state.value = ListenState(title = r.title, preparing = true, voice = _state.value.voice)
        val t0 = System.currentTimeMillis()
        asked = Asked("opening", t0)
        val installed = VOICE_ID in models.installed.value
        // The voice loads while the text is prepared.
        if (installed) loadVoice()
        val (ps, text) = withContext(Dispatchers.Default) {
            cacheRoot.deleteRecursively()
            Said.load(context)
            val (sentences, from) = Sentences.of(r.blocks)
            if (opening == readId) blockOf = from
            sentences to ListenState.of(r, sentences.map { it.first }, from)
        }
        if (opening != readId) return
        opening = null
        note("prepared ${r.blocks.size} blocks into ${ps.size} sentences in ${System.currentTimeMillis() - t0} ms")
        pairs = ps
        spokenSec = 0.0; spokenWords = 0
        cursor = text.sentence
        val there = VOICE_ID in models.installed.value // it may have come while the text was prepared
        // The voice may finish loading, or fail to, at this very moment: what it says about that stays.
        _state.update { was -> text.copy(
            error = was.error,
            needsVoice = !there, voice = was.voice,
            speed = prefs.getFloat(PREF_SPEED, 1f), loadingVoice = there && phonon == null && was.error == null,
        ) }
        openedAt = System.currentTimeMillis()
        reads.setPosition(r.id, cursor, ps.size, heard = false)
        if (there) loadVoice()
        followVoice() // shows a download that's already going
    }

    /** Downloads the reading voice inside the app. */
    fun downloadVoice() {
        val m = voiceModel ?: return
        models.clearFailure(m)
        models.download(m)?.let { err -> _state.update { it.copy(downloadFailed = err) } }
    }

    private fun loadVoice() {
        if (phonon != null) return
        val m = voiceModel ?: return
        _state.update { it.copy(loadingVoice = true, error = null) }
        voiceScope.launch {
            // Asked for twice, as when a piece opens and plays at once: the first one did it.
            if (phonon == null) try {
                val t0 = System.currentTimeMillis()
                val p = Phonon.open(models.dir(m), THREADS.coerceAtMost(settings.current.threads))
                sampleRate = p.sampleRate
                phonon = p
                note("Phonon loaded in ${System.currentTimeMillis() - t0} ms, $sampleRate Hz")
            } catch (t: Throwable) { // a LinkageError too: then the engine itself isn't there
                val why = t.message ?: t.javaClass.simpleName
                note("Phonon failed to load: $why")
                _state.update { it.copy(loadingVoice = false, error = "The reading voice couldn't load: $why") }
                return@launch
            }
            _state.update { it.copy(loadingVoice = false) }
        }
    }

    // ---------------- controls ----------------

    fun play() {
        val s = _state.value
        if (s.readId == null || s.sentences.isEmpty()) return
        if (s.needsVoice) return
        if (s.finished) seek(0)
        restJob?.cancel(); restJob = null
        sleepOnPlay(starting = !s.playing)
        val now = System.currentTimeMillis()
        if (!s.playing && (asked == null || now - openedAt > 1_500)) asked = Asked("play", now)
        // Before the voice is asked for: if it fails right away, what it says about that stays.
        _state.update { it.copy(playing = true, finished = false, error = null) }
        if (phonon == null) loadVoice()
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
     * Stops all work while paused: making the voice ahead, the model for answers and the player's thread.
     * What was already made is kept, and Play starts it all again from here, so a paused piece uses no
     * processor time in the background.
     */
    private fun rest() {
        note("resting while paused")
        player?.stop()
        player = null
        genJob?.cancel(); genJob = null
        director.abort()
        answerScope.launch { director.release() }
        // The reading voice goes too, so a paused piece holds no model while the app is in the background.
        phonon?.stop()
        voiceScope.launch {
            freeVoice()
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

    /** Follows a place reached by reading, not listening. */
    fun readTo(sentence: Int) = seek(sentence, heard = false)

    fun forward() = seek((_state.value.sentence + 1).coerceAtMost(maxOf(0, pairs.size - 1)))

    fun seek(sentence: Int, heard: Boolean = true): Unit = synchronized(placing) {
        if (pairs.isEmpty()) return
        cursor = sentence.coerceIn(0, pairs.size - 1)
        _state.update { it.copy(sentence = cursor, word = 0, finished = false) }
        if (_state.value.playing) asked = Asked("skip", System.currentTimeMillis())
        // Moving about during the fade: that's where to come back to.
        if (fadeFrom >= 0) fadeFrom = cursor
        player?.seek(cursor)
        // Work for the old place stops, so the new one starts right away.
        if (!made.containsKey(cursor) && making >= 0 && making != cursor) phonon?.stop()
        _state.value.readId?.let { reads.setPosition(it, cursor, pairs.size, heard) }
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
        if (v == _state.value.voice) return
        prefs.edit().putString(PREF_VOICE, v).apply()
        _state.update { it.copy(voice = v) }
        remake()
        note("voice: ${Voices.byId(v)?.name ?: v}")
    }

    private val _favorites = MutableStateFlow(prefs.getStringSet(PREF_FAVORITES, null).orEmpty().toSet())
    /** The voices kept at the top of the list. */
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    fun setFavorite(voice: String, on: Boolean) {
        _favorites.update { if (on) it + voice else it - voice }
        prefs.edit().putStringSet(PREF_FAVORITES, _favorites.value).apply()
    }

    /** Takes in the voice, favorites and speed again, after they came back from the saved folder. */
    fun reload() {
        _favorites.value = prefs.getStringSet(PREF_FAVORITES, null).orEmpty().toSet()
        setVoice(Voices.known(prefs.getString(PREF_VOICE, null)))
        _state.update { it.copy(speed = prefs.getFloat(PREF_SPEED, 1f)) }
        setTones(prefs.getBoolean(PREF_TONES, true))
    }

    /** The reading voice is on the phone. */
    val voiceThere: Flow<Boolean> = models.installed.map { VOICE_ID in it }.distinctUntilChanged()

    /** Reading faster or slower stretches the sound while it plays, so what was made stays good. */
    fun setSpeed(x: Float) {
        prefs.edit().putFloat(PREF_SPEED, x).apply()
        _state.update { it.copy(speed = x) }
    }

    /** The voice changed: what was made ahead no longer fits. */
    private fun remake() {
        epoch++
        phonon?.stop()
        spokenSec = 0.0; spokenWords = 0
        _state.update { it.copy(measuredSecPerWord = 0f) }
        made.clear()
        cacheRoot.listFiles()?.forEach { it.deleteRecursively() }
        if (player != null) player?.seek(cursor)
    }

    // ---------------- the sleep timer ----------------

    private val _sleep = MutableStateFlow<Sleep?>(null)
    /** The sleep timer that's running, or null. */
    val sleep: StateFlow<Sleep?> = _sleep.asStateFlow()
    private var sleepJob: Job? = null
    /** Turned off by hand, so the usual timer doesn't start by itself again in this sitting. */
    private var sleepDeclined = false
    /** How loud the piece plays, 0 to 1: under 1 only while the timer fades it out. */
    @Volatile private var volume = 1f
    /** The sentence the fade began at, where listening goes on the next time, or -1. */
    @Volatile private var fadeFrom = -1
    /** The sentence not to go into (the next chapter's first), or -1. */
    @Volatile private var stopAt = -1
    /** Words before each sentence, for how long the chapter still takes. */
    private var wordsBefore: Pair<List<String>, IntArray>? = null

    /** Stops in [minutes] of listening, with a slow fade. */
    fun sleepIn(minutes: Int) = startSleep(Sleep(minutes, minutes * SleepRules.MINUTE_MS))

    /** Stops when the chapter is over (or the piece, when it has none). */
    fun sleepAtChapterEnd() = startSleep(Sleep(null, chapterLeftMs(_state.value)))

    fun sleepLonger() {
        _sleep.update { s -> s?.minutes?.let { Sleep(it + SleepRules.MORE_MINUTES, s.leftMs + SleepRules.MORE_MINUTES * SleepRules.MINUTE_MS) } ?: s }
    }

    fun sleepOff() { clearSleep(); sleepDeclined = true }

    private fun clearSleep() {
        _sleep.value = null
        sleepJob?.cancel(); sleepJob = null
        fadeFrom = -1; stopAt = -1
        volume = 1f
    }

    internal fun startSleep(s: Sleep) {
        clearSleep()
        if (s.minutes == null) stopAt = SleepRules.chapterEnd(_state.value.starts, _state.value.sentence)
        _sleep.value = s
        note("sleep timer: ${s.minutes?.let { "$it min" } ?: "end of chapter, sentence $stopAt"}")
        sleepJob = restScope.launch { countSleep() }
    }

    private fun sleepOnPlay(starting: Boolean) {
        val s = _sleep.value
        if (s == null) {
            val usual = settings.current.sleepTimer
            if (!starting || sleepDeclined || usual == 0) return
            if (usual == Settings.SLEEP_CHAPTER) sleepAtChapterEnd() else sleepIn(usual)
        } else if (s.minutes != null && s.leftMs < SleepRules.FADE_MS) {
            // Play pressed in the middle of the fade.
            volume = 1f
            fadeFrom = -1
            _sleep.value = s.copy(leftMs = SleepRules.MORE_MINUTES * SleepRules.MINUTE_MS)
        }
    }

    /** How long the chapter being read still takes. */
    private fun chapterLeftMs(s: ListenState): Long {
        val cum = wordsBefore?.takeIf { it.first === s.sentences }?.second ?: IntArray(s.sentences.size + 1).also { c ->
            for (i in s.sentences.indices) c[i + 1] = c[i] + ListenState.splitWords(s.sentences[i]).size
            wordsBefore = s.sentences to c
        }
        val end = SleepRules.chapterEnd(s.starts, s.sentence).coerceAtMost(s.sentences.size)
        if (s.sentence >= s.sentences.size) return 0
        return ((cum[end] - cum[s.sentence] - s.word).coerceAtLeast(0) * s.secPerWord * 1000).toLong()
    }

    /** Counts listening time down, on its own so it goes on with the screen off. */
    private suspend fun kotlinx.coroutines.CoroutineScope.countSleep() {
        var last = android.os.SystemClock.elapsedRealtime()
        while (isActive) {
            val s = _sleep.value ?: return
            delay(if (s.leftMs < SleepRules.FADE_MS + 1_000) 100 else 500)
            val now = android.os.SystemClock.elapsedRealtime()
            val passed = now - last
            last = now
            val st = _state.value
            if (!st.playing) continue
            val left = if (s.minutes != null) (s.leftMs - passed).coerceAtLeast(0) else chapterLeftMs(st)
            // Changed or turned off meanwhile: count from the new one.
            if (!_sleep.compareAndSet(s, s.copy(leftMs = left))) continue
            volume = SleepRules.volume(s.minutes, left)
            if (s.minutes == null) continue // the player stops it, right at the chapter's end
            if (left >= SleepRules.FADE_MS) fadeFrom = -1 else if (fadeFrom < 0) fadeFrom = st.sentence
            if (left == 0L) { endSleep(fadeFrom); return }
        }
    }

    /** Time's up: stops, and waits at sentence [at]. */
    private fun endSleep(at: Int) {
        val quiet = volume
        clearSleep()
        // Stays quiet until the player has stopped (see where the player takes in the loudness).
        volume = quiet
        pause()
        seek(at)
        volume = 1f
        note("sleep timer: stopped, goes on from sentence $at")
    }

    private var tryJob: Job? = null

    /** How much louder each voice from the maker's list or a file has to be, once measured. */
    private val gains = ConcurrentHashMap<String, Float>()

    /** Stands in for the engine where there is none (the tests that draw the screens). */
    @Volatile internal var measureWith: ((Voices.Voice) -> Float)? = null

    /**
     * Has [v] speak without playing it, to see that its file works and bring it to the loudness of the others.
     * One whose loudness is known already comes back as it is. Throws when the engine can't speak with it.
     */
    private suspend fun measured(v: Voices.Voice): Voices.Voice {
        if (v.gain > 0f) return v
        val gain = gains[v.id] ?: (measureWith?.invoke(v) ?: run {
            if (!voiceReady()) throw IllegalStateException("The reading voice isn't ready")
            withContext(voiceThread) {
                val sound = Trim(sampleRate, 1f)
                Voices.tried = v
                if (!phonon!!.speak(MEASURED, v.id) { sound.add(it); isActive }) throw kotlinx.coroutines.CancellationException("stopped")
                gainFor(sound.whole(), sampleRate)
            }
        }).also { gains[v.id] = it }
        return Voices.Voice(v.id, v.name, v.group, gain, v.line, v.hello, file = v.file)
    }

    /** Adds [v] from the maker's list. Null when it worked, or what went wrong. */
    suspend fun addVoice(v: Voices.Voice): String? = trouble(v) { shelf.add(measured(shelf.fetch(v))) }

    /** A voice from a file, checked by having it speak. Kept once it has a name (see [keepVoice]). */
    suspend fun voiceFrom(uri: android.net.Uri): Pair<Voices.Voice?, String?> {
        var v: Voices.Voice? = null
        val why = trouble(null) {
            val b = shelf.bring(uri)
            v = try { measured(b) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) {
                if (phonon == null && measureWith == null) throw t // the engine, not the file
                note("a voice file couldn't be used: $t")
                throw IllegalStateException(VoiceShelf.NOT_A_VOICE)
            }
        }
        return (if (why == null) v else null) to why
    }

    fun keepVoice(v: Voices.Voice, name: String) = shelf.add(v, name)

    /** Takes an added voice off the phone. The one that comes with the app reads on if it was reading. */
    fun removeVoice(id: String) {
        if (_state.value.trying == id) stopTrying()
        if (_state.value.voice == id) setVoice(Voices.DEFAULT)
        if (id in _favorites.value) setFavorite(id, false)
        shelf.remove(id)
    }

    private suspend fun trouble(v: Voices.Voice?, work: suspend () -> Unit): String? = try {
        work(); null
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: java.io.IOException) {
        note("voice not fetched: $e")
        "${v?.name ?: "That voice"} couldn’t be fetched. Check your connection and try again."
    } catch (t: Throwable) {
        note("voice not added: $t")
        t.message?.takeIf { t is IllegalStateException && v == null } ?: "${v?.name ?: "That voice"} couldn’t be added. Try again in a moment."
    }

    /** Lets [voice] say who it is, for the list of voices; the same one again stops it. A piece being read waits meanwhile. */
    fun tryVoice(voice: Voices.Voice) {
        val again = _state.value.trying == voice.id
        val resume = _state.value.playing || tryResume
        val before = tryJob
        before?.cancel()
        phonon?.stop()
        if (again) { endTry(resume); return }
        if (_state.value.playing) pause()
        tryResume = resume
        _state.update { it.copy(trying = voice.id, error = null) }
        tryJob = restScope.launch {
            before?.join()
            try {
                if (Voices.all.none { it.id == voice.id } && Voices.added.none { it.id == voice.id }) {
                    val why = trouble(voice.takeIf { it.file == null }) { Voices.tried = measured(shelf.fetch(voice)) }
                    if (why != null) _state.update { it.copy(error = why) }
                    check(why == null) { "it couldn't be fetched" }
                }
                val say = Channel<String>(1).apply { send(voice.hello); close() }
                speakAside(say, voice.id, asIs = true) {}
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                note("${voice.name} couldn't be tried: $t")
            }
            if (isActive) endTry(tryResume)
        }
    }

    /** Lets the voice that reads say [text], spelled by sound, for trying out how a word is said. */
    fun trySound(text: String) {
        val v = Voices.byId(_state.value.voice) ?: return
        tryVoice(Voices.Voice(v.id, v.name, v.group, v.gain, v.line, text, file = v.file))
    }

    /** What was worked out for the words with two sounds in sentence [i]. */
    fun workedOut(i: Int): Map<Int, String> = _state.value.readId?.let { aloud.ready(it, pairs) }?.here?.get(i).orEmpty()

    /** The piece was being read when a voice was tried, so it goes on afterwards. */
    @Volatile private var tryResume = false

    private fun endTry(resume: Boolean) {
        tryResume = false
        _state.update { it.copy(trying = null) }
        if (resume) play() else restLater()
    }

    /** The list of voices closed: a voice still talking stops. */
    fun stopTrying() {
        if (_state.value.trying == null) return
        tryJob?.cancel()
        phonon?.stop()
        endTry(tryResume)
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /**
     * The sentence a tap on Highlight or Note is about. While the voice reads and has only just started one,
     * the one before is what the listener reacted to; paused, it's the one that's lit. [late] is how many seconds
     * after the words the tap may come, as from headphones; a short sentence still counts once half of it was heard.
     */
    fun reactedTo(late: Float = 0f): Int? {
        val s = _state.value
        if (pairs.isEmpty()) return null
        val half = ListenState.splitWords(pairs[s.sentence.coerceIn(0, pairs.size - 1)].first).size / 2
        val just = (late / s.secPerWord).toInt().coerceAtMost(half).coerceAtLeast(3)
        return (if (s.playing && s.word < just && s.sentence > 0) s.sentence - 1 else s.sentence).coerceIn(0, pairs.size - 1)
    }

    /** Highlights the sentence being read, or the one [at]. Returns its highlight, and whether that's new (it may have one already). */
    fun markLine(late: Float = 0f, at: Int? = reactedTo(late)): Pair<Moment, Boolean>? {
        val id = _state.value.readId ?: return null
        val r = reads.get(id) ?: return null
        val i = at ?: return null
        val span = Marks.sentence(r.blocks, pairs.map { it.first }, blockOf.asList(), i) ?: return null
        Marks.of(r.moments, r.blocks).firstOrNull { it.span.covers(span) }?.let { return it.moment to false }
        val m = reads.mark(id, span, i) ?: return null
        note("highlighted sentence $i")
        return m to true
    }

    /** Stops listening and frees the models (the page stays saved). */
    fun close() {
        opening = null
        asked = null
        clearSleep()
        sleepDeclined = false
        restJob?.cancel(); restJob = null
        player?.stop()
        player = null
        genJob?.cancel(); genJob = null
        director.abort()
        phonon?.stop()
        made.clear()
        answerScope.launch { director.release() }
        _state.update { it.copy(playing = false, waiting = false, readId = null) }
    }

    /** Frees the voice. Only on its own thread. */
    private fun freeVoice() {
        val p = phonon ?: return
        phonon = null
        p.free()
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
     * Runs [block] with the summary model loaded, on the thread that owns it. It stays loaded for the
     * next question. Null when there's no summary model.
     */
    suspend fun <T> withAnswerModel(block: (LlamaEngine) -> T): T? {
        val llm = models.selected(ModelKind.LLM) ?: return null
        askHold = true
        try {
            return withContext(answerThread) {
                // The voice waits while a question is answered, so the answer can have all the cores.
                director.load(models.file(llm).absolutePath, 4096, maxOf(2, settings.current.threads))
                block(director)
            }
        } finally {
            askHold = false
        }
    }

    /** Stops an answer being written. */
    fun stopAnswer() = director.abort()

    /** Waits (up to [timeoutMs]) for the voice to be loaded, loading it if it's on the phone. False if it can't be. */
    suspend fun voiceReady(timeoutMs: Long = 30_000): Boolean {
        if (phonon != null) return true
        if (VOICE_ID !in models.installed.value) return false
        loadVoice()
        val until = System.currentTimeMillis() + timeoutMs
        while (phonon == null && System.currentTimeMillis() < until) {
            if (_state.value.error != null && !_state.value.loadingVoice) return false
            delay(50)
        }
        return phonon != null
    }

    /**
     * Speaks each sentence that arrives on [text] with [voice], one after the other, while the piece
     * stays paused. Making a sentence's audio overlaps with playing the one before. [onSpeaking] tells
     * which sentence (counted from 0) is being heard. Returns when the last one has been heard, or
     * when cancelled.
     */
    suspend fun speakAside(text: ReceiveChannel<String>, voice: String, asIs: Boolean = false, onSpeaking: (Int) -> Unit) = coroutineScope {
        if (!voiceReady()) throw IllegalStateException("The reading voice isn't ready")
        asideBusy = true
        val speed = _state.value.speed
        val pcm = Channel<FloatArray>(capacity = 3)
        try {
            launch(voiceThread) {
                try {
                    for (sentence in text) {
                        val spoken = Speakable.speak(sentence).trim().let { if (asIs) it else Said.say(it) }
                        if (spoken.isEmpty()) continue
                        val sound = Trim(sampleRate, Voices.gain(voice))
                        try {
                            phonon!!.speak(spoken, voice) { sound.add(it); isActive }
                        } catch (t: Throwable) {
                            note("answer sentence failed: $t")
                            continue
                        }
                        if (!isActive) break
                        pcm.send(sound.whole())
                    }
                } finally {
                    pcm.close()
                }
            }
            withContext(Dispatchers.IO) {
                val rate = sampleRate
                val track = speechTrack(rate).also { it.speed(speed) }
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
    }

    /** Sentence [i] is still worth making: it's the one waited for, or that one is there already. */
    private fun wanted(i: Int): Boolean {
        val cur = cursor
        return i == cur || (i in cur until cur + AHEAD && made.containsKey(cur))
    }

    /** A sentence as the voice gets it. [pace] and [freely] are the engine's own scales. */
    private class How(val text: String, val pace: Float, val freely: Float, val louder: Float, val pauseMs: Int)

    private fun howToSay(i: Int): How {
        val r = _state.value.readId?.let(reads::get)
        val ready = r?.let { aloud.ready(it.id, pairs) }
        val text = Said.say(pairs[i].first, ready?.here?.get(i).orEmpty() + r?.saidHere(i).orEmpty(), r?.said.orEmpty())
        val l = ready?.line(i)?.takeIf { _tones.value } ?: VoiceScript.line(pairs[i])
        // Three paces only: the engine keeps three ready.
        val pace = when (l.pace) { VoiceScript.Pace.SLOW -> 0.2f; VoiceScript.Pace.NORMAL -> 0f; VoiceScript.Pace.FAST -> -0.15f }
        val lively = l.tone == VoiceScript.Tone.BRIGHT || l.tone == VoiceScript.Tone.TENSE
        val louder = when (l.tone) {
            VoiceScript.Tone.SOFT -> 0.7f
            VoiceScript.Tone.WARM -> 0.93f
            VoiceScript.Tone.BRIGHT -> 1.15f
            VoiceScript.Tone.TENSE -> 1.22f
            VoiceScript.Tone.NEUTRAL, VoiceScript.Tone.SERIOUS -> 1f
        }
        return How(text, pace, if (lively) 0.5f else Phonon.TEMPERATURE, louder, l.pause.ms)
    }

    private val _tones = MutableStateFlow(prefs.getBoolean(PREF_TONES, true))
    /** Read with feeling where that's been worked out, or everything plainly. */
    val tones: StateFlow<Boolean> = _tones.asStateFlow()

    fun setTones(on: Boolean) {
        if (_tones.value == on) return
        prefs.edit().putBoolean(PREF_TONES, on).apply()
        _tones.value = on
        remake()
    }

    /** How long the piece that's open can be read with feeling from here on, in seconds. */
    fun tonesAhead(): Int = _state.value.let { s -> s.readId?.let { (aloud.readyAhead(it, pairs, s.sentence).let { n -> s.sentences.drop(s.sentence).take(n).sumOf { t -> ListenState.splitWords(t).size } } * s.secPerWord).toInt() } ?: 0 }

    /** The person changed how a word is said: what was made with it is made again, the sentence being read too. */
    fun wordsChanged() = remake()

    private suspend fun kotlinx.coroutines.CoroutineScope.makeLoop() {
        while (phonon == null && isActive) delay(20)
        if (pace <= 0f) pace = prefs.getFloat(PREF_PACE, 2f)
        val dir = File(cacheRoot, _state.value.readId ?: "x").apply { mkdirs() }
        val tally = Tally()
        while (isActive) {
            // Making the piece's voice ahead waits while a question is answered or its answer spoken,
            // so the answer gets the phone's full power.
            if (asideBusy || askHold) { delay(60); continue }
            val cur = cursor
            val i = (cur until minOf(pairs.size, cur + AHEAD)).firstOrNull { !made.containsKey(it) }
            _state.update { it.copy(ahead = (cur until pairs.size).takeWhile { made.containsKey(it) }.count()) }
            if (i == null) { delay(60); continue }
            val p = phonon ?: break
            val e = epoch
            val t0 = System.currentTimeMillis()
            val how = howToSay(i)
            val sound = Recording(i, e, how.louder)
            making = i
            var whole = false
            val failed = try {
                if (wanted(i)) whole = p.speak(how.text, _state.value.voice, how.pace, how.freely, sound)
                null
            } catch (t: Throwable) {
                t.message ?: t.javaClass.simpleName
            }
            making = -1
            if (!isActive) { sound.drop(); break }
            if (failed != null) {
                sound.drop()
                note("sentence $i failed: $failed")
                // Leave a short silence so reading goes on past a sentence the voice can't say.
                made[i] = finish(dir, e, i, Made(sampleRate / 4, FloatArray(sampleRate / 4)).apply { ready = speech }, 0)
                continue
            }
            // Stopped for a skip or another voice.
            if (!whole || e != epoch) { sound.drop(); continue }
            val m = sound.finished() ?: continue
            finish(dir, e, i, m, sampleRate * how.pauseMs / 1000)
            val took = (System.currentTimeMillis() - t0).coerceAtLeast(1)
            spokenSec += m.speech.toDouble() / sampleRate
            spokenWords += ListenState.splitWords(pairs[i].first).size
            if (spokenWords >= 8) _state.update { it.copy(measuredSecPerWord = (spokenSec / spokenWords).toFloat()) }
            val ms = sound.samples * 1000L / sampleRate
            if (ms > 1000) {
                pace = pace * 0.6f + ms.toFloat() / took * 0.4f
                prefs.edit().putFloat(PREF_PACE, pace).apply()
            }
            tally.add(i, ms, took, sound.firstAfter, i < cur + 2)
        }
    }

    /**
     * How fast the voice is on this phone, for the engine log: the sentences someone waits for one by one,
     * and the rest summed up, so an hour of listening still fits in it.
     */
    private inner class Tally {
        private var n = 0
        private var speech = 0L
        private var work = 0L
        private var slowest = Float.MAX_VALUE
        private var slowestAt = 0

        fun add(i: Int, ms: Long, took: Long, firstAfter: Long, close: Boolean) {
            val times = ms.toFloat() / took
            if (close) note("sentence $i: ${ms} ms of speech in $took ms (${"%.1f".format(times)}x), the first of it after $firstAfter ms; ${beside()}")
            n++; speech += ms; work += took
            if (ms > 1000 && times < slowest) { slowest = times; slowestAt = i }
            if (n < 50) return
            note("$n sentences up to $i: ${speech / 1000} s of speech in ${work / 1000} s (${"%.1f".format(speech.toFloat() / work.coerceAtLeast(1))}x), slowest ${"%.1f".format(slowest)}x at $slowestAt; waits so far $waits, ${waitedMs} ms; ${beside()}")
            n = 0; speech = 0; work = 0; slowest = Float.MAX_VALUE
        }
    }

    /** What else the phone is doing for this app, and how warm it is, for the log. */
    private fun beside(): String {
        val warm = if (Build.VERSION.SDK_INT >= 29) context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0 else 0
        val others = CrashReporter.busyWith().filter { it != "reading aloud" }
        return "beside it: " + others.ifEmpty { listOf("nothing") }.joinToString(", ") + if (warm > 0) ", phone warm ($warm)" else ""
    }

    /** Times the sound ran out in the middle of listening, and for how long in all. */
    @Volatile private var waits = 0
    @Volatile private var waitedMs = 0L

    /** Takes in a sentence's sound as the voice makes it, so it can be heard before it's whole. */
    private inner class Recording(private val i: Int, private val e: Int, louder: Float) : PhononListener {
        private var made: Made? = null
        var firstAfter = 0L
            private set
        /** All the samples the voice made, the quiet around them too. */
        var samples = 0
            private set
        private val t0 = System.currentTimeMillis()
        private val trim = Trim(sampleRate, Voices.gain(_state.value.voice) * louder)
        private val guess = (ListenState.splitWords(pairs[i].first).size * _state.value.let { it.secPerWord * it.speed } * sampleRate).toInt()

        override fun onAudio(samples: FloatArray): Boolean {
            if (e != epoch || !wanted(i) || genJob?.isActive == false) return false
            this.samples += samples.size
            trim.add(samples)
            val ready = trim.ready
            if (ready == 0) return true
            val m = made ?: Made(guess, null).also { firstAfter = System.currentTimeMillis() - t0 }
            // Loudness follows the loudest moment so far, from this sentence or the ones before it.
            val win = sampleRate / 50
            val levels = m.levels.copyOf(ready / win)
            for (w in m.levels.size until levels.size) levels[w] = loudness(trim.sound, w * win, (w + 1) * win)
            m.levels = levels
            loudest = maxOf(loudest * 0.98f, levels.maxOrNull() ?: 0f)
            m.live = trim.sound
            m.speech = maxOf(guess, ready)
            m.ready = ready
            if (made == null) {
                made = m
                this@Listener.made[i] = m
            }
            return true
        }

        /** The whole sentence, once it's all there. */
        fun finished(): Made? = made?.also { it.live = trim.sound; it.ready = trim.ready }

        /** Stopped halfway: what's there is forgotten, and it's made again when it's needed. */
        fun drop() { made?.let { this@Listener.made.remove(i, it) } }
    }

    /** The loudest 20 ms lately, so a sentence that's still being made shows a steady level. */
    @Volatile private var loudest = 0f

    /** The whole sentence is made: adds the pause after it and keeps it in a file instead of in memory. */
    private fun finish(dir: File, e: Int, i: Int, m: Made, gap: Int): Made {
        val speech = m.ready
        val total = speech + gap
        // A voice change clears the cache while a sentence is being made: make the folder again.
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
            clearSleep()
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
        // Taken in one step, so a skip that comes while the last one is picked up is never lost.
        private val seekTo = java.util.concurrent.atomic.AtomicReference<Int?>(null)
        @Volatile var heardOffset = 0
        private lateinit var thread: Thread

        /** From [frame] of the track on, [sentence] is heard, starting [offset] samples into it. */
        private inner class Seg(val frame: Long, val sentence: Int, val offset: Int)

        /** Enough of [m] is there from [at] on to play it to its end while the rest is made. */
        private fun enough(m: Made, at: Int): Boolean {
            if (m.complete) return true
            // Seconds made for each second heard, a little less than measured, to be safe.
            val speed = pace.coerceAtLeast(0.1f) / 1.25f / _state.value.speed
            val rate = sampleRate.toFloat()
            val left = (m.speech - at) / rate
            val have = (m.ready - at) / rate
            return have >= minOf(left, FIRST_SEC) && have >= left - left * speed
        }

        fun start(from: Int) {
            seekTo.set(from)
            thread = Thread({ run() }, "listen-player").apply { start() }
        }

        fun seek(sentence: Int) { seekTo.set(sentence) }

        /** Says what's heard, unless a skip is waiting: then it's already the past. */
        private fun report(sentence: Int, offset: Int, waiting: Boolean = false, ended: Boolean = false) = synchronized(placing) {
            if (seekTo.get() == null) onHeard(sentence, offset, waiting, ended)
        }

        fun stop() {
            stopped = true
            if (::thread.isInitialized) thread.interrupt()
        }

        private fun newTrack(rate: Int): AudioTrack = speechTrack(rate).also { it.speed(_state.value.speed); trackSpeed = _state.value.speed; trackVolume = 1f }

        private var trackSpeed = 1f
        private var trackVolume = 1f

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
            // When the sound ran out in the middle of listening, for the log.
            var dryAt = 0L
            try {
                while (!stopped) {
                    seekTo.getAndSet(null)?.let { s ->
                        track?.let { t -> runCatching { t.pause() }; runCatching { t.flush() }; runCatching { t.release() } }
                        track = null
                        written = 0; segs.clear(); wSentence = s; wOffset = 0; buf = null
                        heardOffset = 0; flowing = false; dryAt = 0L
                        // "End of chapter" means the one gone to.
                        if (stopAt >= 0) stopAt = SleepRules.chapterEnd(_state.value.starts, s)
                        report(s, 0)
                    }
                    val t = track ?: newTrack(sampleRate).also { track = it }
                    _state.value.speed.let { if (it != trackSpeed) { t.speed(it); trackSpeed = it } }
                    if (paused) {
                        if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                        dryAt = 0L
                        Thread.sleep(30)
                        continue
                    }
                    volume.let { if (it != trackVolume) { t.setVolume(it); trackVolume = it } }
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()

                    // What's being heard now.
                    val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val seg = segs.lastOrNull { it.frame <= head }
                    val starving = head >= written
                    // The sleep timer waits for this chapter's last word, then stops before the next one.
                    val stop = stopAt.takeIf { it in 1 until pairs.size } ?: Int.MAX_VALUE
                    if (written > 0 && (wSentence >= stop && starving || seg != null && seg.sentence >= stop)) { endSleep(stop); continue }
                    val m = made[wSentence]
                    if (starving) flowing = false
                    // Nothing to hear until more of the sentence is made.
                    val held = wSentence < pairs.size && starving && (m == null || !enough(m, wOffset))
                    if (held && written > 0 && dryAt == 0L) dryAt = System.currentTimeMillis()
                    if (seg != null && !(held && head == 0L)) {
                        heardOffset = seg.offset + (head - seg.frame).toInt()
                        val ended = wSentence >= pairs.size && starving
                        report(seg.sentence, heardOffset, waiting = held, ended = ended)
                        if (head > 0) asked?.let { q ->
                            asked = null
                            note("first sound ${System.currentTimeMillis() - q.at} ms after ${q.what}, sentence ${seg.sentence} of ${ListenState.splitWords(pairs[seg.sentence].first).size} words")
                        }
                        if (ended) continue
                        if (seg.sentence != lastSentence) {
                            lastSentence = seg.sentence
                            segs.removeAll { it.frame < seg.frame }
                        }
                    } else if (held) report(wSentence, 0, waiting = true)

                    if (wSentence >= minOf(pairs.size, stop)) { Thread.sleep(30); continue }
                    if (m == null || !flowing && !enough(m, wOffset)) { Thread.sleep(15); continue }
                    flowing = true
                    if (dryAt > 0L) {
                        val ms = System.currentTimeMillis() - dryAt
                        dryAt = 0L
                        waits++; waitedMs += ms
                        note("ran out of sound for $ms ms before sentence $wSentence, ${if (wOffset > 0) "partway" else "at its start"}; ${beside()}")
                    }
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
        const val VOICE_ID = "phonon-31m"
        /** Sentences made ahead of the listener. */
        private const val AHEAD = 24
        private const val REST_AFTER_MS = 60_000L
        /** Seconds of a sentence that have to be there before it starts. */
        private const val FIRST_SEC = 0.5f
        /** Cores the voice works on. Two make speech about ten times faster than it plays; more mostly warm the phone. */
        private const val THREADS = 2
        private const val PREF_FAVORITES = "listen_favorites"
        private const val PREF_VOICE = "listen_voice"
        private const val PREF_TONES = "listen_tones"
        /** Long enough to tell how loud a voice usually is. */
        private const val MEASURED = "On the twelfth morning, when the fog lifted and the gulls came back to the rocks, she carried her coffee down the iron stairs and counted the boats."
        private const val PREF_SPEED = "listen_speed"
        private const val PREF_PACE = "listen_pace_phonon"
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

/** Plays at [x] times the speed, with the voice as high as before. */
internal fun AudioTrack.speed(x: Float) {
    runCatching { playbackParams = PlaybackParams().setSpeed(x).setPitch(1f).setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT) }
}

private fun loudness(pcm: FloatArray, from: Int, to: Int): Float {
    var sum = 0.0
    for (k in from until to) sum += pcm[k] * pcm[k]
    return Math.sqrt(sum / (to - from)).toFloat()
}

/** What brings [sound] to the loudness the voices that come with the app play at, going by its louder parts. */
internal fun gainFor(sound: FloatArray, rate: Int): Float {
    val win = rate / 50
    val loud = (0 until sound.size / win).map { w -> var a = 0.0; for (k in w * win until (w + 1) * win) a += sound[k] * sound[k]; a / win }
    val top = loud.maxOrNull() ?: 0.0
    if (top < 1e-6) throw IllegalStateException("it makes no sound")
    val heard = loud.filter { it > top * 0.01 }
    val peak = sound.maxOf { kotlin.math.abs(it) }
    return (0.15 / kotlin.math.sqrt(heard.average())).coerceIn(0.5, minOf(3.0, 1.4 / peak)).toFloat()
}

/**
 * A sentence's sound without the quiet before and after it, filled bit by bit. A pause inside the
 * sentence counts once the voice has gone on after it, so the quiet at the end never does.
 */
internal class Trim(rate: Int, private val gain: Float) {
    private val win = rate / 100
    private val edge = rate / 25 // 40 ms, so no first or last sound is clipped
    private var all = FloatArray(rate * 4)
    private var n = 0
    private var checked = 0
    private var start = -1
    private var last = 0
    /** The sound from the first word on; [ready] samples of it count. */
    @Volatile var sound = FloatArray(0)
        private set
    @Volatile var ready = 0
        private set
    private var copied = 0

    fun add(piece: FloatArray) {
        if (all.size < n + piece.size) all = all.copyOf(maxOf(all.size * 2, n + piece.size))
        for (k in piece.indices) all[n + k] = (piece[k] * gain).coerceIn(-1f, 1f)
        n += piece.size
        var end = -1
        while (checked + win <= n) {
            if (loudness(all, checked, checked + win) >= QUIET) {
                if (start < 0) start = maxOf(0, checked - edge)
                end = checked + win
            }
            checked += win
        }
        if (start < 0) return
        if (sound.size < n - start) sound = sound.copyOf(maxOf(all.size, n - start))
        // Samples already handed over never change, so playing them while more arrive is safe.
        all.copyInto(sound, copied, start + copied, n)
        copied = n - start
        if (end > 0) last = end
        ready = minOf(last + 2 * edge, n) - start
    }

    fun whole(): FloatArray = sound.copyOf(ready)

    private companion object {
        /** Softer than this is quiet, 0 to 1. */
        const val QUIET = 0.004f
    }
}
