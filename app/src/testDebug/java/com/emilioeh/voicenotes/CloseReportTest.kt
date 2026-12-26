package com.emilioeh.voicenotes

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.diag.RunState
import com.emilioeh.voicenotes.diag.Runs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.io.File

/** Which closes get a message, and what the report says about them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloseReportTest {
    private val app get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>()
    private val t0 = 1_790_000_000_000L
    private val low = ApplicationExitInfo.REASON_LOW_MEMORY
    private val signal = ApplicationExitInfo.REASON_SIGNALED

    @Before fun clean() {
        File(app.filesDir, "diag").deleteRecursively()
        app.getSharedPreferences("diag", 0).edit().clear().commit()
    }

    private fun closed(at: Long, pid: Int, reason: Int, importance: Int, status: Int = 0) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setPid(pid).setReason(reason).setImportance(importance).setStatus(status).setTimestamp(at).build(),
        )

    private fun show(reason: Int, importance: Int = 400, status: Int = 0, state: RunState? = RunState()) =
        CrashReporter.worthShowing(reason, status, importance, state)

    @Test fun ordinaryCloses_stayQuiet() {
        for (r in listOf(low, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)) {
            assertFalse(show(r))
            assertFalse("the charging work goes on another night", show(r, importance = 230, state = RunState(charging = true, model = "a.gguf")))
            assertFalse("no notes from an older version", show(r, importance = 230, state = null))
        }
        assertFalse(show(signal, status = 9))
        assertFalse(show(ApplicationExitInfo.REASON_USER_REQUESTED, state = RunState(onScreen = true)))
    }

    @Test fun closesThatMatter_show() {
        for ((r, st) in listOf(low to 0, signal to 9)) {
            assertTrue(show(r, status = st, state = RunState(onScreen = true)))
            assertTrue(show(r, status = st, state = RunState(recording = true)))
            assertTrue(show(r, status = st, state = RunState(work = listOf("working on: Notes"))))
            assertTrue("Android saw it in front", show(r, status = st, importance = 100))
            assertTrue(show(r, status = st, importance = 100, state = null))
        }
    }

    @Test fun realCrashes_alwaysShow() {
        for (r in listOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)) {
            assertTrue(show(r)); assertTrue(show(r, state = null)); assertTrue(show(r, state = RunState(charging = true)))
        }
        assertTrue("another signal is a crash", show(signal, status = 11))
    }

    /** As on Dec 26: closed at night in the background, then the charging work ran twice before the app was opened. */
    @Test fun aNightInTheBackground_noMessage_butInTheLog() {
        CrashReporter.install(app, t0, 11)
        CrashReporter.crumb("opened a page")
        closed(t0 + 60_000, 11, low, 400)
        CrashReporter.install(app, t0 + 120_000, 12)
        CrashReporter.now { copy(charging = true) }
        CrashReporter.crumb("connections: Finding claims to check, 5 of 20")
        closed(t0 + 180_000, 12, low, 230)
        CrashReporter.install(app, t0 + 240_000, 13)
        assertNull(CrashReporter.pendingReport(app))
        val log = CrashReporter.diagnostics(app)
        assertTrue(log, Runs.stamp(t0 + 60_000) + " closed by Android for low memory, in the background, doing nothing (an ordinary close, no message)" in log)
        assertTrue(log, Runs.stamp(t0 + 180_000) + " closed by Android for low memory, in the background, doing its work for while the phone charges" in log)
        assertTrue(log, "Finding claims to check, 5 of 20" in log)
    }

    /** The report tells what ran before the close, never what ran after it. */
    @Test fun theReport_isAboutTheRunThatClosed() {
        CrashReporter.install(app, t0, 21)
        CrashReporter.now { copy(recording = true, model = "small.gguf") }
        CrashReporter.crumb("recording a meeting")
        CrashReporter.engineLog.writeText("2026-09-21 10:00:00 NOTE before")
        closed(t0 + 60_000, 21, low, 125)
        CrashReporter.install(app, t0 + 120_000, 22)
        CrashReporter.crumb("connections: something later")
        CrashReporter.engineLog.writeText("2026-09-21 12:00:00 NOTE after")
        closed(t0 + 180_000, 22, low, 400)
        CrashReporter.install(app, t0 + 240_000, 23)

        val r = CrashReporter.pendingReport(app)
        assertNotNull(r); r!!
        assertTrue(r, "Type: closed by Android for low memory" in r)
        assertTrue(r, "When: ${Runs.stamp(t0 + 60_000)}" in r)
        assertTrue(r, "Vox Motif was: in the background, recording" in r)
        assertTrue(r, "Large model in memory: small.gguf" in r)
        assertTrue(r, Regex("Last step before it closed: \\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d recording a meeting").containsMatchIn(r))
        assertTrue(r, "Memory at exit: Android gave no number" in r)
        assertTrue(r, "NOTE before" in r)
        assertFalse(r, "later" in r || "NOTE after" in r)
        assertNull("only once", CrashReporter.pendingReport(app))
    }

    /** The first open after updating: the run that closed kept no notes of its own. */
    @Test fun aCloseFromBeforeTheUpdate() {
        closed(t0, 31, low, 400)
        CrashReporter.install(app, t0 + 60_000, 32)
        assertNull(CrashReporter.pendingReport(app))
        closed(t0 + 120_000, 33, ApplicationExitInfo.REASON_CRASH_NATIVE, 400, 6)
        val r = CrashReporter.pendingReport(app)!!
        assertTrue(r, "Vox Motif was: not known" in r && "Last step before it closed: not known" in r)
    }

    @Test fun whatTheAppIsUpTo_isKeptAsItChanges() {
        CrashReporter.install(app, t0, 41)
        CrashReporter.now { copy(onScreen = true) }
        CrashReporter.working("working on: Notes", true)
        val run = Runs(File(app.filesDir, "diag/runs")).all().last()
        assertEquals(RunState(onScreen = true, work = listOf("working on: Notes")), run.state)
        CrashReporter.working("working on: Notes", false)
        CrashReporter.now { copy(onScreen = false) }
        assertFalse(run.state!!.matters)
        assertEquals("in the background, doing nothing", run.state!!.describe())
    }

    @Test fun oldRuns_areCleared() {
        repeat(40) { CrashReporter.install(app, t0 + it * 1000, 100 + it) }
        val kept = Runs(File(app.filesDir, "diag/runs")).all()
        assertEquals(24, kept.size)
        assertEquals(139, kept.last().pid)
    }
}
