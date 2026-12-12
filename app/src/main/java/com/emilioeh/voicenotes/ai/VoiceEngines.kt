package com.emilioeh.voicenotes.ai

import com.emilioeh.voicenotes.ai.phonon.PhononTTS
import com.emilioeh.voicenotes.models.ModelInfo
import com.emilioeh.voicenotes.models.PhononVoices
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File

/** Which library runs a Voice lab voice. */
enum class VoiceRuntime { LLAMA, SUPERTONIC, PHONON }

/**
 * A loaded read-aloud voice. Every call happens on the Voice lab's one thread, except [abort],
 * which can come from anywhere.
 */
interface VoiceEngine {
    val sampleRate: Int
    /** Voice presets, the default first. Empty for a model that copies a voice instead. */
    val voices: List<String>
    /** True if the model copies the voice of a clip (see [setReference]). */
    val clonesVoice: Boolean get() = false

    /**
     * Speaks [text], handing [onAudio] mono float PCM at [sampleRate] as it's made (once or in
     * pieces). Returns null when done or stopped, or an error message.
     */
    fun speak(text: String, voice: String, speed: Float, onAudio: (FloatArray) -> Unit): String?

    /** Sets the clip to copy for a cloning model, with its transcript (may be blank). */
    fun setReference(pcm: FloatArray?, rate: Int, transcript: String): Boolean = false

    fun abort()
    fun close()
}

/** Voices that llama.cpp's libmtmd runs: Kokoro, Zonos, Chatterbox, Qwen3-TTS. */
class LlamaVoice private constructor(private val h: Long, private val maxFrames: Int) : VoiceEngine {
    override val sampleRate = TtsNative.nativeSampleRate(h)
    override val voices = TtsNative.nativeVoices(h).toList()
    override val clonesVoice = voices.isEmpty() && TtsNative.nativeClonesVoice(h)

    override fun speak(text: String, voice: String, speed: Float, onAudio: (FloatArray) -> Unit): String? {
        val pcm = TtsNative.nativeGenerate(
            h, text.toByteArray(Charsets.UTF_8), voice, "", speed, 1234, maxFrames,
            object : TtsListener { override fun onFrames(frames: Int) {} },
        ) ?: return TtsNative.nativeLastError(h).ifBlank { null }
        onAudio(pcm)
        return null
    }

    override fun setReference(pcm: FloatArray?, rate: Int, transcript: String) =
        TtsNative.nativeSetSpeakerRef(h, pcm, rate, transcript.takeIf { it.isNotBlank() }?.toByteArray(Charsets.UTF_8))

    override fun abort() = TtsNative.nativeAbort(h)
    override fun close() = TtsNative.nativeFree(h)

    companion object {
        fun load(model: File, mmproj: File, nCtx: Int, threads: Int, maxFrames: Int): VoiceEngine {
            val h = TtsNative.nativeLoad(model.absolutePath, mmproj.absolutePath, nCtx, threads)
            if (h == 0L) throw IllegalStateException(TtsNative.nativeLoadError().ifBlank { "unknown error" })
            return LlamaVoice(h, maxFrames)
        }
    }
}

/** Supertonic 3 through sherpa-onnx. Its voice file holds F1–F5 then M1–M5 (sorted by name). */
class SupertonicVoice(dir: File, threads: Int) : VoiceEngine {
    private val tts = OfflineTts(
        config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = File(dir, "duration_predictor.int8.onnx").path,
                    textEncoder = File(dir, "text_encoder.int8.onnx").path,
                    vectorEstimator = File(dir, "vector_estimator.int8.onnx").path,
                    vocoder = File(dir, "vocoder.int8.onnx").path,
                    ttsJson = File(dir, "tts.json").path,
                    unicodeIndexer = File(dir, "unicode_indexer.bin").path,
                    voiceStyle = File(dir, "voice.bin").path,
                ),
                numThreads = threads,
            ),
        ),
    )
    @Volatile private var stopped = false
    override val sampleRate = tts.sampleRate()
    override val voices: List<String> = (0 until tts.numSpeakers()).map { sid ->
        if (tts.numSpeakers() == 10) (if (sid < 5) "Female ${sid + 1}" else "Male ${sid - 4}") else "Voice ${sid + 1}"
    }

    override fun speak(text: String, voice: String, speed: Float, onAudio: (FloatArray) -> Unit): String? {
        stopped = false
        val sid = voices.indexOf(voice).coerceAtLeast(0)
        val cfg = GenerationConfig(speed = speed, sid = sid, numSteps = 8, extra = mapOf("lang" to "en"))
        return try {
            tts.generateWithConfigAndCallback(text, cfg) { samples ->
                if (stopped) 0 else { onAudio(samples.copyOf()); 1 }
            }
            null
        } catch (e: Exception) {
            if (stopped) null else (e.message ?: e.javaClass.simpleName)
        }
    }

    override fun abort() { stopped = true }
    override fun close() = tts.release()
}

/** Phonon 31M (English) through gradium's libptts_ffi.so, with the lab's voices added by name. */
class PhononVoice(dir: File, threads: Int) : VoiceEngine {
    private val tts: PhononTTS
    @Volatile private var stopped = false
    override val sampleRate = 24_000
    override val voices: List<String>

    init {
        // The library reads its thread count once, before the first model loads.
        runCatching { android.system.Os.setenv("RAYON_NUM_THREADS", threads.coerceIn(1, 8).toString(), false) }
        tts = PhononTTS(dir.path, "en")
        val added = PhononVoices.all.mapNotNull { (name, _) ->
            val f = File(dir, PhononVoices.file(name))
            if (f.exists() && runCatching { tts.addVoice(name, f.path) }.isSuccess) name else null
        }
        voices = added + tts.voices.filter { it !in added }
    }

    override fun speak(text: String, voice: String, speed: Float, onAudio: (FloatArray) -> Unit): String? {
        stopped = false
        return try {
            if (voice.isNotBlank()) tts.setVoice(voice)
            tts.setSeed(1234)
            tts.speak(text) { pcm -> if (stopped) false else { onAudio(pcm); true } }
            null
        } catch (e: Exception) {
            if (stopped) null else (e.message ?: e.javaClass.simpleName)
        }
    }

    override fun abort() { stopped = true }
    override fun close() = tts.close()
}

/** Loads [m] with the library its [spec] names. Throws with a readable message on failure. */
fun loadVoiceEngine(m: ModelInfo, dir: File, mainFile: File, spec: VoiceSpec, threads: Int): VoiceEngine = when (spec.runtime) {
    VoiceRuntime.LLAMA -> LlamaVoice.load(mainFile, File(dir, m.extraFiles.first()), spec.nCtx, threads, spec.maxFrames)
    VoiceRuntime.SUPERTONIC -> SupertonicVoice(dir, threads)
    VoiceRuntime.PHONON -> PhononVoice(dir, threads)
}
