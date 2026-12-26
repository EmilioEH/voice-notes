package com.emilioeh.voicenotes.diag

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Records why the app last closed unexpectedly, so the person can copy it and send it on.
 * Java/Kotlin crashes are caught by an uncaught-exception handler. Native crashes (in whisper.cpp
 * or llama.cpp) and out-of-memory kills are read from Android's exit records on the next start.
 * Each run keeps its own steps and what it was up to (see [Runs]), since native crashes give no Kotlin stack.
 * A close that did no harm, like Android making room while the app sat in the background, gets no message
 * (see [worthShowing]); it's only listed in the troubleshooting log.
 */
object CrashReporter {

    private lateinit var runs: Runs
    private lateinit var run: Runs.Run
    private lateinit var crashFile: File
    private val steps = ArrayDeque<String>()

    /** What the app is up to now. */
    @Volatile var state = RunState()
        private set
    private val ongoing = LinkedHashSet<String>()

    /** Where the speech and summary engines write during this run. */
    val engineLog: File get() = run.engineLog

    fun install(context: Context) = install(context, System.currentTimeMillis(), Process.myPid())

    internal fun install(context: Context, now: Long, pid: Int) {
        val dir = File(context.filesDir, "diag").apply { mkdirs() }
        // From before each run had its own folder.
        listOf("breadcrumb.txt", "steps.txt", "native.log").forEach { File(dir, it).delete() }
        crashFile = File(dir, "crash.txt")
        runs = Runs(File(dir, "runs"))
        synchronized(this) {
            run = runs.start(now, pid)
            steps.clear(); ongoing.clear()
            state = RunState()
            run.save(state)
        }
        crumb("app started")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(context, previous))
    }

    private class Handler(val context: Context, val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, e: Throwable) {
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                crashFile.writeText(
                    header(context) +
                        "Type: app error on thread ${thread.name}\n" +
                        "When: ${Runs.stamp(System.currentTimeMillis())}\n" +
                        about(run, state) + "\n" + sw.toString().take(10000) + tail(run)
                )
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** Notes what the app is doing right now. Cheap; call on every phase change. */
    @Synchronized
    fun crumb(text: String) {
        runCatching {
            // The last few steps too, so a report shows how long each one took, not only the last.
            steps.addLast(Runs.stamp(System.currentTimeMillis()) + " " + text)
            while (steps.size > STEPS_KEPT) steps.removeFirst()
            run.steps.writeText(steps.joinToString("\n"))
        }
    }

    /** Keeps what the app is up to, for a report about a close. */
    @Synchronized
    fun now(change: RunState.() -> RunState) {
        val s = state.change()
        if (s == state) return
        state = s
        runCatching { run.save(s) }
    }

    /** Something the user asked for that would be lost if the app closed: [on] while it runs. */
    @Synchronized
    fun working(what: String, on: Boolean) {
        if (on) ongoing.add(what) else ongoing.remove(what)
        now { copy(work = ongoing.toList()) }
    }

    /** What the app is doing now, for a note about how fast something went. */
    @Synchronized
    fun busyWith(): List<String> = ongoing.toList() + listOfNotNull("recording".takeIf { state.recording }, state.model?.let { "$it in memory" })

    /** A report the person can send even when nothing crashed: recent closes, what the app did last and the engine log. */
    fun diagnostics(context: Context): String = buildString {
        append(header(context)).append("Now: ").append(state.describe()).append('\n')
        state.model?.let { append("Large model in memory: ").append(it).append('\n') }
        val closes = closes(context)
        if (closes.isNotEmpty()) append("\nRecent closes by Android:\n").append(closes.joinToString("\n") { it.line() }).append('\n')
        // This run, and the ones before it as far as they fit.
        val recent = runs.all().takeLast(4)
        val lines = recent.flatMap { it.lastSteps(STEPS_KEPT) }.takeLast(STEPS_KEPT)
        append("\nRecent steps:\n").append(lines.joinToString("\n"))
        val engine = recent.flatMap { it.lastEngineLines(ENGINE_KEPT) }.takeLast(ENGINE_KEPT)
        if (engine.isNotEmpty()) append("\n\nEngine log:\n").append(engine.joinToString("\n"))
    }

    private const val STEPS_KEPT = 40
    private const val ENGINE_KEPT = 40

    /** What the app was up to in [run], and its last step. */
    private fun about(run: Runs.Run?, state: RunState?): String = buildString {
        append("Vox Motif was: ").append(state?.describe() ?: "not known").append('\n')
        state?.model?.let { append("Large model in memory: ").append(it).append('\n') }
        append("Last step before it closed: ").append(run?.lastSteps(1)?.firstOrNull() ?: "not known").append('\n')
    }

    private fun tail(run: Runs.Run?): String = buildString {
        val s = run?.lastSteps(15).orEmpty()
        if (s.size > 1) append("\n\nSteps before it closed:\n").append(s.joinToString("\n"))
        val e = run?.lastEngineLines(ENGINE_KEPT).orEmpty()
        if (e.isNotEmpty()) append("\n\nEngine log before it closed:\n").append(e.joinToString("\n"))
    }

    /** One time Android recorded that the app closed. */
    private class Close(val info: ApplicationExitInfo, val run: Runs.Run?) {
        val state = run?.state
        val shows = worthShowing(info.reason, info.status, info.importance, state)
        fun line() = Runs.stamp(info.timestamp) + " " + reasonName(info.reason) +
            (if (info.reason == ApplicationExitInfo.REASON_SIGNALED) " ${info.status}" else "") +
            ", " + (state?.describe() ?: "Android rated it ${info.importance}") + (if (shows) "" else " (an ordinary close, no message)")
    }

    /** The closes Android remembers that weren't the user's or an update's doing, newest first. */
    private fun closes(context: Context): List<Close> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = context.getSystemService(ActivityManager::class.java)
        val exits = runCatching { am.getHistoricalProcessExitReasons(null, 0, 0) }.getOrNull().orEmpty()
        return exits.filter { it.reason in UNEXPECTED }.map { Close(it, runs.endedAt(it.timestamp, it.pid)) }
    }

    /**
     * Whether a close is worth a message. A crash or a freeze always is. Android also closes apps to make room
     * for others or to save battery, all day long and without any harm when nothing is going on: that only counts
     * when the user could see it, or when it cut off a recording or something they asked for. [state] is what the
     * app itself noted; without it (a run from an older version) Android's own rating decides.
     */
    internal fun worthShowing(reason: Int, status: Int, importance: Int, state: RunState?): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR -> true
        ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> noticed(importance, state)
        // Many phones report a close for memory as signal 9. Any other signal is a crash.
        ApplicationExitInfo.REASON_SIGNALED -> status != SIGKILL || noticed(importance, state)
        else -> false
    }

    private fun noticed(importance: Int, state: RunState?): Boolean =
        if (state != null) state.matters || importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        else importance <= RunningAppProcessInfo.IMPORTANCE_VISIBLE

    private const val SIGKILL = 9

    private val UNEXPECTED = setOf(
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
    )

    /**
     * Returns a report about the last unexpected close, if there is one the person hasn't seen yet.
     */
    fun pendingReport(context: Context): String? {
        val prefs = context.getSharedPreferences("diag", Context.MODE_PRIVATE)
        val lastSeen = prefs.getLong("lastExit", 0L)
        val closes = closes(context)
        closes.maxOfOrNull { it.info.timestamp }?.let { if (it > lastSeen) prefs.edit().putLong("lastExit", it).apply() }
        crashFile.takeIf { it.exists() }?.let { f ->
            val text = f.readText()
            f.delete()
            return text
        }
        val close = closes.filter { it.info.timestamp > lastSeen && it.shows }.maxByOrNull { it.info.timestamp } ?: return null
        val bad = close.info
        val sb = StringBuilder(header(context))
        sb.append("Type: ").append(reasonName(bad.reason)).append('\n')
        sb.append("When: ").append(Runs.stamp(bad.timestamp)).append('\n')
        sb.append(about(close.run, close.state))
        sb.append("Android's rating: ").append(bad.importance).append(", signal/status: ").append(bad.status).append('\n')
        sb.append("Memory at exit: ").append(if (bad.pss > 0) "${bad.pss / 1024} MB" else "Android gave no number").append('\n')
        bad.description?.takeIf { it.isNotBlank() }?.let { sb.append("Description: ").append(it).append('\n') }
        if (bad.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || bad.reason == ApplicationExitInfo.REASON_ANR) {
            runCatching {
                bad.traceInputStream?.use { input ->
                    val bytes = input.readBytes()
                    sb.append('\n').append(readableStrings(bytes))
                }
            }.onFailure { sb.append("(couldn't read trace: ${it.message})") }
        }
        sb.append(tail(close.run))
        return sb.toString().take(20000)
    }

    /**
     * Native crash traces arrive as a binary tombstone. Pull out the readable lines that matter:
     * the signal, the abort message and the backtrace frames (library + function names).
     */
    private fun readableStrings(bytes: ByteArray): String {
        val runs = mutableListOf<String>()
        val cur = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) cur.append(c.toChar()) else {
                if (cur.length >= 4) runs += cur.toString()
                cur.setLength(0)
            }
        }
        if (cur.length >= 4) runs += cur.toString()
        val interesting = runs.filter { s ->
            s.startsWith("SIG") || s.contains(".so") || s.contains("Abort") || s.contains("abort") ||
                s.contains("ggml") || s.contains("whisper") || s.contains("llama") || s.contains("Java_") ||
                s.contains("GGML") || s.contains("assert") || s.contains("_Z") || s.contains("fault")
        }
        val out = (if (interesting.isNotEmpty()) interesting else runs).distinct().take(80)
        return out.joinToString("\n")
    }

    private fun header(context: Context): String {
        val v = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        return "Vox Motif $v on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n"
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash (speech or summary engine)"
        ApplicationExitInfo.REASON_CRASH -> "app error"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android for low memory"
        ApplicationExitInfo.REASON_ANR -> "app not responding"
        ApplicationExitInfo.REASON_SIGNALED -> "stopped by a signal"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much battery or CPU use"
        else -> "reason $r"
    }
}
