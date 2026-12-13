package com.emilioeh.voicenotes.usability

import android.content.Context
import android.os.Build
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Usability test mode. Holds the running session, logs what happens in the app while it runs,
 * and keeps every session as a JSON file on the phone (files/usability). Nothing leaves the phone
 * unless the person copies or shares the report.
 */
object TestMode {

    private const val MAX_EVENTS = 3000
    private const val MAX_SESSIONS = 20

    private lateinit var appContext: Context
    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ioLock = Any()

    private val _session = MutableStateFlow<UsabilitySession?>(null)
    /** The running session, or null when test mode is off. An ended session stays here until closed. */
    val session: StateFlow<UsabilitySession?> = _session.asStateFlow()

    /** Every saved session, newest first, the running one included. */
    private val _history = MutableStateFlow<List<UsabilitySession>>(emptyList())
    val history: StateFlow<List<UsabilitySession>> = _history.asStateFlow()

    /** Whether the task sheet is open. */
    val sheetOpen = MutableStateFlow(false)

    val active: Boolean get() = _session.value.let { it != null && it.phase != Phase.ENDED }

    fun init(app: VoiceNotesApp) {
        appContext = app
        dir = File(app.filesDir, "usability").apply { mkdirs() }
        val saved = dir.listFiles { f -> f.extension == "json" }.orEmpty()
            .mapNotNull { f -> runCatching { SessionJson.read(f.readText()) }.getOrNull() }
            .sortedByDescending { it.startedAt }
        _history.value = saved
        val prefs = app.getSharedPreferences("usability", Context.MODE_PRIVATE)
        _session.value = prefs.getString("active", null)?.let { id -> saved.firstOrNull { it.id == id && it.phase != Phase.ENDED } }

        // What the recorder and the note maker do, while a session runs.
        scope.launch {
            RecordingService.state
                .map { Triple(it.active, it.paused, it.bookmarks.size) }
                .distinctUntilChanged()
                .collect { (rec, paused, marks) ->
                    log("recorder", if (!rec) "not recording" else if (paused) "paused, $marks marks" else "recording, $marks marks")
                }
        }
        scope.launch {
            app.jobs.current
                .map { it?.phase?.substringBefore(" ·") }
                .distinctUntilChanged()
                .collect { phase -> log("notes", phase ?: "idle") }
        }
    }

    // ---- logging ----

    /** Adds an event to the running session. Does nothing when test mode is off. */
    fun log(type: String, detail: String = "") {
        update { s ->
            if (s.phase == Phase.ENDED) return@update s
            val taskId = if (s.phase == Phase.RUNNING) s.currentTaskId else null
            s.copy(events = (s.events + TestEvent(System.currentTimeMillis(), taskId, type, detail.take(500))).takeLast(MAX_EVENTS))
        }
    }

    // ---- session ----

    fun start(queue: List<String>) {
        val q = queue.filter { UsabilityTasks.byId(it) != null }.ifEmpty { UsabilityTasks.all.map { it.id } }
        val now = System.currentTimeMillis()
        val s = UsabilitySession(
            id = "test-" + now + "-" + UUID.randomUUID().toString().take(6),
            startedAt = now,
            appVersion = runCatching {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
            }.getOrNull() ?: "?",
            device = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            queue = q,
            events = listOf(TestEvent(now, null, "session", "started with ${q.size} items")),
        )
        _session.value = s
        appContext.getSharedPreferences("usability", Context.MODE_PRIVATE).edit().putString("active", s.id).apply()
        persist(s)
        sheetOpen.value = true
    }

    /** Make [taskId] the next task to read. Adds it to the queue if it isn't there yet. */
    fun choose(taskId: String) = update { s ->
        if (s.phase == Phase.RUNNING || s.phase == Phase.RATING) return@update s
        val q = if (taskId in s.queue) s.queue else s.queue + taskId
        s.copy(queue = q, currentTaskId = taskId, phase = Phase.BRIEF)
    }.also { log("chose", taskId) }

    fun startTask() = update { s ->
        if (s.phase != Phase.BRIEF || s.currentTaskId == null) return@update s
        val now = System.currentTimeMillis()
        s.copy(
            phase = Phase.RUNNING, taskStartedAt = now, pausedAt = null, pausedMs = 0,
            events = s.events + TestEvent(now, s.currentTaskId, "task start", UsabilityTasks.byId(s.currentTaskId)?.title ?: ""),
        )
    }

    fun pause() = update { s ->
        if (s.phase != Phase.RUNNING || s.pausedAt != null) return@update s
        val now = System.currentTimeMillis()
        s.copy(pausedAt = now, events = s.events + TestEvent(now, s.currentTaskId, "pause"))
    }

    fun resume() = update { s ->
        val p = s.pausedAt ?: return@update s
        val now = System.currentTimeMillis()
        s.copy(pausedAt = null, pausedMs = s.pausedMs + (now - p), events = s.events + TestEvent(now, s.currentTaskId, "resume"))
    }

