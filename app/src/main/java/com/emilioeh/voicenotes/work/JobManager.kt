package com.emilioeh.voicenotes.work

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.LlamaEngine
import com.emilioeh.voicenotes.ai.NotesMaker
import com.emilioeh.voicenotes.ai.Summarizer
import com.emilioeh.voicenotes.ai.SherpaEngine
import com.emilioeh.voicenotes.ai.SpeakerDiarizer
import com.emilioeh.voicenotes.ai.WhisperEngine
import com.emilioeh.voicenotes.diag.RunSampler
import com.emilioeh.voicenotes.diag.TranscriptRun
import com.emilioeh.voicenotes.models.SpeechEngine
import com.emilioeh.voicenotes.audio.AudioDecoder
import com.emilioeh.voicenotes.data.FolderNaming
import com.emilioeh.voicenotes.data.NotesFormat
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.models.ModelKind
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.concurrent.atomic.AtomicLong

sealed class Job {
    abstract val id: Long
    abstract val recordingId: String

    /** [auto] means a summary and to-dos follow when a summary model is downloaded. */
    data class Transcribe(override val id: Long, override val recordingId: String, val auto: Boolean = false) : Job()
    /** Finds speakers again for an existing transcript. [speakers] is how many people, or 0 to guess. */
    data class Speakers(override val id: Long, override val recordingId: String, val speakers: Int) : Job()
    data class Generate(
        override val id: Long,
        override val recordingId: String,
        val type: OutputType,
        val question: String? = null,
        /** Part of making notes automatically; only the last step posts a notification. */
        val auto: Boolean = false,
        val last: Boolean = false,
    ) : Job()
    /** Names the new folders the app suggests on Home, with the language model. Not about one recording. */
    data class NameFolders(override val id: Long, override val recordingId: String = FOLDER_IDEAS) : Job()
    /** Writes the daily recap's short paragraph for one day (an epoch day). Not about one recording. */
    data class Recap(override val id: Long, val day: Long, override val recordingId: String = RECAP + day) : Job()
    /** Finds connections between key points across recordings and readings. Not about one recording. */
    data class Connections(override val id: Long, override val recordingId: String = CONNECTIONS) : Job()

    companion object {
        const val FOLDER_IDEAS = "folder-ideas"
        const val RECAP = "recap-"
        const val CONNECTIONS = "connections"
    }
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

    /** How the last notes run went: questions asked and prompt tokens carried over instead of read again. */
    @Volatile var lastNotesStats: Pair<Int, Int>? = null
        private set
    private val whisper = WhisperEngine()
    private val sherpa = SherpaEngine()
    private val llama = LlamaEngine("the job engine").also { e ->
        e.giveUp = { cancelCurrent }
        e.onWait = {
            val why = if (com.emilioeh.voicenotes.ai.BigModel.reading) "Waiting until you pause what's being read" else "Waiting for listening to free the model"
            _current.value?.let { p -> _current.value = p.copy(phase = why) }
        }
    }
    private val diarizer = SpeakerDiarizer()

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

    /** The charging job is finding links: nobody asked for it, and it goes on another night. */
    @Volatile private var byItself = false

