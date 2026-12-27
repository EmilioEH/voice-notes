package com.emilioeh.voicenotes.ai

import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.data.Segment

/** Keeps one Whisper model loaded and runs transcriptions with it. */
class WhisperEngine {
    private var handle = 0L
    private var loadedPath: String? = null

    @Synchronized
    fun load(path: String) {
        if (handle != 0L && loadedPath == path) return
        release()
        val h = WhisperNative.nativeInit(path, true)
        check(h != 0L) { "The speech model could not be loaded. It may be damaged; try deleting and downloading it again." }
        handle = h
        loadedPath = path
    }

    /**
     * Transcribes a 16 kHz float32 PCM file. Returns the segments and the detected language,
     * or null if cancelled.
     */
    fun transcribe(
        pcmPath: String,
        language: String,
        threads: Int,
        beamSize: Int,
        progressCb: (Int) -> Unit,
        segmentCb: (Segment) -> Unit,
    ): Pair<List<Segment>, String>? {
        val h = handle
        check(h != 0L) { "No speech model loaded" }
        val segments = mutableListOf<Segment>()
        val ret = WhisperNative.nativeTranscribe(
            h, pcmPath, language, false, threads, beamSize, null,
            object : TranscribeListener {
                override fun onProgress(percent: Int) = progressCb(percent)
                override fun onSegment(startMs: Long, endMs: Long, text: ByteArray) {
                    val s = Segment(startMs, endMs, String(text, Charsets.UTF_8).trim())
                    if (s.text.isNotEmpty()) {
                        segments += s
                        segmentCb(s)
                    }
                }
            },
        )
        return when {
            ret == 1 -> null
            ret != 0 -> throw IllegalStateException("Transcription failed (code $ret)")
            else -> segments to WhisperNative.nativeDetectedLanguage(h)
        }
    }

    fun abort() {
        val h = handle
        if (h != 0L) WhisperNative.nativeAbort(h)
    }

    @Synchronized
    fun release() {
        if (handle != 0L) WhisperNative.nativeFree(handle)
        handle = 0L
        loadedPath = null
    }
}

/**
 * Only one large language model may be in the phone's memory at once. The app has two engines that can hold
 * one, the job engine (notes, recaps, folder names, links) and the listening engine (its answers),
 * and two at once can make Android close the app. Each engine takes this gate before it loads a
 * model and gives it back when it frees it, so the second one waits until the first is done.
 */
object BigModel {
    private val gate = java.util.concurrent.Semaphore(1, true)
    @Volatile var holder: String? = null
        private set

    /** A page is being read aloud: large models rest, so the voice never runs out of the phone's power. */
    @Volatile var reading = false

    /** Waits until nothing is read aloud; false if [giveUp] says to stop waiting first. */
    fun waitForQuiet(who: String, giveUp: () -> Boolean, onWait: () -> Unit = {}): Boolean {
        if (!reading) return true
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("$who rests while a page is read aloud")
        onWait()
        while (reading) {
            if (giveUp()) return false
            Thread.sleep(250)
        }
        return true
    }

    /** Waits for the gate; false if [giveUp] says to stop waiting first. */
    fun acquire(who: String, giveUp: () -> Boolean, onWait: () -> Unit): Boolean {
        if (gate.tryAcquire()) { holder = who; return true }
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("$who waits for ${holder ?: "another"} to free its model")
        onWait()
        while (!gate.tryAcquire(250, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            if (giveUp()) return false
        }
        holder = who
        return true
    }

    fun release(who: String) {
        if (holder != who) return
        holder = null
        gate.release()
    }
}

/** Keeps one language model loaded and generates text with it. [name] says which engine holds the gate. */
class LlamaEngine(private val name: String) {
    private var handle = 0L
    private var loadedKey: String? = null
    @Volatile private var holdsGate = false

    /** Checked while waiting for the other engine to free its model: true stops the wait. */
    @Volatile var giveUp: () -> Boolean = { false }
    /** Called once when a load has to wait for the other engine. */
    @Volatile var onWait: () -> Unit = {}

    /** Thrown by [load] when [giveUp] said to stop waiting for the other engine. */
    class GaveUp : IllegalStateException("Stopped while waiting for the other model to be freed")