    /** The person says they finished or gave up; next they rate the task. */
    fun endTask(outcome: Outcome) = update { s ->
        if (s.phase != Phase.RUNNING) return@update s
        val now = System.currentTimeMillis()
        val paused = s.pausedMs + (s.pausedAt?.let { now - it } ?: 0)
        s.copy(
            phase = Phase.RATING, pendingOutcome = outcome, pendingEndedAt = now, pausedAt = null, pausedMs = paused,
            events = s.events + TestEvent(now, s.currentTaskId, "task end", outcome.label),
        )
    }

    fun rate(seq: Int?, comment: String) = update { s ->
        val id = s.currentTaskId ?: return@update s
        val outcome = s.pendingOutcome ?: return@update s
        val r = TaskResult(id, outcome, s.taskStartedAt, s.pendingEndedAt, s.pausedMs, seq, comment.trim())
        val withResult = s.copy(
            results = s.results + r,
            events = s.events + TestEvent(System.currentTimeMillis(), null, "rated", "$id: SEQ ${seq ?: "-"}"),
        )
        advance(withResult, id)
    }

    fun skip() = update { s ->
        val id = s.currentTaskId ?: return@update s
        if (s.phase != Phase.BRIEF) return@update s
        val now = System.currentTimeMillis()
        advance(s.copy(results = s.results + TaskResult(id, Outcome.SKIPPED, now, now, 0), events = s.events + TestEvent(now, null, "skipped", id)), id)
    }

    private fun advance(s: UsabilitySession, after: String): UsabilitySession {
        val next = s.nextOpenTask(after)
        return s.copy(
            currentTaskId = next, phase = if (next == null) Phase.SUS else Phase.BRIEF,
            pendingOutcome = null, pendingEndedAt = 0, taskStartedAt = 0, pausedAt = null, pausedMs = 0,
        )
    }

    /** Go to the questionnaire now, leaving the remaining tasks unreached. */
    fun toSus() = update { s ->
        if (s.phase == Phase.RUNNING || s.phase == Phase.RATING) s else s.copy(phase = Phase.SUS)
    }.also { sheetOpen.value = false }

    /** Back from the questionnaire to the tasks that are left. */
    fun backToTasks() = update { s ->
        if (s.phase != Phase.SUS) return@update s
        val next = s.nextOpenTask(null) ?: return@update s
        s.copy(phase = Phase.BRIEF, currentTaskId = next)
    }

    fun setSus(index: Int, answer: Int) = update { s -> s.copy(sus = s.sus.toMutableList().also { it[index] = answer }) }

    fun setFinalComment(text: String) = update(save = false) { s -> s.copy(finalComment = text) }

    fun finish() = update { s ->
        val now = System.currentTimeMillis()
        s.copy(phase = Phase.ENDED, endedAt = now, events = s.events + TestEvent(now, null, "session", "finished"))
    }.also {
        sheetOpen.value = false
        appContext.getSharedPreferences("usability", Context.MODE_PRIVATE).edit().remove("active").apply()
    }

    /** Turns test mode off. A finished session stays in the history. */
    fun close() {
        val s = _session.value
        if (s != null && s.phase != Phase.ENDED) finish()
        _session.value = null
        sheetOpen.value = false
    }

    fun delete(id: String) {
        if (_session.value?.id == id) {
            _session.value = null
            appContext.getSharedPreferences("usability", Context.MODE_PRIVATE).edit().remove("active").apply()
        }
        synchronized(ioLock) { File(dir, "$id.json").delete() }
        _history.value = _history.value.filterNot { it.id == id }
    }

    // ---- the report ----

    /** The report to paste into Claude: the session, every feature and flow, diagnostics and the app's log. */
    suspend fun report(s: UsabilitySession): String = withContext(Dispatchers.IO) {
        val diag = runCatching { com.emilioeh.voicenotes.diag.CrashReporter.diagnostics(appContext) }.getOrNull()
        Report.markdown(s, diag, appLog(), Catalog.build(_history.value))
    }

    /** This app's own lines from Android's log (an app may read its own log without any permission). */
    private fun appLog(lines: Int = 300): String? = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", lines.toString(), "--pid=" + android.os.Process.myPid())
            .redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.lines().takeLast(lines).joinToString("\n").take(60_000)
    }.getOrNull()

    // ---- state and saving ----

    private inline fun update(save: Boolean = true, block: (UsabilitySession) -> UsabilitySession): UsabilitySession? {
        var out: UsabilitySession? = null
        synchronized(this) {
            val cur = _session.value ?: return null
            out = block(cur)
            _session.value = out
        }
        val s = out
        if (s != null && save) persist(s)
        return s
    }

    private fun persist(s: UsabilitySession) {
        _history.value = (listOf(s) + _history.value.filterNot { it.id == s.id }).sortedByDescending { it.startedAt }
        scope.launch(Dispatchers.IO) {
            synchronized(ioLock) {
                runCatching {
                    val f = File(dir, "${s.id}.json")
                    val tmp = File(dir, "${s.id}.json.tmp")
                    tmp.writeText(SessionJson.write(s))
                    tmp.renameTo(f)
                }
                // Keep the newest sessions only.
                dir.listFiles { f -> f.extension == "json" }.orEmpty()
                    .sortedByDescending { it.lastModified() }
                    .drop(MAX_SESSIONS)
                    .forEach { it.delete() }
            }
        }
    }
}
