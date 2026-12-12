package com.emilioeh.voicenotes.ai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.models.ModelInfo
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
    val nCtx: Int,
    /** Longest piece of text read in one go; longer text is split at sentence ends. */
    val chunkChars: Int,
    /** Cap on audio frames per piece (0 = the model's own limit). */
    val maxFrames: Int,
    val speedControl: Boolean,
    val tags: Boolean,
)

object VoiceSpecs {
    val all = listOf(
        // 15 frames a second: 900 frames is a minute of speech per piece.
        VoiceSpec("zonos3-mini", nCtx = 4096, chunkChars = 400, maxFrames = 900, speedControl = true, tags = false),
        VoiceSpec("kokoro-82m", nCtx = 2048, chunkChars = 400, maxFrames = 0, speedControl = true, tags = false),
        // 25 frames a second: 1500 frames is a minute.
        VoiceSpec("chatterbox-turbo", nCtx = 2048, chunkChars = 220, maxFrames = 1500, speedControl = false, tags = true),
    )
    fun of(id: String) = all.first { it.modelId == id }
}

/** One reading, kept so it can be played again and compared. */
data class VoiceTake(
    val id: Long,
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
) {
    /** Above 1 means it makes speech faster than it plays. */
    val speedFactor: Double get() = if (generateSeconds > 0) audioSeconds / generateSeconds else 0.0
}

data class VoiceLabState(
    val loadedId: String? = null,
    val loading: Boolean = false,
    val loadSeconds: Double? = null,
    val voices: List<String> = emptyList(),
    val sampleRate: Int = 0,
    val reading: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    /** Pieces done / total while reading. */
    val piece: Int = 0,
    val pieces: Int = 0,
    val takes: List<VoiceTake> = emptyList(),
    val playingTake: Long? = null,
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
    private var handle = 0L
    private var job: Job? = null
    private val takesDir = File(context.cacheDir, "voice-lab").apply { mkdirs() }

    private val _state = MutableStateFlow(VoiceLabState())
    val state: StateFlow<VoiceLabState> = _state.asStateFlow()

    init {
        // Takes from an earlier visit are only cache; start clean.
        takesDir.listFiles()?.forEach { it.delete() }
    }

    fun load(m: ModelInfo) {
        if (_state.value.loadedId == m.id && handle != 0L) return
        stop()
        job = scope.launch {
            _state.update { it.copy(loading = true, error = null, status = "Loading ${m.name}…", voices = emptyList()) }
            freeLoaded()
            val spec = VoiceSpecs.of(m.id)
            val mmproj = File(models.dir(m), m.extraFiles.first())
            val t0 = SystemClock.elapsedRealtime()
            val h = TtsNative.nativeLoad(models.file(m).absolutePath, mmproj.absolutePath, spec.nCtx, settings.current.threads)
            val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
            if (h == 0L) {
                _state.update {
                    it.copy(loading = false, loadedId = null, status = null,
                        error = "${m.name} couldn't load: ${TtsNative.nativeLoadError().ifBlank { "unknown error" }}")
                }
                return@launch
            }
            handle = h
            _state.update {
                it.copy(
                    loading = false, loadedId = m.id, loadSeconds = secs, status = null,
                    voices = TtsNative.nativeVoices(h).toList(), sampleRate = TtsNative.nativeSampleRate(h),
                )
            }
        }
    }

    /** Reads [text] aloud with the loaded voice, playing each piece as soon as it's made. */
    fun read(m: ModelInfo, text: String, preset: String, speed: Float, tagged: Boolean) {
        val h = handle
        if (h == 0L || _state.value.loadedId != m.id) return
        stop()
        val spec = VoiceSpecs.of(m.id)
        val pieces = splitText(text, spec.chunkChars)
        if (pieces.isEmpty()) return
        job = scope.launch {
            val rate = TtsNative.nativeSampleRate(h)
            val take = File(takesDir, "take-${System.currentTimeMillis()}.f32")
            _state.update { it.copy(reading = true, error = null, piece = 0, pieces = pieces.size, status = "Making the first piece…", playingTake = null) }
            player.start(rate)
            val t0 = SystemClock.elapsedRealtime()
            var first = -1.0
            var samples = 0L
            var failed: String? = null
            DataOutputStream(take.outputStream().buffered()).use { out ->
                for ((i, piece) in pieces.withIndex()) {
                    if (!isActive) break
                    _state.update { it.copy(piece = i, status = "Making piece ${i + 1} of ${pieces.size}…") }
                    val pcm = TtsNative.nativeGenerate(
                        h, piece.toByteArray(Charsets.UTF_8), preset, "",
                        if (spec.speedControl) speed else 1f, 1234, spec.maxFrames,
                        object : TtsListener { override fun onFrames(frames: Int) {} },
                    )
                    if (pcm == null) {
                        val err = TtsNative.nativeLastError(h)
                        if (err.isNotBlank() && isActive) failed = err
                        break
                    }
                    if (first < 0) first = (SystemClock.elapsedRealtime() - t0) / 1000.0
                    player.enqueue(pcm)
                    for (s in pcm) out.writeFloat(s)
                    samples += pcm.size
                }
            }
            val gen = (SystemClock.elapsedRealtime() - t0) / 1000.0
            if (samples > 0) {
                val t = VoiceTake(
                    id = System.currentTimeMillis(), voiceName = m.name, preset = preset.ifBlank { "default" },
                    speed = if (spec.speedControl) speed else 1f, tagged = tagged, passage = text.take(60),
                    file = take, sampleRate = rate, audioSeconds = samples.toDouble() / rate,
                    generateSeconds = gen, firstAudioSeconds = first,
                )
                _state.update { it.copy(takes = listOf(t) + it.takes) }
            } else take.delete()
            _state.update { it.copy(reading = false, status = null, error = failed, pieces = 0) }
        }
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
        val h = handle
        if (h != 0L) TtsNative.nativeAbort(h)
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
            _state.update { it.copy(loadedId = null, voices = emptyList(), loadSeconds = null) }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private fun freeLoaded() {
        val h = handle
        handle = 0L
        if (h != 0L) TtsNative.nativeFree(h)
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
    private val queue = LinkedBlockingQueue<FloatArray>()
    @Volatile private var track: AudioTrack? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var pending = 0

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
        track = t
        t.play()
        thread = Thread({
            try {
                while (!Thread.currentThread().isInterrupted) {
                    val buf = queue.take()
                    var off = 0
                    while (off < buf.size) {
                        val n = t.write(buf, off, buf.size - off, AudioTrack.WRITE_BLOCKING)
                        if (n <= 0) return@Thread
                        off += n
                    }
                    synchronized(this) { pending -= 1 }
                }
            } catch (_: InterruptedException) {
            }
        }, "voice-lab-player").apply { start() }
    }

    fun enqueue(pcm: FloatArray) {
        synchronized(this) { pending += 1 }
        queue.put(pcm)
    }

    /** Waits until everything queued has been handed to the speaker. */
    fun awaitDrained() {
        while (synchronized(this) { pending } > 0 && thread?.isAlive == true) Thread.sleep(50)
        Thread.sleep(300) // let the last buffer play out
    }

    fun stop() {
        thread?.interrupt()
        thread = null
        queue.clear()
        synchronized(this) { pending = 0 }
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        track = null
    }
}
