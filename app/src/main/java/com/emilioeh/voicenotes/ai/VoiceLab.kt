package com.emilioeh.voicenotes.ai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.models.ModelInfo
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.models.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue

/** How each Voice lab voice is run. */
data class VoiceSpec(
    val modelId: String,
    val runtime: VoiceRuntime = VoiceRuntime.LLAMA,
    val nCtx: Int = 2048,
    /** Longest piece of text read in one go; longer text is split at sentence ends. */
    val chunkChars: Int = 400,
    /** Offers the script step (tone, pace, pauses per sentence from the summary model). */
    val script: Boolean = false,
    /** Cap on audio frames per piece (0 = the model's own limit). llama.cpp voices only. */
    val maxFrames: Int = 0,
    val speedControl: Boolean = false,
    val tags: Boolean = false,
    /** Too slow to play live: make the whole reading first, then play it from the take. */
    val ahead: Boolean = false,
)

object VoiceSpecs {
    val all = listOf(
        VoiceSpec("kokoro-82m", nCtx = 2048, chunkChars = 400, speedControl = true, script = true),
        VoiceSpec("phonon-31m", runtime = VoiceRuntime.PHONON, chunkChars = 400),
        VoiceSpec("supertonic-3", runtime = VoiceRuntime.SUPERTONIC, chunkChars = 400, speedControl = true),
        // 12 frames a second: 900 frames is 75 seconds of speech per piece.
        VoiceSpec("qwen3-tts-06b", nCtx = 4096, chunkChars = 300, maxFrames = 900),
        // 46 ms frames: 1500 frames is about 70 seconds of speech per piece.
        VoiceSpec("fish-s2-pro", nCtx = 4096, chunkChars = 300, maxFrames = 1500, ahead = true),
        // 15 frames a second: 900 frames is a minute of speech per piece.
        VoiceSpec("zonos3-mini", nCtx = 4096, chunkChars = 400, maxFrames = 900, speedControl = true),
        // 25 frames a second: 1500 frames is a minute.
        VoiceSpec("chatterbox-turbo", nCtx = 2048, chunkChars = 220, maxFrames = 1500, tags = true),
    )
    fun of(id: String) = all.first { it.modelId == id }
}

/** One reading, kept so it can be played again, compared, or copied by a cloning voice. */
data class VoiceTake(
    val id: Long,
    val modelId: String,
    val voiceName: String,
    val preset: String,
    val speed: Float,
    val tagged: Boolean,
    val passage: String,
    val file: File,
    val sampleRate: Int,
    val audioSeconds: Double,
    val generateSeconds: Double,
    val firstAudioSeconds: Double,
    /** Each piece of text read, with the sample where its audio ends. */
    val pieces: List<Pair<String, Long>> = emptyList(),
    /** For a cloning voice: the take whose voice it copied, if any. */
    val copied: String? = null,
    /** Read with the script step (tone, pace and pauses marked by the summary model). */
    val scripted: Boolean = false,
) {
    /** Above 1 means it makes speech faster than it plays. */
    val speedFactor: Double get() = if (generateSeconds > 0) audioSeconds / generateSeconds else 0.0
    val label: String get() = voiceName + " · " + prettyVoiceName(preset) + (if (scripted) " · script" else "")
}

/** "Savannah_en-American_F_1" -> "Savannah (en-American, F)"; Kokoro's "af_heart" -> "Heart (af)". */
fun prettyVoiceName(v: String): String {
    val parts = v.split('_')
    return when {
        parts.size >= 3 && parts[1].contains('-') -> "${parts[0]} (${parts[1]}, ${parts[2]})"
        parts.size == 2 && parts[0].length == 2 -> "${parts[1].replaceFirstChar { it.uppercase() }} (${parts[0]})"
        else -> v
    }
}

