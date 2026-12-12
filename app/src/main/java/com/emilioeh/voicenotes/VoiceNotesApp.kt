package com.emilioeh.voicenotes

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.emilioeh.voicenotes.data.RecordingStore
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.models.ModelManager
import com.emilioeh.voicenotes.work.JobManager

/** Holds the app-wide singletons. Kept deliberately simple: no DI framework. */
class VoiceNotesApp : Application() {

    lateinit var store: RecordingStore
        private set
    lateinit var settings: Settings
        private set
    lateinit var models: ModelManager
        private set
    lateinit var jobs: JobManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.emilioeh.voicenotes.diag.CrashReporter.install(this)
        settings = Settings(this)
        store = RecordingStore(this)
        models = ModelManager(this, settings)
        jobs = JobManager(this)
        createChannels()
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, "Recording", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROCESSING, "Transcribing and summarizing", NotificationManager.IMPORTANCE_LOW)
        )
    }

    companion object {
        const val CHANNEL_RECORDING = "recording"
        const val CHANNEL_PROCESSING = "processing"

        lateinit var instance: VoiceNotesApp
            private set
    }
}
