package com.emilioeh.voicenotes

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.emilioeh.voicenotes.data.RecordingStore
import com.emilioeh.voicenotes.data.Settings
import com.emilioeh.voicenotes.models.ModelManager
import com.emilioeh.voicenotes.work.JobManager
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Holds the app-wide singletons. Kept deliberately simple: no DI framework. */
@OptIn(FlowPreview::class)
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
    lateinit var folders: com.emilioeh.voicenotes.data.FolderStore
        private set
    lateinit var mirror: com.emilioeh.voicenotes.storage.StorageMirror
        private set

    /** The Notra was plugged in while the app is open: the screen brings in new recordings. */
    val notraConnected = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
    )

    /** Number of this app's screens currently visible. */
    @Volatile private var startedActivities = 0
    val isForeground: Boolean get() = startedActivities > 0

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.emilioeh.voicenotes.diag.CrashReporter.install(this)
        settings = Settings(this)
        store = RecordingStore(this)
        folders = com.emilioeh.voicenotes.data.FolderStore(this)
        models = ModelManager(this, settings)
        runs = com.emilioeh.voicenotes.diag.RunLog(this)
        jobs = JobManager(this)
        mirror = com.emilioeh.voicenotes.storage.StorageMirror(this)
        com.emilioeh.voicenotes.usability.TestMode.init(this)
        store.listener = { id, deleted -> if (deleted) mirror.removed(id) else mirror.changed(id) }
        runs.onChange = { mirror.runsChanged() }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                if (startedActivities == 0) com.emilioeh.voicenotes.usability.TestMode.log("app", "came to the front")
                startedActivities++
            }
            override fun onActivityStopped(a: android.app.Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) com.emilioeh.voicenotes.usability.TestMode.log("app", "left the screen")
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        createChannels()
        watchForQuickActions()
    }

    /** Keeps the widget, the record tile and the "latest recording" shortcut up to date. */
    private fun watchForQuickActions() {
        appScope.launchCatching {
            com.emilioeh.voicenotes.work.RecordingService.state
                .map { Triple(it.recordingId, it.paused, it.active) }
                .distinctUntilChanged()
                .collect {
                    com.emilioeh.voicenotes.widget.RecordWidget.updateAll(this@VoiceNotesApp)
                    com.emilioeh.voicenotes.work.RecordTileService.requestUpdate(this@VoiceNotesApp)
                }
        }
        appScope.launchCatching {
            kotlinx.coroutines.flow.combine(
                store.version,
                jobs.current.map { it?.phase?.substringBefore(" ·") }.distinctUntilChanged(),
            ) { v, phase -> v to phase }
                .debounce(500)
                .collect {
                    com.emilioeh.voicenotes.widget.RecordWidget.updateAll(this@VoiceNotesApp)
                    updateLatestShortcut()
                }
        }
    }

    private var latestShortcutId: String? = null

    private fun updateLatestShortcut() {
        val last = store.recordings.value.firstOrNull()
        if (last == null) {
            if (latestShortcutId != null) {
                runCatching { androidx.core.content.pm.ShortcutManagerCompat.removeDynamicShortcuts(this, listOf("latest")) }
                latestShortcutId = null
            }
            return
        }
        val key = last.id + "|" + last.title
        if (key == latestShortcutId) return
        latestShortcutId = key
        runCatching {
            val intent = android.content.Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_OPEN_RECORDING)
                .putExtra(MainActivity.EXTRA_RECORDING_ID, last.id)
            val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(this, "latest")
                .setShortLabel(getString(R.string.shortcut_last))
                .setLongLabel(last.title.take(25))
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(this, R.drawable.ic_shortcut_play))
                .setIntent(intent)
                .setRank(3)
                .build()
            androidx.core.content.pm.ShortcutManagerCompat.pushDynamicShortcut(this, info)
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.launchCatching(block: suspend () -> Unit) =
        launch {
            try {
                block()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                com.emilioeh.voicenotes.diag.CrashReporter.crumb("quick actions watcher stopped: ${t.message}")
            }
        }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, "Recording", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROCESSING, "Transcribing and summarizing", NotificationManager.IMPORTANCE_LOW)
        )
        com.emilioeh.voicenotes.work.Notifier.createChannels(this)
    }

    companion object {
        const val CHANNEL_RECORDING = "recording"
        const val CHANNEL_PROCESSING = "processing"

        lateinit var instance: VoiceNotesApp
            private set
    }
}
