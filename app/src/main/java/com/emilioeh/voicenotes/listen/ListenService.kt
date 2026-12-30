package com.emilioeh.voicenotes.listen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.work.Foreground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps reading aloud going with the screen off or the app in the background, and shows a
 * notification with play and pause. It stops itself once listening is paused for a while.
 */
class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val listener = VoiceNotesApp.instance.listener
        when (intent?.action) {
            ACTION_TOGGLE -> listener.toggle()
            ACTION_STOP -> { listener.pause(); stopSelf(); return START_NOT_STICKY }
        }
        ensureChannel()
        Foreground.start(this, ID, build(listener.state.value), listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK))
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceNotes:listen")
                .apply { setReferenceCounted(false); acquire(4 * 60 * 60 * 1000L) }
            // The notification says when the sleep timer stops it, minute by minute.
            scope.launch {
                listener.sleep.map { sleepText(it) }.distinctUntilChanged().drop(1).collect {
                    getSystemService(NotificationManager::class.java).notify(ID, build(listener.state.value))
                }
            }
            scope.launch {
                var pausedSince = 0L
                listener.state.map { Triple(it.playing, it.title, it.readId) }.distinctUntilChanged().collect { (playing, _, id) ->
                    getSystemService(NotificationManager::class.java).notify(ID, build(listener.state.value))
                    if (id == null) stopSelf()
                    if (!playing) {
                        pausedSince = System.currentTimeMillis()
                        kotlinx.coroutines.delay(10 * 60 * 1000L)
                        if (!listener.state.value.playing && System.currentTimeMillis() - pausedSince >= 10 * 60 * 1000L - 500) stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun build(s: ListenState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, ListenService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, ListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(s.title.ifBlank { "Listening" })
            .setContentText(listOfNotNull(if (s.playing) "Reading aloud" else "Paused", sleepText(VoiceNotesApp.instance.listener.sleep.value)).joinToString(", "))
            .setContentIntent(open)
            .setOngoing(s.playing)
            .setSilent(true)
            .addAction(if (s.playing) R.drawable.ic_pause else R.drawable.ic_play, if (s.playing) "Pause" else "Play", toggle)
            .addAction(R.drawable.ic_stop, "Stop", stop)
            .build()
    }

    private fun sleepText(s: Sleep?): String? = when {
        s == null -> null
        s.minutes == null -> "stops at the end of the chapter"
        s.leftMs < 60_000 -> "stops in a moment"
        else -> "stops in ${(s.leftMs + 30_000) / 60_000} min"
    }

    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Reading aloud", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onDestroy() {
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 7301
        private const val CHANNEL = "listening"
        private const val ACTION_TOGGLE = "com.emilioeh.voicenotes.listen.TOGGLE"
        private const val ACTION_STOP = "com.emilioeh.voicenotes.listen.STOP"

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, ListenService::class.java)) }
        }
    }
}