    /** What the user would miss if the app closed now, or null. New folder names are found again by themselves too. */
    val asked: kotlinx.coroutines.flow.Flow<String?> = _current.map { it?.job }.distinctUntilChanged().map { job ->
        job?.takeIf { !byItself && it !is Job.NameFolders }?.let { "working on: ${describe(it).substringBefore(" (")}" }
    }

    fun transcribe(recordingId: String) = enqueue(Job.Transcribe(ids.getAndIncrement(), recordingId))

    /**
     * Makes notes from a recording: transcript and speakers, then a summary with a title, then to-dos.
     * The summary steps only run when a summary model is downloaded.
     */
    fun makeNotes(recordingId: String) {
        val app = VoiceNotesApp.instance
        if (app.store.transcript(recordingId) == null) {
            enqueue(Job.Transcribe(ids.getAndIncrement(), recordingId, auto = true))
        } else {
            queueSummaries(recordingId)
        }
    }

    /** Called when a recording stops or comes in from the Notra: makes notes if that's turned on and possible. */
    fun autoProcess(recordingId: String) {
        val app = VoiceNotesApp.instance
        if (!app.settings.current.autoProcess) return
        if (app.models.selected(ModelKind.WHISPER) == null) return
        makeNotes(recordingId)
    }

    /**
     * A recording whose transcript was written while recording: saving it (with the speaker check)
     * goes first in line, since it takes seconds, then the notes if that's turned on.
     */
    fun afterLive(recordingId: String) {
        enqueue(Job.Transcribe(ids.getAndIncrement(), recordingId, auto = VoiceNotesApp.instance.settings.current.autoProcess), first = true)
    }

    private fun queueSummaries(recordingId: String) {
        val app = VoiceNotesApp.instance
        if (app.models.selected(ModelKind.LLM) == null) return
        val store = app.store
        // One job reads the transcript once and writes every section of the notes.
        if (store.output(recordingId, OutputType.SUMMARY) == null || store.output(recordingId, OutputType.TODOS) == null) {
            enqueue(Job.Generate(ids.getAndIncrement(), recordingId, OutputType.SUMMARY, auto = true, last = true))
        }
    }

    fun findSpeakers(recordingId: String, speakers: Int) =
        enqueue(Job.Speakers(ids.getAndIncrement(), recordingId, speakers))

    fun generate(recordingId: String, type: OutputType, question: String? = null) =
        enqueue(Job.Generate(ids.getAndIncrement(), recordingId, type, question))

    /** Names suggested new folders with the language model (see FolderIdeas). */
    fun nameFolderIdeas() = enqueue(Job.NameFolders(ids.getAndIncrement()))

    /** Writes (or writes again) the recap paragraph for [day] with the language model. */
    fun writeRecap(day: java.time.LocalDate) {
        if (VoiceNotesApp.instance.models.selected(ModelKind.LLM) == null) return
        enqueue(Job.Recap(ids.getAndIncrement(), day.toEpochDay()))
    }

    /** Finds connections now (see data/Connections). */
    fun findConnections() {
        if (!VoiceNotesApp.instance.connections.modelsReady) return
        enqueue(Job.Connections(ids.getAndIncrement()))
    }

    /**
     * Finds connections on the calling thread, for the charging job. Returns false straight away when
     * other work is running, so it never competes with a recording's notes.
     */
    fun findConnectionsNow(shouldStop: () -> Boolean): Boolean {
        if (_queue.value.isNotEmpty() || !running.compareAndSet(false, true)) return false
        val job = Job.Connections(ids.getAndIncrement())
        try {
            cancelCurrent = false
            byItself = true
            llama.giveUp = { cancelCurrent || shouldStop() }
            runConnections(job, { _current.value = it }, shouldStop)
        } catch (t: Throwable) {
            com.emilioeh.voicenotes.diag.CrashReporter.crumb("connections while charging: $t")
        } finally {
            _current.value = null
            llama.release()
            llama.giveUp = { cancelCurrent }
            byItself = false
            running.set(false)
        }
        // Anything queued meanwhile still runs.
        if (_queue.value.isNotEmpty()) runCatching { context.startService(Intent(context, ProcessingService::class.java)) }
        return true
    }

    /** The model that marks tones and settles look-alike words: the one that finds key points for links. */
    val aloudModel get() = VoiceNotesApp.instance.models.let { m -> m.byId(com.emilioeh.voicenotes.models.ModelCatalog.LINKS_LLM_ID)?.takeIf { it.id in m.installed.value } }

    /** Gets pieces ready to be read with feeling, on the charging job's own thread, at most [most] parts. */
    suspend fun prepareAloudNow(most: Int, shouldStop: () -> Boolean) {
        val app = VoiceNotesApp.instance
        val model = aloudModel ?: return
        if (!app.aloud.waiting() || _queue.value.isNotEmpty() || !running.compareAndSet(false, true)) return
        com.emilioeh.voicenotes.diag.CrashReporter.working("getting books ready to read aloud", true)
        try {
            cancelCurrent = false
            byItself = true
            val stop = { cancelCurrent || shouldStop() }
            llama.giveUp = stop
            whisper.release()
            sherpa.release()
            com.emilioeh.voicenotes.listen.Said.load(context)
            var loaded = false
            app.aloud.work(most, stop) { system, user, maxTokens ->
                if (stop()) return@work null
                if (!loaded) {
                    llama.load(app.models.file(model).absolutePath, com.emilioeh.voicenotes.data.Connections.CONTEXT, app.settings.current.threads, light = true)
                    loaded = true
                }
                timed(which = "tones") { llama.generate(system, user, maxTokens, 0.2f, { _, _ -> }, { }) }?.let { Summarizer.cleanOutput(it) }
            }
        } catch (t: Throwable) {
            com.emilioeh.voicenotes.diag.CrashReporter.crumb("tones while charging: $t")
        } finally {
            llama.release()
            llama.giveUp = { cancelCurrent }
            byItself = false
            running.set(false)
            com.emilioeh.voicenotes.diag.CrashReporter.working("getting books ready to read aloud", false)
            app.mirror.touch()
        }
        if (_queue.value.isNotEmpty()) runCatching { context.startService(Intent(context, ProcessingService::class.java)) }
    }

    private fun enqueue(job: Job, first: Boolean = false) {
        val dup = (_queue.value + listOfNotNull(_current.value?.job)).any { it.sameWorkAs(job) }
        if (dup) return
        _errors.value = _errors.value - job.recordingId
        _queue.value = if (first) listOf(job) + _queue.value else _queue.value + job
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
        this is Job.Speakers && other is Job.Speakers -> recordingId == other.recordingId
        this is Job.NameFolders && other is Job.NameFolders -> true
        this is Job.Recap && other is Job.Recap -> day == other.day
        this is Job.Connections && other is Job.Connections -> true
        this is Job.Generate && other is Job.Generate ->
            recordingId == other.recordingId && (type == other.type || (type.isNotes && other.type.isNotes)) && question == other.question
        else -> false
    }

    fun cancel(job: Job) {
        if (_current.value?.job?.id == job.id) {
            cancelCurrent = true
            whisper.abort()
            sherpa.abort()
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
            // Nothing new starts while the mic is on: the live text and the transcript being
            // written while recording need the phone's memory and quiet, and the big models don't fit beside them.
            waitWhileRecording()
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
                    is Job.Speakers -> runSpeakers(job, update)
                    is Job.Generate -> runGenerate(job, update)
                    is Job.NameFolders -> runNameFolders(job, update)
                    is Job.Recap -> runRecap(job, update)
                    is Job.Connections -> runConnections(job, update) { false }
                }
            } catch (c: CancelledException) {
                _messages.tryEmit("Stopped")
            } catch (c: com.emilioeh.voicenotes.data.Connections.Stopped) {
                _messages.tryEmit("Stopped")
            } catch (c: Summarizer.Cancelled) {
                _messages.tryEmit("Stopped")
            } catch (c: AudioDecoder.DecodeCancelled) {
                _messages.tryEmit("Stopped")
            } catch (c: LlamaEngine.GaveUp) {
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
            sherpa.release()
            llama.release()
            running.set(false)
        }
        return true
    }

