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

    /** Voices of people the user named, so they're recognized in later recordings. */
    val voiceprints by lazy { com.emilioeh.voicenotes.data.Voiceprints(java.io.File(filesDir, "voiceprints.json")) }

    /** Web pages saved to listen to. */
    val reads by lazy { com.emilioeh.voicenotes.listen.ReadStore(this) }

    /** Passages of every recording and reading with their meaning, for search, Ask and folder suggestions. */
    val knowledge by lazy { com.emilioeh.voicenotes.data.KnowledgeIndex(this) }

    /** Key points from different subjects that share an idea underneath. */
    val connections by lazy { com.emilioeh.voicenotes.data.Connections(this) }

    /** Each day's short recap paragraph, written by the language model. */
    val recaps by lazy { com.emilioeh.voicenotes.data.RecapStore(java.io.File(filesDir, "recaps")) }

    /** The folder each item on Home seems to belong in. */
    val folderIdeas by lazy { com.emilioeh.voicenotes.data.FolderIdeas(this) }

    /** How pieces should sound, worked out while charging. */
    val aloud by lazy { com.emilioeh.voicenotes.data.Aloud(this) }

    /** The reading voices the person added. */
    val shelf by lazy { com.emilioeh.voicenotes.listen.VoiceShelf(this) }

    /** Taps on headphones, for [listener]. It's there once the listener is. */
    @Volatile lateinit var headphones: com.emilioeh.voicenotes.listen.Headphones
        private set

    /** Phone calls and other apps' sounds, which [listener] gives way to. */
    @Volatile lateinit var otherSounds: com.emilioeh.voicenotes.listen.OtherSounds
        private set

    /** Reads a saved page aloud. */
    val listener by lazy {
        com.emilioeh.voicenotes.listen.Listener(this, models, settings, reads, shelf, aloud).also { l ->
            appScope.launchCatching { l.state.map { it.playing }.distinctUntilChanged().collect {
                com.emilioeh.voicenotes.ai.BigModel.reading = it
                com.emilioeh.voicenotes.diag.CrashReporter.working("reading aloud", it)
            } }
            headphones = com.emilioeh.voicenotes.listen.Headphones(this, l)
            otherSounds = com.emilioeh.voicenotes.listen.OtherSounds(this, l)
        }
    }

    /** Ask a question about what's being heard. */
    val asker by lazy {
        com.emilioeh.voicenotes.listen.Asker(this).also { a ->
            appScope.launchCatching { a.state.map { it.busy }.distinctUntilChanged().collect { com.emilioeh.voicenotes.diag.CrashReporter.working("answering a question", it) } }
        }
    }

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
        store.listener = { _, _ -> mirror.touch() }
        runs.onChange = { mirror.touch() }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                startedActivities++
                com.emilioeh.voicenotes.diag.CrashReporter.now { copy(onScreen = true) }
                // Folder ideas found while the app was closed get their names now that it's open.
                if (startedActivities == 1 && !com.emilioeh.voicenotes.ai.BigModel.reading) runCatching { folderIdeas.nameIfWaiting() }
            }
            override fun onActivityStopped(a: android.app.Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) {
                    com.emilioeh.voicenotes.diag.CrashReporter.now { copy(onScreen = false) }
                    mirror.flush()
                }
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // The theme picked in Settings, for what Android draws itself: the first frame, dialogs, the keyboard.
        if (android.os.Build.VERSION.SDK_INT >= 31) appScope.launchCatching {
            settings.values.map { it.theme }.distinctUntilChanged().collect { t ->
                getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(
                    when (t) {
                        com.emilioeh.voicenotes.data.Theme.PHONE -> android.app.UiModeManager.MODE_NIGHT_AUTO // no choice of its own: the phone's
                        com.emilioeh.voicenotes.data.Theme.LIGHT -> android.app.UiModeManager.MODE_NIGHT_NO
                        else -> android.app.UiModeManager.MODE_NIGHT_YES
                    },
                )
            }
        }
        createChannels()
        noteWhatRuns()
        watchForQuickActions()
        keepIndexUpToDate()
        keepFolderIdeasUpToDate()
        keepConnectionsWaiting()
        keepFolderUpToDate()
    }

    /** Keeps what the app is up to, so a report about a close can say it and an ordinary close stays quiet. */
    private fun noteWhatRuns() {
        val notes = com.emilioeh.voicenotes.diag.CrashReporter
        appScope.launchCatching { com.emilioeh.voicenotes.work.RecordingService.state.map { it.active }.distinctUntilChanged().collect { on -> notes.now { copy(recording = on) } } }
        appScope.launchCatching {
            var last: String? = null
            jobs.asked.collect { what ->
                last?.let { notes.working(it, false) }
                what?.let { notes.working(it, true) }
                last = what
            }
        }
        appScope.launchCatching { mirror.state.map { it.arriving != null }.distinctUntilChanged().collect { notes.working("bringing in the folder", it) } }
    }

    /** Whatever changes in the app is saved to the user's folder a moment later. */
    private fun keepFolderUpToDate() {
        appScope.launchCatching {
            kotlinx.coroutines.flow.merge(
                store.version, folders.folders, reads.reads, settings.values, recaps.version,
                connections.links, connections.choiceCount, connections.facts.counts,
                listener.favorites, listener.tones, shelf.added, listener.state.map { it.voice to it.speed }.distinctUntilChanged(),
            ).collect { mirror.touch() }
        }
    }

    /**
     * Notes when recordings or readings are new or changed for connections, or not ready to be read aloud with
     * feeling, and asks for the charging job to work on it then. Nothing runs here: the work waits for the charger or a tap.
     */
    private fun keepConnectionsWaiting() {
        appScope.launchCatching {
            kotlinx.coroutines.flow.combine(
                store.version,
                reads.reads.map { r -> r.map { listOf(it.id, it.blocks.size, it.links, it.position > 0, it.moments) } }.distinctUntilChanged(),
                models.installed,
                jobs.current.map { it == null }.distinctUntilChanged(),
            ) { v, r, m, idle -> listOf(v, r, m.size, idle) }
                .debounce(15_000)
                .collect {
                    if (jobs.current.value != null) return@collect
                    connections.ensureLoaded()
                    connections.refreshStatus()
                    if (connections.modelsReady && connections.hasWork || jobs.aloudModel != null && aloud.waiting()) {
                        com.emilioeh.voicenotes.work.IndexJobService.schedule(this@VoiceNotesApp)
                    }
                }
        }
    }

    /**
     * Works out folder suggestions for new and changed items on Home, and again when folders or what's in
     * them change. Waits while a recording is being transcribed or summarized.
     */
    private fun keepFolderIdeasUpToDate() {
        appScope.launchCatching {
            kotlinx.coroutines.flow.combine(
                store.version,
                reads.reads.map { r -> r.map { Triple(it.id, it.folderId, it.blocks.size) } }.distinctUntilChanged(),
                folders.folders,
                models.installed,
                jobs.current.map { it == null }.distinctUntilChanged(),
            ) { v, r, f, m, idle -> listOf(v, r, f, m.size, idle) }
                .debounce(3_000)
                .collect {
                    if (jobs.current.value == null) folderIdeas.refresh() else folderIdeas.reshow()
                }
        }
    }

    /**
     * Adds new and changed recordings and pages to the knowledge index. Without a charger only small
     * items from the last day are added right away; the rest wait for the charger (IndexJobService).
     * Nothing runs while a recording is being transcribed or summarized.
     */
    private fun keepIndexUpToDate() {
        appScope.launchCatching {
            kotlinx.coroutines.flow.combine(
                store.version,
                reads.reads,
                models.installed,
                jobs.current.map { it == null }.distinctUntilChanged(),
            ) { v, r, m, idle -> listOf(v, r.size, r.sumOf { it.blocks.size }, m.size, idle) }
                .debounce(10_000)
                .collect {
                    val k = knowledge
                    k.refreshStatus()
                    if (!k.modelReady || k.status.value.waiting == 0) return@collect
                    com.emilioeh.voicenotes.work.IndexJobService.schedule(this@VoiceNotesApp)
                    if (jobs.current.value != null || k.status.value.running) return@collect
                    val now = System.currentTimeMillis()
                    if (k.isCharging) {
                        k.indexPending(shouldStop = { jobs.current.value != null || com.emilioeh.voicenotes.ai.BigModel.reading })
                    } else {
                        k.indexPending(
                            which = { now - it.createdAt < com.emilioeh.voicenotes.data.KnowledgeIndex.RECENT_MS && it.words <= com.emilioeh.voicenotes.data.KnowledgeIndex.SMALL_WORDS },
                            shouldStop = { jobs.current.value != null || com.emilioeh.voicenotes.ai.BigModel.reading },
                        )
                    }
                }
        }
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
        // The recording notification sits in the regular (not silent) group, so Android shows it on
        // the lock screen with its Pause, Mark and Stop buttons. It makes no sound and doesn't buzz.
        // A channel's importance can't change once made, so this replaces the older quiet one.
        nm.deleteNotificationChannel("recording")
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, "Recording", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROCESSING, "Transcribing and summarizing", NotificationManager.IMPORTANCE_LOW)
        )
        com.emilioeh.voicenotes.work.Notifier.createChannels(this)
    }

    companion object {
        const val CHANNEL_RECORDING = "recording_live"
        const val CHANNEL_PROCESSING = "processing"

        lateinit var instance: VoiceNotesApp
            private set
    }
}
