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
    lateinit var runs: com.emilioeh.voicenotes.diag.RunLog
        private set

    /** Number of this app's screens currently visible. */
    @Volatile private var startedActivities = 0
    val isForeground: Boolean get() = startedActivities > 0

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.emilioeh.voicenotes.diag.CrashReporter.install(this)
        settings = Settings(this)
        store = RecordingStore(this)
        models = ModelManager(this, settings)
        runs = com.emilioeh.voicenotes.diag.RunLog(this)
        jobs = JobManager(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { startedActivities++ }
            override fun onActivityStopped(a: android.app.Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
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