    private fun waitWhileRecording() {
        if (!RecordingService.recording) return
        _current.value = null
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("jobs wait while recording")
        while (RecordingService.recording) Thread.sleep(1_000)
    }

    private class CancelledException : Exception()

    private fun describe(job: Job): String {
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId)
        val what = when (job) {
            is Job.Transcribe -> "Transcript with " + (app.models.selected(ModelKind.WHISPER)?.name ?: "no model")
            is Job.Speakers -> "Speaker labels"
            is Job.Generate -> (if (job.type.isNotes) "Notes" else job.type.label) + " with " + (app.models.selected(ModelKind.LLM)?.name ?: "no model")
            is Job.NameFolders -> return "Folder names with " + (app.models.selected(ModelKind.LLM)?.name ?: "no model")
            is Job.Connections -> return "Connections with Gemma 4 E2B, EmbeddingGemma 2, Qwen3 4B and Gemma 4 E4B"
            is Job.Recap -> return "Daily recap for ${java.time.LocalDate.ofEpochDay(job.day)} with " + (app.models.selected(ModelKind.LLM)?.name ?: "no model")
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

        // Measurements for the Runs screen.
        val startedAt = System.currentTimeMillis()
        val battery0 = RunSampler.battery(context)
        val sampler = RunSampler(context) { app.isForeground }.also { it.start() }
        var audioMs = rec.durationMs
        var prepMs = 0L
        var loadMs = 0L
        var transcribeMs = 0L
        var outcome = "failed"
        var error: String? = null
        var segmentsOut: List<Segment> = emptyList()
        var langOut: String? = null
        var speakerMs = 0L
        var speakersFound = 0

        // Written while recording: the words are done, only the speaker check and saving are left.
        val liveResult = LiveSession.result(app.store.dir(rec.id))?.takeIf { r ->
            r.segments.isNotEmpty() && LiveSession.pcmFile(app, rec.id).length() == r.samples * 4 &&
                model.engine == SpeechEngine.SHERPA_NEMO
        }
        if (liveResult != null) {
            try {
                runLiveTranscript(job, rec, liveResult, update)
                return
            } catch (c: CancelledException) {
                throw c
            } catch (t: Throwable) {
                com.emilioeh.voicenotes.diag.CrashReporter.crumb("live transcript failed, running the whole file: $t")
            } finally {
                LiveSession.clear(app, rec.id)
            }
        } else {
            LiveSession.clear(app, rec.id)
            // A transcript from another run: words to check from an earlier live pass no longer line up.
            File(app.store.dir(rec.id), LiveSession.UNSURE).delete()
        }

        update(JobProgress(job, "Preparing audio", 0f))
        val pcm = File(context.cacheDir, "pcm/${rec.id}.f32")
        try {
            var t0 = System.currentTimeMillis()
            val durationMs = AudioDecoder.decodeToPcm(
                app.store.audioFile(rec), pcm,
                isCancelled = { cancelCurrent },
                onProgress = { update(JobProgress(job, "Preparing audio", it)) },
            )
            prepMs = System.currentTimeMillis() - t0
            if (durationMs <= 0) throw IllegalStateException("No audio found in this file")
            audioMs = durationMs
            if (rec.durationMs <= 0) app.store.save(rec.copy(durationMs = durationMs))
            if (cancelCurrent) throw CancelledException()

            update(JobProgress(job, "Loading ${model.name}"))
            llama.release() // don't hold two models in memory at once
            t0 = System.currentTimeMillis()
            when (model.engine) {
                SpeechEngine.WHISPER_CPP -> {
                    sherpa.release()
                    whisper.load(app.models.file(model).absolutePath)
                }
                SpeechEngine.SHERPA_NEMO -> {
                    whisper.release()
                    val f = model.allFiles
                    sherpa.load(app.models.dir(model), f[0], f[1], f[2], f[3], settings.threads)
                }
            }
            loadMs = System.currentTimeMillis() - t0
            if (cancelCurrent) throw CancelledException()

            val live = mutableListOf<Segment>()
            var pct = 0
            update(JobProgress(job, "Transcribing", 0f))
            val progressCb: (Int) -> Unit = { p ->
                pct = p
                update(JobProgress(job, "Transcribing", p / 100f, liveSegments = live.toList()))
            }
            val segmentCb: (Segment) -> Unit = { s ->
                live += s
                update(JobProgress(job, "Transcribing", pct / 100f, liveSegments = live.toList()))
            }
            t0 = System.currentTimeMillis()
            val (segments, lang) = when (model.engine) {
                SpeechEngine.WHISPER_CPP -> whisper.transcribe(
                    pcm.absolutePath,
                    language = settings.language,
                    threads = settings.threads,
                    beamSize = if (settings.accurateTranscription) 5 else 1,
                    progressCb = progressCb,
                    segmentCb = segmentCb,
                ) ?: throw CancelledException()
                SpeechEngine.SHERPA_NEMO ->
                    (sherpa.transcribe(pcm.absolutePath, progressCb, segmentCb) ?: throw CancelledException()) to ""
            }
            transcribeMs = System.currentTimeMillis() - t0

            if (segments.isEmpty()) throw IllegalStateException("No speech was recognized in this recording")
            langOut = lang.ifBlank { null }

            // Speaker labels, when turned on and downloaded. A problem here never loses the transcript.
            var labeled = segments
            var diarized: SpeakerDiarizer.Output? = null
            var speakerNote: String? = null
            val speakerModel = app.models.selected(ModelKind.SPEAKER)
            if (settings.speakerLabels && speakerModel != null && !cancelCurrent) {
                whisper.release()
                sherpa.release()
                update(JobProgress(job, "Finding speakers", 0f, liveSegments = segments))
                t0 = System.currentTimeMillis()
                try {
                    val out = diarizer.run(
                        app.models.dir(speakerModel), pcm.absolutePath, settings.speakerCount, settings.threads,
                    ) { f -> update(JobProgress(job, "Finding speakers", f, liveSegments = segments)) }
                    if (!cancelCurrent) {
                        diarized = out
                        labeled = com.emilioeh.voicenotes.data.Speakers.assign(segments, out.turns)
                        speakersFound = com.emilioeh.voicenotes.data.Speakers.ids(labeled).size
                    } else speakerNote = "Saved the transcript without speaker labels"
                } catch (e: SpeakerDiarizer.TooLong) {
                    speakerNote = e.message
                } catch (t: Throwable) {
                    speakerNote = "Couldn't tell the speakers apart: ${t.message ?: t}"
                    com.emilioeh.voicenotes.diag.CrashReporter.crumb("speakers failed: $t")
                }
                speakerMs = System.currentTimeMillis() - t0
            }

            segmentsOut = labeled
            val kept = app.store.saveTranscript(rec.id, labeled, model.name, langOut)
            diarized?.let { d -> rememberVoices(rec.id, d)?.let { speakerNote = speakerNote ?: it } }
            outcome = "finished"
            speakerNote?.let { _messages.tryEmit(it) }
            keptNote(kept.edits, kept.names)?.let { _messages.tryEmit(it) }
            val more = job.auto && app.models.selected(ModelKind.LLM) != null
            if (more) {
                queueSummaries(rec.id)
            } else {
                _messages.tryEmit("Transcript ready: ${rec.title}")
                runCatching { Notifier.ready(context, rec.id, Notifier.KIND_TRANSCRIPT) }
            }
        } catch (c: CancelledException) {
            outcome = "stopped"
            throw c
        } catch (c: AudioDecoder.DecodeCancelled) {
            outcome = "stopped"
            throw c
        } catch (t: Throwable) {
            error = t.message ?: t.toString()
            throw t
        } finally {
            pcm.delete()
            sampler.stop()
            runCatching {
                val battery1 = RunSampler.battery(context)
                val text = segmentsOut.joinToString(" ") { it.text.trim() }
                app.runs.add(
                    TranscriptRun(
                        id = app.runs.newId(),
                        startedAt = startedAt,
                        recordingId = rec.id,
                        recordingTitle = rec.title,
                        modelId = model.id,
                        modelName = model.name,
                        engine = model.engine.label,
                        audioMs = audioMs,
                        prepMs = prepMs,
                        loadMs = loadMs,
                        transcribeMs = transcribeMs,
                        threads = settings.threads,
                        carefulMode = settings.accurateTranscription && model.engine == SpeechEngine.WHISPER_CPP,
                        languageSetting = if (model.engine == SpeechEngine.WHISPER_CPP) settings.language else "auto",
                        languageDetected = langOut,
                        words = if (text.isBlank()) 0 else text.split(Regex("\\s+")).size,
                        segments = segmentsOut.size,
                        outcome = outcome,
                        error = error,
                        peakMemoryMb = (sampler.peakRssKb / 1024).toInt(),
                        batteryStart = battery0.percent,
                        batteryEnd = battery1.percent,
                        tempStartC = battery0.tempC,
                        tempEndC = battery1.tempC,
                        worstThermal = sampler.worstThermal,
                        charging = battery0.charging || battery1.charging,
                        backgroundPercent = sampler.backgroundPercent,
                        appVersion = runCatching {
                            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                        }.getOrNull() ?: "",
                        speakerMs = speakerMs,
                        speakers = speakersFound,
                    ),
                    if (outcome == "finished") text else null,
                )
            }
        }
    }

