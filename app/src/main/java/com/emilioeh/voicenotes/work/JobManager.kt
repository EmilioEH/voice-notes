package com.emilioeh.voicenotes.work

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.LlamaEngine
import com.emilioeh.voicenotes.ai.Summarizer
import com.emilioeh.voicenotes.ai.WhisperEngine
import com.emilioeh.voicenotes.audio.AudioDecoder
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.models.ModelKind
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicLong

sealed class Job {
    abstract val id: Long
    abstract val recordingId: String

    data class Transcribe(override val id: Long, override val recordingId: String) : Job()
    data class Generate(
        override val id: Long,
        override val recordingId: String,
        val type: OutputType,
        val question: String? = null,
    ) : Job()
}

data class JobProgress(
    val job: Job,
    val phase: String,
    val fraction: Float? = null,
    val liveText: String = "",
    val liveSegments: List<Segment> = emptyList(),
)

/**
 * Runs transcription and summary jobs one at a time, inside [ProcessingService] so they
 * keep going when the app is in the background.
 */
class JobManager(private val context: Context) {

    private val ids = AtomicLong(1)
    private val whisper = WhisperEngine()
    private val llama = LlamaEngine()

    private val _queue = MutableStateFlow<List<Job>>(emptyList())
    val queue: StateFlow<List<Job>> = _queue.asStateFlow()

    private val _current = MutableStateFlow<JobProgress?>(null)
    val current: StateFlow<JobProgress?> = _current.asStateFlow()

    /** Last error per recording, shown on its screen until the next job for it. */
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @Volatile private var cancelCurrent = false

    fun transcribe(recordingId: String) = enqueue(Job.Transcribe(ids.getAndIncrement(), recordingId))

    fun generate(recordingId: String, type: OutputType, question: String? = null) =
        enqueue(Job.Generate(ids.getAndIncrement(), recordingId, type, question))

    private fun enqueue(job: Job) {
        val dup = (_queue.value + listOfNotNull(_current.value?.job)).any { it.sameWorkAs(job) }
        if (dup) return
        _errors.value = _errors.value - job.recordingId
        _queue.value = _queue.value + job
        // Started as an ordinary service from the open app, then promoted to the foreground inside
        // the service. If Android refuses even that, run on a plain thread so the work still happens.
        val started = runCatching { context.startService(Intent(context, ProcessingService::class.java)) }
        if (started.isFailure) {
            com.emilioeh.voicenotes.diag.CrashReporter.crumb("service start refused: ${started.exceptionOrNull()?.message}")
            kotlin.concurrent.thread(name = "voice-notes-jobs-fallback") {
                do { if (!runQueue { }) break } while (_queue.value.isNotEmpty())
            }
        }
    }

    private fun Job.sameWorkAs(other: Job) = when {
        this is Job.Transcribe && other is Job.Transcribe -> recordingId == other.recordingId
        this is Job.Generate && other is Job.Generate ->
            recordingId == other.recordingId && type == other.type && question == other.question
        else -> false
    }

    fun cancel(job: Job) {
        if (_current.value?.job?.id == job.id) {
            cancelCurrent = true
            whisper.abort()
            llama.abort()
        } else {
            _queue.value = _queue.value.filterNot { it.id == job.id }
        }
    }

    fun cancelFor(recordingId: String) {
        _queue.value = _queue.value.filterNot { it.recordingId == recordingId }
        _current.value?.job?.takeIf { it.recordingId == recordingId }?.let { cancel(it) }
    }

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Called by ProcessingService on a background thread. Returns when the queue is empty, or
     * false straight away if another thread is already working through it.
     */
    fun runQueue(onUpdate: (JobProgress) -> Unit): Boolean {
        if (!running.compareAndSet(false, true)) return false
        try {
        while (true) {
            val job = synchronized(this) {
                val next = _queue.value.firstOrNull() ?: return@synchronized null
                _queue.value = _queue.value.drop(1)
                next
            } ?: break
            cancelCurrent = false
            var lastPhase = ""
            val update: (JobProgress) -> Unit = { p ->
                if (p.phase != lastPhase) {
                    lastPhase = p.phase
                    com.emilioeh.voicenotes.diag.CrashReporter.crumb("${describe(job)}: ${p.phase}")
                }
                _current.value = p
                onUpdate(p)
            }
            try {
                when (job) {
                    is Job.Transcribe -> runTranscribe(job, update)
                    is Job.Generate -> runGenerate(job, update)
                }
            } catch (c: CancelledException) {
                _messages.tryEmit("Stopped")
            } catch (c: Summarizer.Cancelled) {
                _messages.tryEmit("Stopped")
            } catch (c: AudioDecoder.DecodeCancelled) {
                _messages.tryEmit("Stopped")
            } catch (t: Throwable) {
                val msg = t.message ?: t.toString()
                _errors.value = _errors.value + (job.recordingId to msg)
                _messages.tryEmit(msg)
            } finally {
                _current.value = null
                com.emilioeh.voicenotes.diag.CrashReporter.crumb("finished ${describe(job)}")
            }
        }
        } finally {
            // Free model memory once there's nothing left to do.
            whisper.release()
            llama.release()
            running.set(false)
        }
        return true
    }

