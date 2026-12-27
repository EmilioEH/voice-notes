package com.emilioeh.voicenotes.work

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.BigModel
import com.emilioeh.voicenotes.diag.CrashReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Builds the knowledge index while the phone charges. Android starts it once the charger is in
 * and stops it when the charger comes out; the work picks up where it left off next time.
 */
class IndexJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var stopped = false
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        CrashReporter.now { copy(charging = true) }
        CrashReporter.crumb("work while charging: started")
        val app = application as VoiceNotesApp
        job = scope.launch {
            var left = 0
            try {
                // Never beside a recording, when the phone's memory goes to the live text, or while a page is read aloud.
                val busy = { stopped || RecordingService.recording || BigModel.reading }
                left = app.knowledge.indexPending(shouldStop = busy)
                if (!busy()) app.folderIdeas.nameIfWaiting()
                // The next couple of hours of what's being listened to, then links, then the rest of the pieces.
                if (!busy()) app.jobs.prepareAloudNow(com.emilioeh.voicenotes.data.Aloud.FIRST, busy)
                // Then connections, the heavier model work, while the phone is still charging.
                val links = app.connections
                links.ensureLoaded()
                links.refreshStatus()
                if (!busy() && links.modelsReady && links.hasWork) {
                    app.jobs.findConnectionsNow { busy() }
                    if (links.hasWork && links.status.value.error == null) left++
                }
                if (!busy()) app.jobs.prepareAloudNow(Int.MAX_VALUE, busy)
                if (app.jobs.aloudModel != null && app.aloud.waiting()) left++
            } catch (t: Throwable) {
                CrashReporter.crumb("index job: $t")
            } finally {
                CrashReporter.now { copy(charging = false) }
                CrashReporter.crumb("work while charging: ended" + if (stopped) ", stopped by Android" else "")
                if (!stopped) jobFinished(params, left > 0 || RecordingService.recording || BigModel.reading)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        // Ask to run again next time the conditions hold, if anything is left.
        return true
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 4201

        /**
         * Asks Android to run the indexing and link finding the next time the phone is charging and not
         * in use (usually overnight). Picking the phone up or unplugging it stops the work.
         */
        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            // A job asked for by an older version may lack the "not in use" condition: replace it.
            if (js.getPendingJob(JOB_ID)?.isRequireDeviceIdle == true) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, IndexJobService::class.java))
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .build()
            runCatching { js.schedule(info) }
        }
    }
}