    /**
     * Saves a transcript written while recording: the speaker check runs on what the live pass
     * found, then the notes follow as after any transcript.
     */
    private fun runLiveTranscript(job: Job.Transcribe, rec: com.emilioeh.voicenotes.data.Recording, live: LiveSession.Result, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val settings = app.settings.current
        val startedAt = System.currentTimeMillis()
        val pcm = LiveSession.pcmFile(app, rec.id)
        var labeled = live.segments
        var diarized: SpeakerDiarizer.Output? = null
        var speakerNote: String? = null
        var speakerMs = 0L
        val speakerModel = app.models.selected(ModelKind.SPEAKER)
        if (settings.speakerLabels && speakerModel != null && !cancelCurrent) {
            update(JobProgress(job, "Finding speakers", 0f, liveSegments = labeled))
            val t0 = System.currentTimeMillis()
            try {
                val out = if (live.probs != null && live.frames > 0) {
                    diarizer.finishLive(app.models.dir(speakerModel), pcm.absolutePath, live.gain, live.probs, live.frames, settings.speakerCount, settings.threads)
                } else {
                    // Speaker labels came in after recording started: run them on the whole file.
                    diarizer.run(app.models.dir(speakerModel), pcm.absolutePath, settings.speakerCount, settings.threads) { f ->
                        update(JobProgress(job, "Finding speakers", f, liveSegments = labeled))
                    }
                }
                if (!cancelCurrent) {
                    diarized = out
                    labeled = com.emilioeh.voicenotes.data.Speakers.assign(labeled, out.turns)
                } else speakerNote = "Saved the transcript without speaker labels"
            } catch (e: SpeakerDiarizer.TooLong) {
                speakerNote = e.message
            } catch (t: Throwable) {
                speakerNote = "Couldn't tell the speakers apart: ${t.message ?: t}"
                com.emilioeh.voicenotes.diag.CrashReporter.crumb("speakers failed: $t")
            }
            speakerMs = System.currentTimeMillis() - t0
        }
        val kept = app.store.saveTranscript(rec.id, labeled, live.model.ifBlank { "Parakeet" }, null)
        diarized?.let { d -> rememberVoices(rec.id, d)?.let { speakerNote = speakerNote ?: it } }
        speakerNote?.let { _messages.tryEmit(it) }
        keptNote(kept.edits, kept.names)?.let { _messages.tryEmit(it) }
        runCatching {
            val text = labeled.joinToString(" ") { it.text.trim() }
            val battery = RunSampler.battery(context)
            app.runs.add(
                TranscriptRun(
                    id = app.runs.newId(),
                    startedAt = startedAt,
                    recordingId = rec.id,
                    recordingTitle = rec.title,
                    modelId = app.models.selected(ModelKind.WHISPER)?.id ?: "",
                    modelName = (live.model.ifBlank { "Parakeet" }) + " (while recording)",
                    engine = SpeechEngine.SHERPA_NEMO.label,
                    audioMs = live.samples * 1000 / 16000,
                    prepMs = 0, loadMs = 0, transcribeMs = 0,
                    threads = settings.threads,
                    carefulMode = false,
                    languageSetting = "auto",
                    languageDetected = null,
                    words = if (text.isBlank()) 0 else text.split(Regex("\\s+")).size,
                    segments = labeled.size,
                    outcome = "finished",
                    error = null,
                    peakMemoryMb = 0,
                    batteryStart = battery.percent,
                    batteryEnd = battery.percent,
                    tempStartC = battery.tempC,
                    tempEndC = battery.tempC,
                    worstThermal = 0,
                    charging = battery.charging,
                    backgroundPercent = 0,
                    appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "",
                    speakerMs = speakerMs,
                    speakers = com.emilioeh.voicenotes.data.Speakers.ids(labeled).size,
                ),
                text,
            )
        }
        if (job.auto && app.models.selected(ModelKind.LLM) != null) {
            queueSummaries(rec.id)
        } else {
            _messages.tryEmit("Transcript ready: ${rec.title}")
            runCatching { Notifier.ready(context, rec.id, Notifier.KIND_TRANSCRIPT) }
        }
    }