    private class CancelledException : Exception()

    private fun describe(job: Job): String {
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId)
        val what = when (job) {
            is Job.Transcribe -> "Transcript with " + (app.models.selected(ModelKind.WHISPER)?.name ?: "no model")
            is Job.Generate -> job.type.label + " with " + (app.models.selected(ModelKind.LLM)?.name ?: "no model")
        }
        val audio = rec?.let { "${it.audioFileName}, ${it.durationMs / 1000}s, ${app.store.audioFile(it).length() / 1024} KB" } ?: "?"
        return "$what ($audio)"
    }

    private fun runTranscribe(job: Job.Transcribe, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId) ?: return
        val model = app.models.selected(ModelKind.WHISPER)
            ?: throw IllegalStateException("Download a speech model first (Models, Speech tab).")
        val settings = app.settings.current

        update(JobProgress(job, "Preparing audio", 0f))
        val pcm = File(context.cacheDir, "pcm/${rec.id}.f32")
        try {
            val durationMs = AudioDecoder.decodeToPcm(
                app.store.audioFile(rec), pcm,
                isCancelled = { cancelCurrent },
                onProgress = { update(JobProgress(job, "Preparing audio", it)) },
            )
            if (durationMs <= 0) throw IllegalStateException("No audio found in this file")
            if (rec.durationMs <= 0) app.store.save(rec.copy(durationMs = durationMs))
            if (cancelCurrent) throw CancelledException()

            update(JobProgress(job, "Loading ${model.name}"))
            llama.release() // don't hold both models in memory at once
            whisper.load(app.models.file(model).absolutePath)
            if (cancelCurrent) throw CancelledException()

            val live = mutableListOf<Segment>()
            var pct = 0
            update(JobProgress(job, "Transcribing", 0f))
            val result = whisper.transcribe(
                pcm.absolutePath,
                language = settings.language,
                threads = settings.threads,
                beamSize = if (settings.accurateTranscription) 5 else 1,
                progressCb = { p ->
                    pct = p
                    update(JobProgress(job, "Transcribing", p / 100f, liveSegments = live.toList()))
                },
                segmentCb = { s ->
                    live += s
                    update(JobProgress(job, "Transcribing", pct / 100f, liveSegments = live.toList()))
                },
            ) ?: throw CancelledException()

            val (segments, lang) = result
            if (segments.isEmpty()) throw IllegalStateException("No speech was recognized in this recording")
            app.store.saveTranscript(rec.id, segments, model.name, lang.ifBlank { null })
            _messages.tryEmit("Transcript ready: ${rec.title}")
        } finally {
            pcm.delete()
        }
    }

    private fun runGenerate(job: Job.Generate, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId) ?: return
        val segments = app.store.transcript(rec.id)
            ?: throw IllegalStateException("Transcribe the recording first")
        val model = app.models.selected(ModelKind.LLM)
            ?: throw IllegalStateException("Download a summary model first (Models, Summaries tab).")
        val settings = app.settings.current

        update(JobProgress(job, "Loading ${model.name}"))
        whisper.release()
        llama.load(app.models.file(model).absolutePath, settings.contextSize, settings.threads)
        if (cancelCurrent) throw CancelledException()

        var phase = "Starting"
        var fraction: Float? = null
        val live = StringBuilder()
        val summarizer = Summarizer(
            llama, settings.temperature,
            onPhase = { p, f ->
                phase = p; fraction = f
                update(JobProgress(job, phase, fraction, live.toString()))
            },
            onText = { t ->
                live.append(t)
                update(JobProgress(job, phase, fraction, live.toString()))
            },
        )
        val text = summarizer.run(job.type, segments, job.question)
        val header = "_Made with ${model.name}_\n\n"
        app.store.saveOutput(rec.id, job.type, header + text, job.question)
        _messages.tryEmit("${job.type.label} ready: ${rec.title}")
    }
}
