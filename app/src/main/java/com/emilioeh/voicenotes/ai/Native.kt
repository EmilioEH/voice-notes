package com.emilioeh.voicenotes.ai

/** Loads libvoicenotes.so (whisper.cpp + llama.cpp + JNI glue) once. */
internal object NativeLib {
    init {
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("loading native library")
        System.loadLibrary("voicenotes")
        val dir = java.io.File(com.emilioeh.voicenotes.VoiceNotesApp.instance.filesDir, "diag").apply { mkdirs() }
        nativeSetLogFile(java.io.File(dir, "native.log").absolutePath)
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

    external fun nativeLoad(modelPath: String, nCtx: Int, threads: Int): Long
    external fun nativeContextSize(handle: Long): Int
    external fun nativeCountTokens(handle: Long, text: ByteArray): Int
    external fun nativeGenerate(
        handle: Long,
        system: ByteArray,
        user: ByteArray,
        maxTokens: Int,
        temperature: Float,
        listener: GenerateListener,
    ): ByteArray?
    external fun nativeLastError(handle: Long): String
    external fun nativeDescription(handle: Long): String
    external fun nativeAbort(handle: Long)
    external fun nativeFree(handle: Long)
}

interface TtsListener {
    /** Audio frames made so far for the current piece of text. */
    fun onFrames(frames: Int)
}

/** On-device voices through llama.cpp's libmtmd (Voice lab). */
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
        listener: TtsListener,
    ): FloatArray?
    /** True for a model that copies a voice from a clip (Qwen3-TTS) instead of shipping voices. */
    external fun nativeClonesVoice(handle: Long): Boolean
    /** Sets the clip to copy (mono PCM at [rate]) and its transcript; an empty clip clears it. */
    external fun nativeSetSpeakerRef(handle: Long, pcm: FloatArray?, rate: Int, text: ByteArray?): Boolean
    external fun nativeLastError(handle: Long): String
    external fun nativeAbort(handle: Long)
    external fun nativeFree(handle: Long)
}