    /** A short line when a re-run kept the user's fixes or speaker names. */
    private fun keptNote(edits: Boolean, names: Int): String? = when {
        edits && names > 0 -> "Kept your fixes and speaker names"
        edits -> "Kept your fixes to the transcript"
        names > 0 -> "Kept your speaker names"
        else -> null
    }

    /**
     * Keeps the voiceprints of a recording's speakers, and names the ones whose voice matches
     * someone the user named before. Returns a line saying who was recognized, or null.
     */
    private fun rememberVoices(id: String, out: SpeakerDiarizer.Output): String? = runCatching {
        val app = VoiceNotesApp.instance
        val final = app.store.transcript(id) ?: return null
        val voices = com.emilioeh.voicenotes.data.Voiceprints.byFinalSpeaker(final, out.turns, out.voices)
        val hadVoices = app.store.voices(id).isNotEmpty()
        app.store.saveVoices(id, voices)
        val names = app.store.speakerNames(id)
        // Names given before this recording had voices (an older recording, or named before its
        // speakers were found again) haven't taught a voice yet: they do now, once.
        if (!hadVoices) names.forEach { (k, name) -> voices[k]?.let { app.voiceprints.learn(name, it) } }
        val found = com.emilioeh.voicenotes.data.Voiceprints.Match.names(app.voiceprints.all(), voices, names)
        if (found.isEmpty()) return null
        app.store.saveSpeakerNames(id, names + found)
        val who = found.values.toList()
        "Recognized " + when (who.size) {
            1 -> who[0]
            2 -> "${who[0]} and ${who[1]}"
            else -> who.dropLast(1).joinToString(", ") + " and " + who.last()
        } + " by voice"
    }.onFailure { com.emilioeh.voicenotes.diag.CrashReporter.crumb("voices failed: $it") }.getOrNull()

