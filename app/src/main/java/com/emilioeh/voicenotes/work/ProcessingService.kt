package com.emilioeh.voicenotes.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.VoiceNotesApp
import kotlin.concurrent.thread

/** Keeps the app alive (and the CPU awake) while models run. */
class ProcessingService : Service() {

    @Volatile private var worker: Thread? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val types = buildList {
            if (Build.VERSION.SDK_INT >= 35) add(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            if (Build.VERSION.SDK_INT >= 34) add(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            add(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        Foreground.start(this, NOTIFICATION_ID, notification("Starting…", null), types)

        if (worker?.isAlive != true) {
            worker = thread(name = "voice-notes-jobs") {
                val wl = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceNotes:processing")
                wl.acquire(6 * 60 * 60 * 1000L)
                try {
                    val jobs = VoiceNotesApp.instance.jobs
                    do {
                    val ran = jobs.runQueue { p ->
                        val now = System.currentTimeMillis()
                        if (now - lastNotify > 1000) {
                            lastNotify = now
                            val title = p.phase + (p.fraction?.let { " · ${(it * 100).toInt()}%" } ?: "")
                            getSystemService(NotificationManager::class.java)
                                .notify(NOTIFICATION_ID, notification(title, p.fraction))
                        }
                    }
                    if (!ran) break
                    } while (jobs.queue.value.isNotEmpty())
                } finally {
                    if (wl.isHeld) wl.release()
                    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String, fraction: Float?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, VoiceNotesApp.CHANNEL_PROCESSING)
            .setSmallIcon(R.drawable.ic_models)
            .setContentTitle("Voice Notes is working")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1002
    }
}
