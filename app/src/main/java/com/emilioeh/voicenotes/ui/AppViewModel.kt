package com.emilioeh.voicenotes.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.audio.Importer
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Screen {
    data object Home : Screen()
    data object Recorder : Screen()
    data class Detail(val id: String) : Screen()
    data class Models(val tab: Int = 0) : Screen()
    data class HfBrowser(val kind: ModelKind) : Screen()
    data object Runs : Screen()
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    val core = app as VoiceNotesApp

    private val _stack = MutableStateFlow<List<Screen>>(listOf(Screen.Home))
    val stack: StateFlow<List<Screen>> = _stack.asStateFlow()

    private val _snack = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snack: SharedFlow<String> = _snack.asSharedFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    init {
        viewModelScope.launch { core.jobs.messages.collect { _snack.emit(it) } }
        viewModelScope.launch {
            RecordingService.state.collect { s ->
                val finished = s.lastFinishedId
                if (finished != null) {
                    RecordingService.consumeFinished()
                    if (s.error != null) _snack.emit("Recording problem: ${s.error}")
                    // Replace the recorder screen with the new recording.
                    _stack.value = _stack.value.filterNot { it is Screen.Recorder } + Screen.Detail(finished)
                } else if (s.error != null && !s.active) {
                    RecordingService.consumeFinished()
                    _snack.emit(s.error)
                    _stack.value = _stack.value.filterNot { it is Screen.Recorder }
                }
            }
        }
    }

    /** Report about the last unexpected close, shown once on start. */
    val crashReport = MutableStateFlow(
        runCatching { com.emilioeh.voicenotes.diag.CrashReporter.pendingReport(app) }.getOrNull()
    )

    fun dismissCrashReport() {
        crashReport.value = null
    }

    fun navigate(s: Screen) {
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("opened $s")
        _stack.value = _stack.value + s
    }

    fun back(): Boolean {
        if (_stack.value.size <= 1) return false
        _stack.value = _stack.value.dropLast(1)
        return true
    }

    fun replaceTop(s: Screen) {
        _stack.value = _stack.value.dropLast(1) + s
    }

    fun message(text: String) {
        _snack.tryEmit(text)
    }

    fun startRecording() {
        RecordingService.send(getApplication(), RecordingService.ACTION_START)
        navigate(Screen.Recorder)
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importing.value = true
            val results = withContext(Dispatchers.IO) {
                uris.map { uri -> runCatching { Importer.import(getApplication(), core.store, uri) } }
            }
            _importing.value = false
            val ok = results.mapNotNull { it.getOrNull() }
            val failed = results.count { it.isFailure }
            when {
                ok.size == 1 && failed == 0 -> navigate(Screen.Detail(ok.first().id))
                ok.isNotEmpty() -> _snack.emit("Imported ${ok.size} recording${if (ok.size > 1) "s" else ""}" +
                    if (failed > 0) ", $failed failed" else "")
                else -> _snack.emit("Couldn't import: ${results.firstOrNull()?.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }
    }
}