    private fun runSpeakers(job: Job.Speakers, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId) ?: return
        val segments = app.store.transcript(rec.id)
            ?: throw IllegalStateException("Transcribe the recording first")
        val model = app.models.selected(ModelKind.SPEAKER)
            ?: throw IllegalStateException("Download Speaker labels first (Models, Speech tab).")
        val settings = app.settings.current

        update(JobProgress(job, "Preparing audio", 0f))
        val pcm = File(context.cacheDir, "pcm/${rec.id}.f32")
        try {
            AudioDecoder.decodeToPcm(
                app.store.audioFile(rec), pcm,
                isCancelled = { cancelCurrent },
                onProgress = { update(JobProgress(job, "Preparing audio", it)) },
            )
            if (cancelCurrent) throw CancelledException()
            whisper.release()
            sherpa.release()
            llama.release()
            update(JobProgress(job, "Finding speakers", 0f))
            val out = try {
                diarizer.run(app.models.dir(model), pcm.absolutePath, job.speakers, settings.threads) { f ->
                    update(JobProgress(job, "Finding speakers", f))
                }
            } catch (e: SpeakerDiarizer.TooLong) {
                throw IllegalStateException(e.message)
            }
            if (cancelCurrent) throw CancelledException()
            val names = app.store.saveSpeakers(rec.id, out.turns)
            val recognized = rememberVoices(rec.id, out)
            val n = com.emilioeh.voicenotes.data.Speakers.ids(app.store.transcript(rec.id).orEmpty()).size
            _messages.tryEmit(
                (if (n == 1) "Found 1 speaker" else "Found $n speakers") +
                    when (names) { 0 -> ""; 1 -> ", kept the name you gave"; else -> ", kept the $names names you gave" } +
                    (recognized?.let { ". $it" } ?: "")
            )
        } finally {
            pcm.delete()
        }
    }

    /**
     * Names each suggested new folder from its items' titles and a little of what they say. A failure
     * only leaves the name the app picked from its subject words.
     */
    private fun runNameFolders(job: Job.NameFolders, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val ideas = app.folderIdeas
        val todo = ideas.groupsToName()
        if (todo.isEmpty()) return
        val model = app.models.selected(ModelKind.LLM) ?: return
        val settings = app.settings.current
        update(JobProgress(job, "Naming folder ideas"))
        val done = HashSet<String>()
        try {
            whisper.release()
            sherpa.release()
            llama.load(app.models.file(model).absolutePath, settings.contextSize, settings.threads)
            for (g in todo) {
                if (cancelCurrent) throw CancelledException()
                val taken = ideas.folderNames()
                val out = llama.generate(FolderNaming.SYSTEM, FolderNaming.prompt(g.items, taken), 80, 0.2f, { _, _ -> }, { })
                    ?: throw CancelledException()
                val (name, why) = FolderNaming.parse(out, taken)
                ideas.setGroupName(g.id, name, why)
                done += g.id
            }
        } catch (c: CancelledException) {
            throw c
        } catch (t: Throwable) {
            com.emilioeh.voicenotes.diag.CrashReporter.crumb("folder names failed: $t")
        } finally {
            // Tried once either way, so a failure doesn't start the model again and again.
            todo.filter { it.id !in done }.forEach { ideas.setGroupName(it.id, null) }
        }
    }

    private fun runGenerate(job: Job.Generate, update: (JobProgress) -> Unit) {
        if (job.type.isNotes) return runNotes(job, update)
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId) ?: return
        val segments = app.store.transcript(rec.id)
            ?: throw IllegalStateException("Transcribe the recording first")
        val model = app.models.selected(ModelKind.LLM)
            ?: throw IllegalStateException("Download a summary model first (Models, Summaries tab).")
        val settings = app.settings.current

        update(JobProgress(job, "Loading ${model.name}"))
        whisper.release()
        sherpa.release()
        llama.load(app.models.file(model).absolutePath, settings.contextSize, settings.threads)
        if (cancelCurrent) throw CancelledException()

        var phase = "Starting"
        var fraction: Float? = null
        val live = StringBuilder()
        val names = app.store.speakerNames(rec.id)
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
        val text = summarizer.run(job.type, segments, job.question, names)
        val header = "_Made with ${model.name}_\n\n"
        app.store.saveOutput(rec.id, job.type, header + text, job.question)

        // A placeholder name like "Recording Dec 12, 9:14 AM" becomes a short title from the summary.
        var title = rec.title
        if (job.type == OutputType.SUMMARY && !cancelCurrent) {
            val latest = app.store.get(rec.id)
            if (latest != null && latest.needsTitle) {
                update(JobProgress(job, "Writing a title"))
                val t = runCatching { summarizer.title(text) }.getOrNull()
                if (!t.isNullOrBlank()) {
                    app.store.save(latest.copy(title = t, titleBy = com.emilioeh.voicenotes.data.Recording.TITLE_AI))
                    title = t
                }
            }
        }

        when {
            !job.auto -> {
                runCatching { Notifier.ready(context, rec.id, job.type.key) }
                _messages.tryEmit("${job.type.label} ready: $title")
            }
            job.last -> {
                runCatching { Notifier.ready(context, rec.id, Notifier.KIND_NOTES) }
                _messages.tryEmit("Notes ready: $title")
            }
        }
    }

    /** Overview, Key points, Decisions and To-dos from one read of the transcript. */
    private fun runNotes(job: Job.Generate, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val rec = app.store.get(job.recordingId) ?: return
        val segments = app.store.transcript(rec.id)
            ?: throw IllegalStateException("Transcribe the recording first")
        val model = app.models.selected(ModelKind.LLM)
            ?: throw IllegalStateException("Download a summary model first (Models, Summaries tab).")
        val settings = app.settings.current

        update(JobProgress(job, "Loading ${model.name}"))
        whisper.release()
        sherpa.release()
        llama.load(app.models.file(model).absolutePath, settings.contextSize, settings.threads)
        if (cancelCurrent) throw CancelledException()

        var phase = "Starting"
        var fraction: Float? = null
        val live = StringBuilder()
        val names = app.store.speakerNames(rec.id)
        val startedAt = System.currentTimeMillis()
        val maker = NotesMaker(
            llama, settings.temperature,
            onPhase = { p, f ->
                if (p != phase) live.clear()
                phase = p; fraction = f
                update(JobProgress(job, phase, fraction, live.toString()))
            },
            onText = { t ->
                live.append(t)
                update(JobProgress(job, phase, fraction, live.toString()))
            },
        )
        val notes = maker.run(segments, names)
        lastNotesStats = notes.asks to notes.reused
        android.util.Log.i("VoiceNotes", "notes trace:\n" + notes.trace)
        com.emilioeh.voicenotes.diag.CrashReporter.crumb(
            "notes: ${notes.asks} questions, ${notes.reused} tokens carried over, " +
                "${notes.decisions.size} decisions, ${notes.todos.size} to-dos, ${(System.currentTimeMillis() - startedAt) / 1000}s",
        )
        val header = "_Made with ${model.name}_\n\n"
        app.store.saveOutputs(
            rec.id,
            mapOf(
                OutputType.SUMMARY to header + NotesFormat.summaryWithMoments(notes.overview, notes.keyPoints, notes.asides, notes.kind),
                OutputType.DECISIONS to header + NotesFormat.decisionsWithSources(notes.decisions),
                OutputType.TODOS to header + NotesFormat.todosMarkdown(notes.todos),
            ),
            remove = setOf(OutputType.AGREEMENTS),
        )

        var title = rec.title
        if (!cancelCurrent) {
            val latest = app.store.get(rec.id)
            if (latest != null && latest.needsTitle) {
                update(JobProgress(job, "Writing a title"))
                val t = runCatching { maker.title(notes.overview, notes.keyPoints.map { it.first }) }.getOrNull()
                if (!t.isNullOrBlank()) {
                    app.store.save(latest.copy(title = t, titleBy = com.emilioeh.voicenotes.data.Recording.TITLE_AI))
                    title = t
                }
            }
        }

        if (!job.auto || job.last) {
            runCatching { Notifier.ready(context, rec.id, Notifier.KIND_NOTES) }
            _messages.tryEmit("Notes ready: $title")
        }

        // The day's recap paragraph now has new notes to cover; the model is still loaded, so it's quick.
        if (!cancelCurrent) writeRecap(com.emilioeh.voicenotes.data.DayRecap.dayOf(rec.createdAt))
    }

    /**
     * Writes a day's "In short" paragraph from the notes of that day's recordings. Quiet: no
     * notification, the recap page shows it when it's there.
     */
    private fun runConnections(job: Job.Connections, update: (JobProgress) -> Unit, shouldStop: () -> Boolean) {
        val app = VoiceNotesApp.instance
        val links = app.connections
        val model = app.models.byId(com.emilioeh.voicenotes.models.ModelCatalog.LINKS_LLM_ID) ?: return
        val checker = app.models.byId(com.emilioeh.voicenotes.models.ModelCatalog.LINKS_JUDGE_ID) ?: return
        val writerModel = app.models.byId(com.emilioeh.voicenotes.models.ModelCatalog.LINKS_WRITER_ID) ?: return
        val settings = app.settings.current
        update(JobProgress(job, "Looking for connections"))
        whisper.release()
        sherpa.release()
        var loaded = false
        var checkerLoaded = false
        var writerLoaded = false
        links.run(
            ask = ask@{ system, user, maxTokens, temperature ->
                if (cancelCurrent || shouldStop()) return@ask null
                if (!loaded) {
                    llama.load(app.models.file(model).absolutePath, com.emilioeh.voicenotes.data.Connections.CONTEXT, settings.threads, light = true)
                    loaded = true
                }
                timed(which = "points model") { llama.generate(system, user, maxTokens, temperature, { _, _ -> }, { }) }
                    ?.let { Summarizer.cleanOutput(it) }
            },
            releaseLanguageModel = { llama.release(); loaded = false },
            judge = judge@{ system, user, maxTokens, temperature ->
                if (cancelCurrent || shouldStop()) return@judge null
                if (!checkerLoaded) {
                    llama.load(app.models.file(checker).absolutePath, com.emilioeh.voicenotes.data.Connections.JUDGE_CONTEXT, settings.threads, light = true)
                    checkerLoaded = true
                }
                timed(which = "checker") { llama.generate(system, user, maxTokens, temperature, { _, _ -> }, { }) }
                    ?.let { Summarizer.cleanOutput(it) }
            },
            releaseJudge = { if (checkerLoaded) { llama.release(); checkerLoaded = false } },
            writer = writer@{ system, user, maxTokens, temperature ->
                if (cancelCurrent || shouldStop()) return@writer null
                if (!writerLoaded) {
                    llama.load(app.models.file(writerModel).absolutePath, com.emilioeh.voicenotes.data.Connections.WRITER_CONTEXT, settings.threads, light = true)
                    writerLoaded = true
                }
                timed(which = "writer") { llama.generate(system, user, maxTokens, temperature, { _, _ -> }, { }) }
                    ?.let { Summarizer.cleanOutput(it) }
            },
            releaseWriter = { if (writerLoaded) { llama.release(); writerLoaded = false } },
            shouldStop = { cancelCurrent || shouldStop() },
            progress = { phase, fraction -> update(JobProgress(job, phase, fraction)) },
        )
    }

    /** Runs one model answer and notes it in the troubleshooting log when it takes over a minute. */
    private fun <T> timed(which: String, block: () -> T): T {
        val started = System.currentTimeMillis()
        val out = block()
        val took = (System.currentTimeMillis() - started) / 1000
        if (took >= 60) com.emilioeh.voicenotes.diag.CrashReporter.crumb("connections: one $which answer took ${took}s")
        return out
    }

    private fun runRecap(job: Job.Recap, update: (JobProgress) -> Unit) {
        val app = VoiceNotesApp.instance
        val day = java.time.LocalDate.ofEpochDay(job.day)
        val recap = com.emilioeh.voicenotes.data.DayRecap.load(app.store, app.reads.reads.value, day, java.time.LocalDate.now())
        val withNotes = recap.notes.filter { it.hasNotes }
        if (withNotes.isEmpty()) return
        val stamp = com.emilioeh.voicenotes.data.DayRecap.stamp(app.store, withNotes.map { it.recording.id })
        if (app.recaps.get(day)?.stamp == stamp) return
        val model = app.models.selected(ModelKind.LLM) ?: return
        val settings = app.settings.current
        update(JobProgress(job, "Writing the daily recap"))
        whisper.release()
        sherpa.release()
        llama.load(app.models.file(model).absolutePath, settings.contextSize, settings.threads)
        if (cancelCurrent) throw CancelledException()
        // Fit the notes in the model's room: cut each recording's part until the question fits.
        val room = (llama.contextSize.coerceAtLeast(2048) - llama.countTokens(com.emilioeh.voicenotes.data.DayRecap.SYSTEM) - 400)
        var per = 1400
        var prompt = com.emilioeh.voicenotes.data.DayRecap.prompt(withNotes, recap.heard, per, recap.you)
        while (llama.countTokens(prompt) > room && per > 200) {
            per = per * 3 / 4
            prompt = com.emilioeh.voicenotes.data.DayRecap.prompt(withNotes, recap.heard, per, recap.you)
        }
        val live = StringBuilder()
        val out = llama.generate(
            com.emilioeh.voicenotes.data.DayRecap.SYSTEM, prompt, 260, settings.temperature.coerceAtMost(0.4f),
            { _, _ -> },
            { t -> live.append(t); update(JobProgress(job, "Writing the daily recap", null, live.toString())) },
        ) ?: throw CancelledException()
        val text = com.emilioeh.voicenotes.data.DayRecap.tidy(Summarizer.cleanOutput(out), if (com.emilioeh.voicenotes.data.DayRecap.allEveryday(withNotes)) 2 else 5)
        if (text.isBlank()) return
        app.recaps.save(day, com.emilioeh.voicenotes.data.WrittenRecap(text, stamp, System.currentTimeMillis(), model.name))
    }
}
