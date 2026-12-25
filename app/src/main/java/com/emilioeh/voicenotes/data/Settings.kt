package com.emilioeh.voicenotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User settings, stored in SharedPreferences and exposed as a StateFlow for the UI. */
class Settings(context: Context) {

    data class Values(
        val whisperModelId: String?,
        val llmModelId: String?,
        val threads: Int,
        val contextSize: Int,
        val language: String,
        val accurateTranscription: Boolean,
        val temperature: Float,
        /** Folder the user picked for a copy of everything (a document tree URI), or null. */
        val storageUri: String?,
        /** The BOYA Notra's storage, picked once (a document tree URI), or null. */
        val notraUri: String?,
        val notraAutoTranscribe: Boolean,
        /** Find speakers after each transcript, when the speaker model is downloaded. */
        val speakerLabels: Boolean,
        /** How many people usually talk, or 0 to let the model decide. */
        val speakerCount: Int,
        /** After a recording stops: transcript, speakers, summary, to-dos and a title, without asking. */
        val autoProcess: Boolean,
        /** While recording: show the words as you talk, and write the transcript a piece at a time. */
        val liveText: Boolean = true,
        /** The user was asked where to save everything, and picked a folder or said not now. */
        val folderAsked: Boolean = false,
    )

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val defaultThreads: Int = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)

    private val _values = MutableStateFlow(read())
    val values: StateFlow<Values> = _values.asStateFlow()

    val current: Values get() = _values.value

    private fun read() = Values(
        whisperModelId = prefs.getString("whisper_model", null),
        llmModelId = prefs.getString("llm_model", null),
        threads = prefs.getInt("threads", defaultThreads),
        contextSize = prefs.getInt("context_size", 8192),
        language = prefs.getString("language", "auto") ?: "auto",
        accurateTranscription = prefs.getBoolean("accurate", false),
        temperature = prefs.getFloat("temperature", 0.3f),
        storageUri = prefs.getString("storage_uri", null),
        notraUri = prefs.getString("notra_uri", null),
        notraAutoTranscribe = prefs.getBoolean("notra_auto_transcribe", true),
        speakerLabels = prefs.getBoolean("speaker_labels", true),
        speakerCount = prefs.getInt("speaker_count", 0),
        autoProcess = prefs.getBoolean("auto_process", true),
        liveText = prefs.getBoolean("live_text", true),
        folderAsked = prefs.getBoolean("folder_asked", false),
    )

    /** Reads the settings again after they were brought back from a saved copy. */
    fun reload() { _values.value = read() }

    fun update(block: Values.() -> Values) {
        val v = _values.value.block()
        prefs.edit()
            .putString("whisper_model", v.whisperModelId)
            .putString("llm_model", v.llmModelId)
            .putInt("threads", v.threads)
            .putInt("context_size", v.contextSize)
            .putString("language", v.language)
            .putBoolean("accurate", v.accurateTranscription)
            .putFloat("temperature", v.temperature)
            .putString("storage_uri", v.storageUri)
            .putString("notra_uri", v.notraUri)
            .putBoolean("notra_auto_transcribe", v.notraAutoTranscribe)
            .putBoolean("speaker_labels", v.speakerLabels)
            .putInt("speaker_count", v.speakerCount)
            .putBoolean("auto_process", v.autoProcess)
            .putBoolean("live_text", v.liveText)
            .putBoolean("folder_asked", v.folderAsked)
            .apply()
        _values.value = v
    }
}
