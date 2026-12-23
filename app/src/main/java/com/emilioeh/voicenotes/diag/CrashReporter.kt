package com.emilioeh.voicenotes.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records why the app last closed unexpectedly, so the person can copy it and send it on.
 * Java/Kotlin crashes are caught by an uncaught-exception handler. Native crashes (in whisper.cpp
 * or llama.cpp) and out-of-memory kills are read from Android's exit records on the next start.
 * A "breadcrumb" file holds what the app was doing, since native crashes give no Kotlin stack.
 */
object CrashReporter {

    private lateinit var dir: File
    private val crumbFile get() = File(dir, "breadcrumb.txt")
    private val stepsFile get() = File(dir, "steps.txt")
    private val crashFile get() = File(dir, "crash.txt")

    fun install(context: Context) {
        dir = File(context.filesDir, "diag").apply { mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                crashFile.writeText(
                    header(context) +
                        "Type: app error on thread ${thread.name}\n" +
                        "Doing: ${breadcrumb()}\n\n" + sw.toString().take(10000) + nativeTail()
                )
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** A report the person can send even when nothing crashed: what the app did last and the engine log. */
    fun diagnostics(context: Context): String =
        header(context) + "Last activity: " + breadcrumb() + recentSteps() + nativeTail()

    /** Notes what the app is doing right now. Cheap; call on every phase change. */
    fun crumb(text: String) {
        runCatching {
            val line = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + " " + text
            crumbFile.writeText(line)
            // The last few steps too, so a report shows how long each one took, not only the last.
            val old = if (stepsFile.exists()) stepsFile.readLines().takeLast(STEPS_KEPT - 1) else emptyList()
            stepsFile.writeText((old + line).joinToString("\n"))
        }
    }

    private fun recentSteps(): String = runCatching {
        val lines = stepsFile.readLines().takeLast(STEPS_KEPT)
        if (lines.size < 2) "" else "\n\nRecent steps:\n" + lines.joinToString("\n")
    }.getOrDefault("")

    private const val STEPS_KEPT = 40

    private fun nativeTail(): String = runCatching {
        val lines = File(dir, "native.log").readLines().takeLast(40)
        if (lines.isEmpty()) "" else "\n\nEngine log:\n" + lines.joinToString("\n")
    }.getOrDefault("")

    private fun breadcrumb(): String = runCatching { crumbFile.readText() }.getOrDefault("unknown")

    /**
     * Returns a report about the last unexpected close, if there is one the person hasn't seen yet.
     */
    fun pendingReport(context: Context): String? {
        val prefs = context.getSharedPreferences("diag", Context.MODE_PRIVATE)
        crashFile.takeIf { it.exists() }?.let { f ->
            val text = f.readText()
            f.delete()
            markExitSeen(context, prefs)
            return text
        }
        if (Build.VERSION.SDK_INT < 30) return null
        val am = context.getSystemService(ActivityManager::class.java)
        val exits = runCatching { am.getHistoricalProcessExitReasons(null, 0, 5) }.getOrNull() ?: return null
        val lastSeen = prefs.getLong("lastExit", 0L)
        val bad = exits.firstOrNull { e ->
            e.timestamp > lastSeen && e.reason in setOf(
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_LOW_MEMORY,
                ApplicationExitInfo.REASON_ANR,
                ApplicationExitInfo.REASON_SIGNALED,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            )
        }
        exits.firstOrNull()?.let { prefs.edit().putLong("lastExit", it.timestamp).apply() }
        bad ?: return null
        val sb = StringBuilder(header(context))
        sb.append("Type: ").append(reasonName(bad.reason)).append('\n')
        sb.append("When: ").append(Date(bad.timestamp)).append('\n')
        sb.append("Signal/status: ").append(bad.status).append('\n')
        sb.append("Memory at exit: ").append(bad.pss / 1024).append(" MB\n")
        bad.description?.let { sb.append("Description: ").append(it).append('\n') }
        sb.append("Doing: ").append(breadcrumb()).append("\n\n")
        if (bad.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || bad.reason == ApplicationExitInfo.REASON_ANR) {
            runCatching {
                bad.traceInputStream?.use { input ->
                    val bytes = input.readBytes()
                    sb.append(readableStrings(bytes))
                }
            }.onFailure { sb.append("(couldn't read trace: ${it.message})") }
        }
        sb.append(nativeTail())
        return sb.toString().take(20000)
    }

    private fun markExitSeen(context: Context, prefs: android.content.SharedPreferences) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = context.getSystemService(ActivityManager::class.java)
        runCatching { am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() }.getOrNull()?.let {
            prefs.edit().putLong("lastExit", it.timestamp).apply()
        }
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