    @Volatile var cancelled = false
        private set

    /** [light] is for background work: slower, and with little memory of its own, so Android lets the app be. */
    fun load(path: String, contextSize: Int, threads: Int, light: Boolean = false) {
        val key = "$path|$contextSize|$threads|$light"
        synchronized(this) {
            if (handle != 0L && loadedKey == key) return
            // Switching models keeps the gate: this engine still holds the only large model.
            freeModel()
        }
        if (name != LISTENING && !BigModel.waitForQuiet(name, giveUp, onWait)) throw GaveUp()
        if (!holdsGate) {
            if (!BigModel.acquire(name, giveUp, onWait)) throw GaveUp()
            holdsGate = true
        }
        synchronized(this) {
            // Noted before it loads: loading is when memory runs short.
            CrashReporter.now { copy(model = path.substringAfterLast('/')) }
            val h = LlamaNative.nativeLoad(path, contextSize, threads, light)
            if (h == 0L) {
                CrashReporter.now { copy(model = null) }
                holdsGate = false
                BigModel.release(name)
                error("The language model could not be loaded. It may be damaged, too large for the phone's memory, or a format this app doesn't support yet.")
            }
            handle = h
            loadedKey = key
        }
    }

    /** Lets a page being read aloud have the phone. The listening engine answers questions, and then the page is paused. */
    private fun rest() {
        if (name != LISTENING) BigModel.waitForQuiet(name, { cancelled || giveUp() })
    }

    val contextSize: Int get() = if (handle != 0L) LlamaNative.nativeContextSize(handle) else 0

    fun countTokens(text: String): Int =
        if (handle != 0L) LlamaNative.nativeCountTokens(handle, text.toByteArray(Charsets.UTF_8)) else text.length / 4

    /**
     * Generates a reply. Returns null if cancelled.
     *
     * [shared] is a start of [user] that the next calls will start with too, like a transcript that
     * several questions are asked about. The model reads it once: a later call with the same start
     * continues from it instead of reading it again.
     */
    fun generate(
        system: String,
        user: String,
        maxTokens: Int,
        temperature: Float,
        promptCb: (Int, Int) -> Unit,
        textCb: (String) -> Unit,
        shared: String? = null,
    ): String? {
        val h = handle
        check(h != 0L) { "No language model loaded" }
        cancelled = false
        val sharedBytes = if (shared != null && shared.isNotEmpty() && user.startsWith(shared) && user.length > shared.length)
            shared.toByteArray(Charsets.UTF_8).size else 0
        val out = LlamaNative.nativeGenerate(
            h,
            system.toByteArray(Charsets.UTF_8),
            user.toByteArray(Charsets.UTF_8),
            sharedBytes,
            maxTokens,
            temperature,
            object : GenerateListener {
                override fun onPromptProgress(done: Int, total: Int) { promptCb(done, total); rest() }
                override fun onText(bytes: ByteArray) { textCb(String(bytes, Charsets.UTF_8)); rest() }
            },
        ) ?: throw IllegalStateException(LlamaNative.nativeLastError(h).ifBlank { "Generation failed" })
        if (cancelled) return null
        return String(out, Charsets.UTF_8)
    }

    /** Prompt tokens the last [generate] continued from instead of reading them again. */
    val lastReused: Int get() = if (handle != 0L) LlamaNative.nativeLastReused(handle) else 0

    /** Uses [threads] cores from now on, without loading the model again. */
    @Synchronized
    fun setThreads(threads: Int) {
        val h = handle
        if (h != 0L && threads > 0) LlamaNative.nativeSetThreads(h, threads)
    }

    fun abort() {
        cancelled = true
        val h = handle
        if (h != 0L) LlamaNative.nativeAbort(h)
    }

    private fun freeModel() {
        if (handle != 0L) {
            LlamaNative.nativeFree(handle)
            CrashReporter.now { copy(model = null) }
        }
        handle = 0L
        loadedKey = null
    }

    /** Frees the model and gives the gate back, so the other engine can load one. */
    @Synchronized
    fun release() {
        freeModel()
        if (holdsGate) {
            holdsGate = false
            BigModel.release(name)
        }
    }

    companion object {
        /** The engine that answers questions about what's being heard. */
        const val LISTENING = "listening"
    }
}
