package com.emilioeh.voicenotes.work

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.audio.WavRecorder
import com.emilioeh.voicenotes.data.Recording
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

data class RecorderUiState(
    val recordingId: String? = null,
    val paused: Boolean = false,
    val elapsedMs: Long = 0,
    val level: Float = 0f,
    val lastFinishedId: String? = null,
    val error: String? = null,
    /** Moments marked so far, in milliseconds from the start. */
    val bookmarks: List<Long> = emptyList(),
    /** The mic in use: the earbuds' name, or "Phone mic". Empty when not recording. */
    val mic: String = "",
) {
    val active: Boolean get() = recordingId != null
}

/**
 * Foreground service that owns the microphone, so recording keeps going with the
 * screen off or while you use other apps.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var recorder: WavRecorder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent.getStringExtra(EXTRA_FOLDER_ID))
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            ACTION_STOP -> stopRecording()
            ACTION_BOOKMARK -> bookmark()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(folderId: String?) {
        if (recorder != null) return
        val app = VoiceNotesApp.instance
        val title = "Recording " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())
        val rec = app.store.create(
            title, "recorded", "wav", folderId = app.folders.get(folderId)?.id, titleBy = Recording.TITLE_APP,
        )

        Foreground.start(this, NOTIFICATION_ID, notification(false), listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE))

        val r = WavRecorder(app.store.audioFile(rec), this)
        try {
            r.start()
        } catch (t: Throwable) {
            app.store.delete(rec.id)
            _state.value = RecorderUiState(error = t.message ?: "Could not start recording")
            stopSelf()
            return
        }
        recorder = r
        _state.value = RecorderUiState(recordingId = rec.id, mic = r.mic)

        scope.launch {
            while (isActive) {
                val cur = recorder ?: break
                _state.value = _state.value.copy(elapsedMs = cur.durationMs, level = cur.level, paused = cur.paused, mic = cur.mic)
                delay(100)
            }
        }
    }

    private fun setPaused(paused: Boolean) {
        val r = recorder ?: run { stopSelf(); return }
        r.paused = paused
        _state.value = _state.value.copy(paused = paused)
        getSystemService(android.app.NotificationManager::class.java).notify(NOTIFICATION_ID, notification(paused))
    }

    /** Marks the current moment, so it can be found in the transcript later. */
    private fun bookmark() {
        val r = recorder ?: return
        val at = r.durationMs
        val marks = _state.value.bookmarks
        // Ignore a second tap within a second of the last one.
        if (marks.lastOrNull()?.let { at - it < 1000 } == true) return
        _state.value = _state.value.copy(bookmarks = marks + at)
        getSystemService(android.app.NotificationManager::class.java).notify(NOTIFICATION_ID, notification(r.paused))
    }

    /** Saves the length and marks, then makes notes from the recording in the background if that's turned on. */
    private fun finish(id: String, r: WavRecorder) {
        val app = VoiceNotesApp.instance
        val marks = _state.value.bookmarks
        app.store.get(id)?.let { app.store.save(it.copy(durationMs = r.durationMs, bookmarks = marks)) }
        if (r.durationMs > 0) runCatching { app.jobs.autoProcess(id) }
    }

    private fun stopRecording() {
        val r = recorder
        val id = _state.value.recordingId
        recorder = null
        if (r != null && id != null) {
            r.stop()
            finish(id, r)
            _state.value = RecorderUiState(lastFinishedId = id, error = r.error)
        } else {
            _state.value = RecorderUiState()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // If the system kills the service, still save what was recorded.
        recorder?.let { r ->
            r.stop()
            val id = _state.value.recordingId
            if (id != null) finish(id, r)
            _state.value = RecorderUiState(lastFinishedId = id)
        }
        recorder = null
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(paused: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_RECORDER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(a: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, RecordingService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE,
        )
        val elapsed = recorder?.durationMs ?: 0L
        val marks = _state.value.bookmarks.size
        return NotificationCompat.Builder(this, VoiceNotesApp.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(if (paused) "Recording paused at ${formatElapsed(elapsed)}" else "Recording")
            .setContentText(if (marks > 0) "$marks marked moment${if (marks == 1) "" else "s"}" else "Tap to open Vox Motif")
            .setWhen(System.currentTimeMillis() - elapsed)
            .setShowWhen(!paused)
            .setUsesChronometer(!paused)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Shown in full on the lock screen, with its buttons: it only says "Recording", the time
            // and how many moments are marked, so Pause, Mark and Stop work without unlocking.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .addAction(
                0, if (paused) "Resume" else "Pause",
                action(if (paused) ACTION_RESUME else ACTION_PAUSE, 1),
            )
            .addAction(0, "Mark", action(ACTION_BOOKMARK, 3))
            .addAction(0, "Stop and save", action(ACTION_STOP, 2))
            .build()
    }

    private fun formatElapsed(ms: Long): String {
        val t = ms / 1000
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, (t % 3600) / 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        const val EXTRA_FOLDER_ID = "folder_id"
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP = "stop"
        const val ACTION_BOOKMARK = "bookmark"

        private val _state = MutableStateFlow(RecorderUiState())
        val state: StateFlow<RecorderUiState> = _state.asStateFlow()

        fun send(context: Context, action: String, folderId: String? = null) {
            val i = Intent(context, RecordingService::class.java).setAction(action)
            if (folderId != null) i.putExtra(EXTRA_FOLDER_ID, folderId)
            // Started as an ordinary service from the open app, then promoted to the foreground.
            // That way a phone that refuses the promotion can't crash the app.
            runCatching { context.startService(i) }.onFailure {
                _state.value = RecorderUiState(error = "Android didn't allow recording to start: ${it.message}")
            }
        }

        fun consumeFinished() {
            _state.value = _state.value.copy(lastFinishedId = null, error = null)
        }
    }
}
