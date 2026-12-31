package com.emilioeh.voicenotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How the app looks: like the phone (light by day, dark by night if that's how it's set), or always one of the three. */
enum class Theme(val key: String, val label: String) {
    PHONE("phone", "Match my phone"), LIGHT("light", "Light"), DARK("dark", "Dark"), OLED("oled", "OLED");

    /** Dark or light, given what the phone is on now. */
    fun dark(phone: Boolean): Boolean = when (this) { PHONE -> phone; LIGHT -> false; DARK, OLED -> true }

    companion object { fun of(key: String?): Theme = entries.firstOrNull { it.key == key } ?: PHONE }
}

/** The font the text to read is set in. */
enum class ReadFont(val key: String, val label: String) {
    /** The look's own text font. */
    USUAL("usual", "Usual"),
    LITERATA("literata", "Literata"),
    /** Atkinson Hyperlegible Next, made so letters are easy to tell apart. */
    EASY("easy", "Easy read");

    companion object { fun of(key: String?): ReadFont = entries.firstOrNull { it.key == key } ?: USUAL }
}

/** What stands under the title while reading: the time left in the chapter, in all of it, or nothing. */
enum class TimeLeft(val key: String) {
    CHAPTER("chapter"), WHOLE("whole"), HIDDEN("hidden");

    companion object { fun of(key: String?): TimeLeft = entries.firstOrNull { it.key == key } ?: CHAPTER }
}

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
        val theme: Theme = Theme.PHONE,
        /** The sleep timer that starts by itself with listening: minutes, [SLEEP_CHAPTER], or 0 for none. */
        val sleepTimer: Int = 0,
        /** The size of the text to read, one of [READ_SIZES], and its font. */
        val readSize: Int = READ_SIZE,
        val readFont: ReadFont = ReadFont.USUAL,
        /** On an open phone the text to read is two pages to turn, not one that scrolls. */
        val twoPages: Boolean = true,
        val timeLeft: TimeLeft = TimeLeft.CHAPTER,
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
        theme = Theme.of(prefs.getString("theme", null)),
        sleepTimer = prefs.getInt("sleep_timer", 0),
        readSize = prefs.getInt("read_size", READ_SIZE).let { s -> READ_SIZES.minBy { kotlin.math.abs(it - s) } },
        readFont = ReadFont.of(prefs.getString("read_font", null)),
        twoPages = prefs.getBoolean("two_pages", true),
        timeLeft = TimeLeft.of(prefs.getString("time_left", null)),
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
            .putString("theme", v.theme.key)
            .putInt("sleep_timer", v.sleepTimer)
            .putInt("read_size", v.readSize)
            .putString("read_font", v.readFont.key)
            .putBoolean("two_pages", v.twoPages)
            .putString("time_left", v.timeLeft.key)
            .apply()
        _values.value = v
    }

    companion object {
        /** For [Values.sleepTimer]: stop at the end of the chapter. */
        const val SLEEP_CHAPTER = -1

        /** The sizes the text to read comes in, and the one it starts with. */
        val READ_SIZES = listOf(15, 17, 19, 22, 25, 29)
        const val READ_SIZE = 19
    }
}