data class VoiceLabState(
    val loadedId: String? = null,
    val loading: Boolean = false,
    val loadSeconds: Double? = null,
    val voices: List<String> = emptyList(),
    /** The loaded model copies a voice from a take instead of having its own. */
    val clonesVoice: Boolean = false,
    val sampleRate: Int = 0,
    val reading: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    /** Pieces done / total while reading. */
    val piece: Int = 0,
    val pieces: Int = 0,
    val takes: List<VoiceTake> = emptyList(),
    val playingTake: Long? = null,
    /** The script of the last scripted reading, to show how each sentence was marked. */
    val script: List<VoiceScript.Line> = emptyList(),
)

/**
 * Runs the on-device voices for the Voice lab. One voice is loaded at a time, and every
 * native call happens on a single thread, because a loaded voice isn't thread safe.
 */
class VoiceLab(private val context: Context, private val models: ModelManager, private val settings: Settings) {

    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "voice-lab").apply { priority = Thread.MAX_PRIORITY } }
        .asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val player = PcmPlayer()
    @Volatile private var engine: VoiceEngine? = null
    private val director = LlamaEngine()
    private var job: Job? = null
    private val takesDir = File(context.cacheDir, "voice-lab").apply { mkdirs() }

    private val _state = MutableStateFlow(VoiceLabState())
    val state: StateFlow<VoiceLabState> = _state.asStateFlow()

    init {
        // Takes from an earlier visit are only cache; start clean.
        takesDir.listFiles()?.forEach { it.delete() }
    }

    fun load(m: ModelInfo) {
        if (_state.value.loadedId == m.id && engine != null) return
        stop()
        job = scope.launch {
            _state.update { it.copy(loading = true, error = null, status = "Loading ${m.name}…", voices = emptyList(), clonesVoice = false) }
            freeLoaded()
            val spec = VoiceSpecs.of(m.id)
            val t0 = SystemClock.elapsedRealtime()
            val e = try {
                loadVoiceEngine(m, models.dir(m), models.file(m), spec, settings.current.threads)
            } catch (t: Throwable) {
                _state.update {
                    it.copy(loading = false, loadedId = null, status = null,
                        error = "${m.name} couldn't load: ${t.message?.ifBlank { null } ?: t.javaClass.simpleName}")
                }
                return@launch
            }
            val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
            engine = e
            _state.update {
                it.copy(
                    loading = false, loadedId = m.id, loadSeconds = secs, status = null,
                    voices = e.voices, clonesVoice = e.clonesVoice, sampleRate = e.sampleRate,
                )
            }
        }
    }

    /**
     * Reads [text] aloud with the loaded voice, playing audio as soon as it's made. [preset] is a
     * voice name, or for a cloning voice the id of the take to copy ("" for none).
     */
    fun read(m: ModelInfo, text: String, preset: String, speed: Float, tagged: Boolean, scripted: Boolean = false) {
        val e = engine
        if (e == null || _state.value.loadedId != m.id) return
        stop()
        val spec = VoiceSpecs.of(m.id)
        if (scripted && spec.script) {
            readScripted(m, e, text, preset, speed)
            return
        }
        val pieces = splitText(text, spec.chunkChars)
        if (pieces.isEmpty()) return
        val copyFrom = if (e.clonesVoice) _state.value.takes.firstOrNull { it.id.toString() == preset } else null
        job = scope.launch {
            val rate = e.sampleRate
            val take = File(takesDir, "take-${System.currentTimeMillis()}.f32")
            _state.update { it.copy(reading = true, error = null, piece = 0, pieces = pieces.size, status = "Making the first piece…", playingTake = null) }
            var failed: String? = null
            if (e.clonesVoice) {
                _state.update { it.copy(status = if (copyFrom != null) "Listening to ${copyFrom.label}…" else "Making the first piece…") }
                val ok = if (copyFrom != null) referenceOf(copyFrom).let { (pcm, said) -> e.setReference(pcm, copyFrom.sampleRate, said) }
                else e.setReference(null, 0, "")
                if (!ok) failed = "Couldn't use ${copyFrom?.label ?: "the clip"} as the voice to copy."
            }
            if (!spec.ahead) player.start(rate)
            val t0 = SystemClock.elapsedRealtime()
            var first = -1.0
            var samples = 0L
            val ends = mutableListOf<Pair<String, Long>>()
            if (failed == null) DataOutputStream(take.outputStream().buffered()).use { out ->
                for ((i, piece) in pieces.withIndex()) {
                    if (!isActive) break
                    _state.update {
                        it.copy(piece = i, status =
                            if (spec.ahead) "Making piece ${i + 1} of ${pieces.size} ahead of time · ${"%.0f".format(samples.toDouble() / rate)} s of audio in ${"%.0f".format((SystemClock.elapsedRealtime() - t0) / 1000.0)} s"
                            else "Making piece ${i + 1} of ${pieces.size}…")
                    }
                    val err = e.speak(piece, if (e.clonesVoice) "" else preset, if (spec.speedControl) speed else 1f) { pcm ->
                        if (first < 0) first = (SystemClock.elapsedRealtime() - t0) / 1000.0
                        if (isActive && !spec.ahead) player.enqueue(pcm)
                        for (x in pcm) out.writeFloat(x)
                        samples += pcm.size
                    }
                    if (err != null) {
                        if (isActive) failed = err
                        break
                    }
                    if (!isActive) break
                    ends += piece to samples
                }
            }
            val gen = (SystemClock.elapsedRealtime() - t0) / 1000.0
            if (samples > 0) {
                val t = VoiceTake(
                    id = System.currentTimeMillis(), modelId = m.id, voiceName = m.name,
                    preset = if (e.clonesVoice) (copyFrom?.let { "copying ${it.label}" } ?: "no voice to copy") else preset.ifBlank { "default" },
                    speed = if (spec.speedControl) speed else 1f, tagged = tagged, passage = text.take(60),
                    file = take, sampleRate = rate, audioSeconds = samples.toDouble() / rate,
                    generateSeconds = gen, firstAudioSeconds = first, pieces = ends,
                    copied = copyFrom?.label,
                )
                _state.update { it.copy(takes = listOf(t) + it.takes) }
            } else take.delete()
            _state.update { it.copy(reading = false, status = null, error = failed, pieces = 0) }
        }
    }

    /**
     * Reads with the script step: the summary model marks every sentence, then the voice reads
     * each one at its own speed and blend, with the marked pause after it.
     */
    private fun readScripted(m: ModelInfo, e: VoiceEngine, text: String, preset: String, speed: Float) {
        val sentences = VoiceScript.sentences(text)
        if (sentences.isEmpty()) return
        val llm = models.selected(ModelKind.LLM)
        if (llm == null) {
            _state.update { it.copy(error = "The script step needs a summary model. Download one in Models, Summaries tab.") }
            return
        }
        job = scope.launch {
            val rate = e.sampleRate
            val take = File(takesDir, "take-${System.currentTimeMillis()}.f32")
            _state.update { it.copy(reading = true, error = null, piece = 0, pieces = 0, status = "Loading ${llm.name} to write the script…", playingTake = null, script = emptyList()) }
            val t0 = SystemClock.elapsedRealtime()
            val script = try {
                director.load(models.file(llm).absolutePath, 4096, settings.current.threads)
                if (!isActive) return@launch
                VoiceScript.write(director, sentences) { done, total ->
                    _state.update { it.copy(status = if (total > 1) "Writing the script (${done + 1} of $total)…" else "Writing the script…") }
                }
            } catch (t: Throwable) {
                _state.update { it.copy(reading = false, status = null, error = "The script step failed: ${t.message ?: t.javaClass.simpleName}") }
                return@launch
            } finally {
                director.release() // don't keep two models in memory while reading
            }
            if (script == null || !isActive) {
                _state.update { it.copy(reading = false, status = null) }
                return@launch
            }
            val scriptSeconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
            _state.update { it.copy(script = script, pieces = script.size, status = "Script ready in ${"%.0f".format(scriptSeconds)} s, reading…") }

            player.start(rate)
            val t1 = SystemClock.elapsedRealtime()
            var first = -1.0
            var samples = 0L
            var failed: String? = null
            val ends = mutableListOf<Pair<String, Long>>()
            DataOutputStream(take.outputStream().buffered()).use { out ->
                for ((i, line) in script.withIndex()) {
                    if (!isActive) break
                    _state.update { it.copy(piece = i) }
                    val voice = VoiceScript.kokoroVoice(preset, line.tone, e.voices)
                    val err = e.speak(VoiceScript.spoken(line), voice, VoiceScript.speed(line, speed)) { pcm ->
                        if (first < 0) first = (SystemClock.elapsedRealtime() - t1) / 1000.0
                        if (isActive) player.enqueue(pcm)
                        for (x in pcm) out.writeFloat(x)
                        samples += pcm.size
                    }
                    if (err != null) {
                        if (isActive) failed = err
                        break
                    }
                    if (!isActive) break
                    val gap = FloatArray(rate * line.pause.ms / 1000)
                    if (isActive) player.enqueue(gap)
                    for (x in gap) out.writeFloat(x)
                    samples += gap.size
                    ends += line.text to samples
                }
            }
            val gen = (SystemClock.elapsedRealtime() - t1) / 1000.0 + scriptSeconds
            if (samples > 0) {
                val t = VoiceTake(
                    id = System.currentTimeMillis(), modelId = m.id, voiceName = m.name,
                    preset = preset.ifBlank { "default" }, speed = speed, tagged = false, passage = text.take(60),
                    file = take, sampleRate = rate, audioSeconds = samples.toDouble() / rate,
                    generateSeconds = gen, firstAudioSeconds = first + scriptSeconds, pieces = ends, scripted = true,
                )
                _state.update { it.copy(takes = listOf(t) + it.takes) }
            } else take.delete()
            _state.update { it.copy(reading = false, status = null, error = failed, pieces = 0) }
        }
    }

    /**
     * The start of a take to copy, with what it says: whole pieces up to about 20 seconds, so the
     * transcript matches. If even the first piece is longer, 12 seconds with no transcript.
     */
    private fun referenceOf(t: VoiceTake): Pair<FloatArray, String> {
        val maxSamples = 20L * t.sampleRate
        val whole = t.pieces.takeWhile { it.second <= maxSamples }
        val (n, said) = if (whole.isNotEmpty()) whole.last().second to whole.joinToString(" ") { it.first }
        else minOf(12L * t.sampleRate, t.file.length() / 4) to ""
        val pcm = FloatArray(n.toInt())
        DataInputStream(t.file.inputStream().buffered()).use { inp -> for (i in pcm.indices) pcm[i] = inp.readFloat() }
        return pcm to said
    }

    /** Plays a saved take again. */
    fun play(t: VoiceTake) {
        stop()
        job = scope.launch {
            _state.update { it.copy(playingTake = t.id) }
            player.start(t.sampleRate)
            DataInputStream(t.file.inputStream().buffered()).use { inp ->
                val n = (t.file.length() / 4).toInt()
                var left = n
                while (left > 0 && isActive) {
                    val buf = FloatArray(minOf(left, t.sampleRate))
                    for (i in buf.indices) buf[i] = inp.readFloat()
                    player.enqueue(buf)
                    left -= buf.size
                }
            }
            player.awaitDrained()
            _state.update { it.copy(playingTake = null) }
        }
    }

    fun stop() {
        engine?.abort()
        director.abort()
        job?.cancel()
        job = null
        player.stop()
        _state.update { it.copy(reading = false, status = null, playingTake = null, pieces = 0) }
    }

    /** Frees the loaded voice, e.g. when leaving the lab or deleting the model. */
    fun unload() {
        stop()
        scope.launch {
            freeLoaded()
            _state.update { it.copy(loadedId = null, voices = emptyList(), clonesVoice = false, loadSeconds = null) }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private fun freeLoaded() {
        val e = engine
        engine = null
        runCatching { e?.close() }
    }


    companion object {
        /** Splits text into pieces of at most [max] characters, at sentence ends where it can. */
        fun splitText(text: String, max: Int): List<String> {
            val sentences = Regex("""(?<=[.!?…])\s+|\n+""").split(text.trim()).map { it.trim() }.filter { it.isNotEmpty() }
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            fun flush() { if (cur.isNotBlank()) out += cur.toString().trim(); cur.clear() }
            for (s in sentences) {
                if (s.length > max) {
                    flush()
                    // A very long sentence: break it at commas, then spaces.
                    var rest = s
                    while (rest.length > max) {
                        val cut = rest.lastIndexOf(", ", max).takeIf { it > max / 2 }?.plus(1)
                            ?: rest.lastIndexOf(' ', max).takeIf { it > 0 } ?: max
                        out += rest.substring(0, cut).trim()
                        rest = rest.substring(cut).trim()
                    }
                    if (rest.isNotEmpty()) cur.append(rest)
                    continue
                }
                if (cur.length + s.length + 1 > max) flush()
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(s)
            }
            flush()
            return out
        }
    }
}

/** Streams mono float PCM to the speaker from its own thread, so making audio never waits on playback. */
class PcmPlayer {
    /**
     * One playback run. The writer thread owns the AudioTrack: only it writes and only it
     * releases, so stop() can never free the track while a write() is still running
     * (that was the "Unable to retrieve AudioTrack pointer for write()" crash in 0.1.13).
     */
    private class Session(val track: AudioTrack) {
        val queue = LinkedBlockingQueue<FloatArray>()
        @Volatile var stopped = false
        @Volatile var pending = 0
        lateinit var thread: Thread
    }

    @Volatile private var session: Session? = null

    fun start(sampleRate: Int) {
        stop()
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, sampleRate * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        val s = Session(t)
        s.thread = Thread({
            try {
                t.play()
                while (!s.stopped) {
                    val buf = s.queue.take()
                    var off = 0
                    while (off < buf.size && !s.stopped) {
                        val n = t.write(buf, off, buf.size - off, AudioTrack.WRITE_BLOCKING)
                        if (n <= 0) { s.stopped = true; break }
                        off += n
                    }
                    synchronized(s) { s.pending -= 1 }
                }
            } catch (_: InterruptedException) {
            } catch (e: Throwable) {
                // Never let playback take the app down; the reading just stops.
                android.util.Log.w("VoiceLab", "playback stopped: $e")
            } finally {
                s.stopped = true
                synchronized(s) { s.pending = 0 }
                runCatching { t.pause() }
                runCatching { t.flush() }
                runCatching { t.release() }
            }
        }, "voice-lab-player")
        session = s
        s.thread.start()
    }

    fun enqueue(pcm: FloatArray) {
        val s = session ?: return
        if (s.stopped) return
        synchronized(s) { s.pending += 1 }
        s.queue.put(pcm)
    }

    /** Waits until everything queued has been handed to the speaker. */
    fun awaitDrained() {
        val s = session ?: return
        while (synchronized(s) { s.pending } > 0 && s.thread.isAlive && !s.stopped) Thread.sleep(50)
        if (!s.stopped) Thread.sleep(300) // let the last buffer play out
    }

    fun stop() {
        val s = session ?: return
        session = null
        s.stopped = true
        s.queue.clear()
        // pause() makes a blocking write() return early; the writer then releases the track.
        runCatching { s.track.pause() }
        s.thread.interrupt()
        if (Thread.currentThread() !== s.thread) runCatching { s.thread.join(1000) }
    }
}
