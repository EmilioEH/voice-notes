package com.emilioeh.voicenotes.ai

/** Loads libvoicenotes.so (whisper.cpp + llama.cpp + JNI glue) once. */
internal object NativeLib {
    init {
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("loading native library")
        System.loadLibrary("voicenotes")
        nativeSetLogFile(com.emilioeh.voicenotes.diag.CrashReporter.engineLog.absolutePath)
    }

    external fun nativeSetLogFile(path: String)

    fun ensureLoaded() = Unit
}

interface TranscribeListener {
    fun onProgress(percent: Int)
    fun onSegment(startMs: Long, endMs: Long, text: ByteArray)
}

interface GenerateListener {
    fun onPromptProgress(done: Int, total: Int)
    fun onText(bytes: ByteArray)
}

object WhisperNative {
    init { NativeLib.ensureLoaded() }

    external fun nativeInit(modelPath: String, flashAttn: Boolean): Long
    external fun nativeTranscribe(
        handle: Long,
        pcmPath: String,
        language: String,
        translate: Boolean,
        threads: Int,
        beamSize: Int,
        initialPrompt: ByteArray?,
        listener: TranscribeListener,
    ): Int
    external fun nativeDetectedLanguage(handle: Long): String
    external fun nativeAbort(handle: Long)
    external fun nativeFree(handle: Long)
    external fun nativeSystemInfo(): String
}

object LlamaNative {
    init { NativeLib.ensureLoaded() }

    /** [light] keeps the app's own memory small, for background work; it's about a quarter slower. */
    external fun nativeLoad(modelPath: String, nCtx: Int, threads: Int, light: Boolean): Long
    external fun nativeContextSize(handle: Long): Int
    external fun nativeCountTokens(handle: Long, text: ByteArray): Int
    external fun nativeGenerate(
        handle: Long,
        system: ByteArray,
        user: ByteArray,
        sharedBytes: Int,
        maxTokens: Int,
        temperature: Float,
        listener: GenerateListener,
    ): ByteArray?
    /** Prompt tokens the last generate call continued from instead of reading them again. */
    external fun nativeLastReused(handle: Long): Int
    external fun nativeLastError(handle: Long): String
    external fun nativeDescription(handle: Long): String
    external fun nativeAbort(handle: Long)
    external fun nativeFree(handle: Long)
    /** How many of the phone's cores the model uses from now on, without loading it again. */
    external fun nativeSetThreads(handle: Long, threads: Int)
}

/** Text embeddings through llama.cpp (EmbeddingGemma 2, for connections). */
object EmbedNative {
    init { NativeLib.ensureLoaded() }

    external fun nativeEmbedLoad(modelPath: String, threads: Int): Long
    external fun nativeEmbedSize(handle: Long): Int
    /** One vector per text, [dims] long each, packed one after another; null on failure. */
    external fun nativeEmbed(handle: Long, texts: Array<ByteArray>, dims: Int): FloatArray?
    external fun nativeEmbedLastError(handle: Long): String
    external fun nativeEmbedAbort(handle: Long)
    external fun nativeEmbedFree(handle: Long)
}

interface TtsListener {
    /** Audio frames made so far for the current piece of text. */
    fun onFrames(frames: Int) {}

    /**
     * When asked for windows: the next [samples] of about [total] in all. Called on the thread that
     * makes the sound, which goes on once this returns. False stops the sentence.
     */
    fun onAudio(samples: FloatArray, total: Int): Boolean = true
}

/** On-device read-aloud voices through llama.cpp's libmtmd (Kokoro). */
object TtsNative {
    init { NativeLib.ensureLoaded() }

    external fun nativeLoad(modelPath: String, mmprojPath: String, nCtx: Int, threads: Int): Long
    external fun nativeLoadError(): String
    external fun nativeSampleRate(handle: Long): Int
    external fun nativeVoices(handle: Long): Array<String>
    external fun nativeGenerate(
        handle: Long,
        text: ByteArray,
        voice: String,
        lang: String,
        speed: Float,
        seed: Int,
        maxFrames: Int,
        /** With [window] above 0 the sound goes to [TtsListener.onAudio] a window at a time, in frames of 25 ms. */
        firstWindow: Int,
        window: Int,
        listener: TtsListener,
    ): FloatArray?
    /** True for a model that copies a voice from a clip instead of shipping voices. */
    external fun nativeClonesVoice(handle: Long): Boolean
    /** Sets the clip to copy (mono PCM at [rate]) and its transcript; an empty clip clears it. */
    external fun nativeSetSpeakerRef(handle: Long, pcm: FloatArray?, rate: Int, text: ByteArray?): Boolean
    external fun nativeLastError(handle: Long): String
    external fun nativeAbort(handle: Long)
    external fun nativeFree(handle: Long)
}
