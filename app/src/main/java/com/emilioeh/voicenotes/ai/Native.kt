package com.emilioeh.voicenotes.ai

/** Loads libvoicenotes.so (whisper.cpp + llama.cpp + JNI glue) once. */
internal object NativeLib {
    init {
        System.loadLibrary("voicenotes")
    }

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
