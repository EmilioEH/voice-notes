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
    /** Short notes typed while recording, by their moment (each is also a marked moment). */
    val notes: Map<Long, String> = emptyMap(),
    /** The mic in use: the earbuds' name, or "Phone mic". Empty when not recording. */
    val mic: String = "",
    /** The recording that has stopped while its last piece of transcript is being written. */
    val finishingId: String? = null,
) {
    val active: Boolean get() = recordingId != null
}

/**
 * Foreground service that owns the microphone, so recording keeps going with the
 * screen off or while you use other apps.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var recorder: WavRecorder? = null
    private var live: LiveSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent.getStringExtra(EXTRA_FOLDER_ID))
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            ACTION_STOP -> stopRecording()
            ACTION_BOOKMARK -> bookmark()
            ACTION_NOTE -> note(intent.getStringExtra(EXTRA_TEXT).orEmpty())
            ACTION_MIC -> recorder?.useEarbuds(intent.getStringExtra(EXTRA_TEXT) == MIC_EARBUDS)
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
        // The words as you talk, and the transcript a piece at a time. A problem here never stops the recording.
        val l = runCatching { if (LiveSession.wanted(app)) LiveSession(rec.id) else null }.onFailure {
            com.emilioeh.voicenotes.diag.CrashReporter.crumb("live session: $it")
        }.getOrNull()
        if (l != null) r.onAudio = l::onAudio
        try {
            r.start()
        } catch (t: Throwable) {
            l?.cancel()
            app.store.delete(rec.id)
            _state.value = RecorderUiState(error = t.message ?: "Could not start recording")
            stopSelf()
            return
        }
        recorder = r
        live = l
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

    /** Keeps a short typed note at this moment, and marks it. */
    private fun note(text: String) {
        val r = recorder ?: return
        val t = text.trim()
        if (t.isEmpty()) return
        val at = r.durationMs
        val s = _state.value
        _state.value = s.copy(bookmarks = (s.bookmarks + at).distinct().sorted(), notes = s.notes + (at to t))
        getSystemService(android.app.NotificationManager::class.java).notify(NOTIFICATION_ID, notification(r.paused))
    }

    /**
     * Saves the length and marks, then makes notes from the recording in the background if that's
     * turned on. With [live], the transcript was written while recording and only needs saving.
     */
    private fun finish(id: String, r: WavRecorder, marks: List<Long>, live: Boolean, notes: Map<Long, String> = emptyMap()) {
        val app = VoiceNotesApp.instance
        app.store.get(id)?.let { app.store.save(it.copy(durationMs = r.durationMs, bookmarks = marks)) }
        runCatching { app.store.saveMomentNotes(id, notes) }
        if (r.durationMs > 0) runCatching { if (live) app.jobs.afterLive(id) else app.jobs.autoProcess(id) }
    }

    private fun stopRecording() {
        val r = recorder
        val id = _state.value.recordingId
        val marks = _state.value.bookmarks
        val notes = _state.value.notes
        val l = live
        recorder = null
        live = null
        if (r != null && id != null) {
            r.stop()
            if (l != null) {
                // The last piece takes a few seconds; the transcript is ready right after.
                _state.value = RecorderUiState(lastFinishedId = id, error = r.error, finishingId = id)
                getSystemService(android.app.NotificationManager::class.java).notify(NOTIFICATION_ID, finishingNotification())
                scope.launch {
                    val ok = r.durationMs > 0 && runCatching { l.finish() }.getOrDefault(false)
                    finish(id, r, marks, ok, notes)
                    _state.value = _state.value.copy(finishingId = null)
                    // A new recording may have started meanwhile; it keeps the service.
                    if (recorder == null) {
                        ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                return
            }
            finish(id, r, marks, false, notes)
            _state.value = RecorderUiState(lastFinishedId = id, error = r.error)
        } else {
            _state.value = RecorderUiState()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finishingNotification(): Notification =
        NotificationCompat.Builder(this, VoiceNotesApp.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Finishing the transcript")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

    override fun onDestroy() {
        // If the system kills the service, still save what was recorded.
        recorder?.let { r ->
            r.stop()
            live?.cancel()
            val id = _state.value.recordingId
            if (id != null) finish(id, r, _state.value.bookmarks, false, _state.value.notes)
            _state.value = RecorderUiState(lastFinishedId = id)
        }
        recorder = null
        live = null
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
        const val ACTION_NOTE = "note"
        const val EXTRA_TEXT = "text"
        /** Switches the mic while recording; [EXTRA_TEXT] is [MIC_PHONE] or [MIC_EARBUDS]. */
        const val ACTION_MIC = "mic"
        const val MIC_PHONE = "phone"
        const val MIC_EARBUDS = "earbuds"

        private val _state = MutableStateFlow(RecorderUiState())
        val state: StateFlow<RecorderUiState> = _state.asStateFlow()

        fun send(context: Context, action: String, folderId: String? = null, text: String? = null) {
            val i = Intent(context, RecordingService::class.java).setAction(action)
            if (folderId != null) i.putExtra(EXTRA_FOLDER_ID, folderId)
            if (text != null) i.putExtra(EXTRA_TEXT, text)
            // Started as an ordinary service from the open app, then promoted to the foreground.
            // That way a phone that refuses the promotion can't crash the app.
            runCatching { context.startService(i) }.onFailure {
                _state.value = RecorderUiState(error = "Android didn't allow recording to start: ${it.message}")
            }
        }

        /** True while the mic is recording (paused counts). */
        val recording: Boolean get() = _state.value.active

        /** For the screen checks: puts a made-up recording on screen. */
        internal fun show(s: RecorderUiState) { _state.value = s }

        fun consumeFinished() {
            _state.value = _state.value.copy(lastFinishedId = null, error = null)
        }
    }
}
