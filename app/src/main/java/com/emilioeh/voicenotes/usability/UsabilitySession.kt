package com.emilioeh.voicenotes.usability

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class Outcome(val label: String) { DONE("Done"), GAVE_UP("Couldn't do it"), SKIPPED("Skipped") }

/** Where the session is: reading the next task, doing it, rating it, filling in SUS, or finished. */
enum class Phase { BRIEF, RUNNING, RATING, SUS, ENDED }

data class TestEvent(val at: Long, val taskId: String?, val type: String, val detail: String = "")

data class TaskResult(
    val taskId: String,
    val outcome: Outcome,
    val startedAt: Long,
    val endedAt: Long,
    val pausedMs: Long,
    val seq: Int? = null,
    val comment: String = "",
) {
    val activeMs: Long get() = (endedAt - startedAt - pausedMs).coerceAtLeast(0)
}

data class UsabilitySession(
    val id: String,
    val startedAt: Long,
    val appVersion: String,
    val device: String,
    /** The features and flows chosen for this session, in order. */
    val queue: List<String> = UsabilityTasks.all.map { it.id },
    val phase: Phase = Phase.BRIEF,
    /** The task being read, done or rated; null once every task in the queue has a result. */
    val currentTaskId: String? = queue.firstOrNull(),
    val taskStartedAt: Long = 0,
    val pausedAt: Long? = null,
    val pausedMs: Long = 0,
    /** Set when the person says they're done or gave up, while they rate the task. */
    val pendingOutcome: Outcome? = null,
    val pendingEndedAt: Long = 0,
    val results: List<TaskResult> = emptyList(),
    val sus: List<Int?> = List(10) { null },
    val finalComment: String = "",
    val endedAt: Long? = null,
    val events: List<TestEvent> = emptyList(),
) {
    fun result(taskId: String) = results.lastOrNull { it.taskId == taskId }

    val currentTask: UsabilityTask? get() = currentTaskId?.let(UsabilityTasks::byId)

    val queuedTasks: List<UsabilityTask> get() = queue.mapNotNull(UsabilityTasks::byId)

    /** The next task in the queue without a result, after [after] and then from the top. */
    fun nextOpenTask(after: String?): String? {
        val ids = queue
        val start = if (after == null) 0 else ids.indexOf(after) + 1
        return (ids.drop(start) + ids.take(start)).firstOrNull { result(it) == null && it != after }
    }

    /** Time on the running task so far, without paused time. */
    fun elapsedMs(now: Long): Long {
        if (phase != Phase.RUNNING) return 0
        val pausedNow = pausedAt?.let { now - it } ?: 0
        return (now - taskStartedAt - pausedMs - pausedNow).coerceAtLeast(0)
    }

    val susScore: Double? get() = Scoring.sus(sus)
}

object Scoring {
    /** Standard SUS: odd items score (answer - 1), even items (5 - answer), the sum times 2.5. Null until all ten are answered. */
    fun sus(answers: List<Int?>): Double? {
        if (answers.size != 10 || answers.any { it == null || it !in 1..5 }) return null
        val sum = answers.mapIndexed { i, a -> if (i % 2 == 0) a!! - 1 else 5 - a!! }.sum()
        return sum * 2.5
    }

    /** A plain reading of a SUS score, after Bangor, Kortum and Miller's adjective scale. */
    fun susWords(score: Double): String = when {
        score >= 85 -> "excellent"
        score >= 72 -> "good"
        score >= 52 -> "OK"
        score >= 39 -> "poor"
        else -> "awful"
    }

    fun meanSeq(results: List<TaskResult>): Double? =
        results.mapNotNull { it.seq }.takeIf { it.isNotEmpty() }?.average()

    fun duration(ms: Long): String {
        val s = (ms / 1000).toInt()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}

// ---- saving ----

object SessionJson {
    fun write(s: UsabilitySession): String = JSONObject().apply {
        put("version", 1)
        put("id", s.id)
        put("startedAt", s.startedAt)
        put("appVersion", s.appVersion)
        put("device", s.device)
        put("queue", JSONArray().apply { s.queue.forEach { put(it) } })
        put("phase", s.phase.name)
        put("currentTaskId", s.currentTaskId ?: JSONObject.NULL)
        put("taskStartedAt", s.taskStartedAt)
        put("pausedAt", s.pausedAt ?: JSONObject.NULL)
        put("pausedMs", s.pausedMs)
        put("pendingOutcome", s.pendingOutcome?.name ?: JSONObject.NULL)
        put("pendingEndedAt", s.pendingEndedAt)
        put("results", JSONArray().apply {
            s.results.forEach { r ->
                put(JSONObject().apply {
                    put("taskId", r.taskId); put("outcome", r.outcome.name)
                    put("startedAt", r.startedAt); put("endedAt", r.endedAt); put("pausedMs", r.pausedMs)
                    put("seq", r.seq ?: JSONObject.NULL); put("comment", r.comment)
                })
            }
        })
        put("sus", JSONArray().apply { s.sus.forEach { put(it ?: JSONObject.NULL) } })
        put("finalComment", s.finalComment)
        put("endedAt", s.endedAt ?: JSONObject.NULL)
        put("events", JSONArray().apply {
            s.events.forEach { e ->
                put(JSONObject().apply {
                    put("at", e.at); put("taskId", e.taskId ?: JSONObject.NULL); put("type", e.type); put("detail", e.detail)
                })
            }
        })
    }.toString()

    fun read(text: String): UsabilitySession {
        val o = JSONObject(text)
        fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)
        fun JSONObject.long(k: String): Long? = if (isNull(k) || !has(k)) null else getLong(k)
        val results = o.optJSONArray("results") ?: JSONArray()
        val sus = o.optJSONArray("sus") ?: JSONArray()
        val events = o.optJSONArray("events") ?: JSONArray()
        val queue = o.optJSONArray("queue")?.let { q -> (0 until q.length()).map { q.getString(it) } }
            ?.filter { UsabilityTasks.byId(it) != null }
            ?: UsabilityTasks.all.map { it.id }
        return UsabilitySession(
            id = o.getString("id"),
            startedAt = o.getLong("startedAt"),
            appVersion = o.optString("appVersion"),
            device = o.optString("device"),
            queue = queue,
            phase = runCatching { Phase.valueOf(o.getString("phase")) }.getOrDefault(Phase.BRIEF),
            currentTaskId = o.str("currentTaskId")?.takeIf { UsabilityTasks.byId(it) != null },
            taskStartedAt = o.optLong("taskStartedAt"),
            pausedAt = o.long("pausedAt"),
            pausedMs = o.optLong("pausedMs"),
            pendingOutcome = o.str("pendingOutcome")?.let { runCatching { Outcome.valueOf(it) }.getOrNull() },
            pendingEndedAt = o.optLong("pendingEndedAt"),
            results = (0 until results.length()).map { i ->
                val r = results.getJSONObject(i)
                TaskResult(
                    taskId = r.getString("taskId"),
                    outcome = Outcome.valueOf(r.getString("outcome")),
                    startedAt = r.getLong("startedAt"),
                    endedAt = r.getLong("endedAt"),
                    pausedMs = r.optLong("pausedMs"),
                    seq = if (r.isNull("seq")) null else r.getInt("seq"),
                    comment = r.optString("comment"),
                )
            },
            sus = List(10) { i -> if (i < sus.length() && !sus.isNull(i)) sus.getInt(i) else null },
            finalComment = o.optString("finalComment"),
            endedAt = o.long("endedAt"),
            events = (0 until events.length()).map { i ->
                val e = events.getJSONObject(i)
                TestEvent(e.getLong("at"), if (e.isNull("taskId")) null else e.getString("taskId"), e.getString("type"), e.optString("detail"))
            },
        )
    }
}

// ---- the report to paste into Claude ----

object Report {

    private val stamp = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.US)

    /** What happened during one task, read from the event log. */
    data class TaskStats(val screens: Int, val backs: Int, val rereads: Int, val notes: Int, val path: List<String>)

    fun stats(s: UsabilitySession, r: TaskResult): TaskStats {
        val evs = s.events.filter { it.taskId == r.taskId && it.at in r.startedAt..r.endedAt }
        val path = evs.filter { it.type == "screen" }.map { it.detail }
        return TaskStats(
            screens = path.size,
            backs = evs.count { it.type == "back" },
            rereads = evs.count { it.type == "reread" },
            notes = evs.count { it.type == "note" },
            path = path,
        )
    }

    /**
     * The whole session as Markdown: scores first, then each task, the person's words, SUS answers,
     * the event log and the app's own logs. [diagnostics] and [logcat] are added by the caller.
     */
    fun markdown(
        s: UsabilitySession,
        diagnostics: String?,
        logcat: String?,
        catalog: List<ItemReview>? = null,
        maxEvents: Int = 800,
    ): String = buildString {
        val now = s.endedAt ?: System.currentTimeMillis()
        appendLine("# Voice Notes usability test")
        appendLine()
        appendLine("Voice Notes ${s.appVersion} on ${s.device}.")
        appendLine("Started ${stamp.format(Date(s.startedAt))}" + (s.endedAt?.let { ", finished ${stamp.format(Date(it))}" } ?: ", not finished yet") + ".")
        appendLine("Session length: ${Scoring.duration(now - s.startedAt)}. Times on tasks leave out paused time and the rating questions.")
        appendLine()

        val attempted = s.results.filter { it.outcome != Outcome.SKIPPED }
        val done = s.results.count { it.outcome == Outcome.DONE }
        val gaveUp = s.results.count { it.outcome == Outcome.GAVE_UP }
        val skipped = s.results.count { it.outcome == Outcome.SKIPPED }
        val notTried = s.queue.count { s.result(it) == null }
        appendLine("## Scores")
        appendLine("- Completion: $done of ${attempted.size} attempted tasks done ($gaveUp couldn't do, $skipped skipped, $notTried not reached), out of ${s.queue.size} in this session.")
        Scoring.meanSeq(s.results)?.let { appendLine("- Average ease (SEQ, 1 very difficult to 7 very easy): ${"%.1f".format(it)} over ${s.results.count { r -> r.seq != null }} tasks.") }
        if (attempted.isNotEmpty()) appendLine("- Total time on attempted tasks: ${Scoring.duration(attempted.sumOf { it.activeMs })}.")
        s.susScore?.let { appendLine("- SUS: ${"%.1f".format(it)} of 100 (${Scoring.susWords(it)}; 68 is the usual average).") }
            ?: appendLine("- SUS: not answered.")
        appendLine()

        appendLine("## Tasks")
        appendLine("| # | Kind | Task | Result | Time | SEQ | Screens | Back presses | Task text reread |")
        appendLine("|---|---|---|---|---|---|---|---|---|")
        s.queuedTasks.forEachIndexed { i, t ->
            val r = s.result(t.id)
            if (r == null) {
                appendLine("| ${i + 1} | ${t.kind.label} | ${t.title} | not reached | | | | | |")
            } else {
                val st = stats(s, r)
                val time = if (r.outcome == Outcome.SKIPPED) "" else Scoring.duration(r.activeMs)
                appendLine("| ${i + 1} | ${t.kind.label} | ${t.title} | ${r.outcome.label} | $time | ${r.seq ?: ""} | ${st.screens} | ${st.backs} | ${st.rereads} |")
            }
        }
        appendLine()
        appendLine("### Each task")
        s.queuedTasks.forEachIndexed { i, t ->
            val r = s.result(t.id) ?: return@forEachIndexed
            if (r.outcome == Outcome.SKIPPED && r.comment.isBlank()) return@forEachIndexed
            val st = stats(s, r)
            appendLine("**${i + 1}. ${t.title}** (${r.outcome.label}${if (r.outcome != Outcome.SKIPPED) ", ${Scoring.duration(r.activeMs)}" else ""}${r.seq?.let { ", SEQ $it" } ?: ""})")
            appendLine("- Asked: ${t.prompt} Done when: ${t.doneWhen}")
            if (t.uses.isNotEmpty()) appendLine("- Features in this flow: ${t.uses.mapNotNull { UsabilityTasks.byId(it)?.title }.joinToString(", ")}")
            if (st.path.isNotEmpty()) appendLine("- Screens in order: ${st.path.joinToString(" > ")}")
            if (r.comment.isNotBlank()) appendLine("- Their words: \"${r.comment.trim()}\"")
            appendLine()
        }

        val notes = s.events.filter { it.type == "note" }
        if (notes.isNotEmpty()) {
            appendLine("## Notes written during the test")
            notes.forEach { e ->
                val where = e.taskId?.let { id -> UsabilityTasks.byId(id)?.title } ?: "between tasks"
                appendLine("- ${clock(e.at - s.startedAt)} ($where): \"${e.detail.trim()}\"")
            }
            appendLine()
        }

        appendLine("## SUS answers (1 strongly disagree to 5 strongly agree)")
        UsabilityTasks.susStatements.forEachIndexed { i, q -> appendLine("${i + 1}. $q **${s.sus.getOrNull(i) ?: "not answered"}**") }
        if (s.finalComment.isNotBlank()) {
            appendLine()
            appendLine("Final comment: \"${s.finalComment.trim()}\"")
        }
        appendLine()

        if (catalog != null) {
            appendLine("## Every feature and flow, across all sessions")
            appendLine("| Kind | Item | Status | SEQ (latest) | SEQ (average) | Time (latest) | Reviews |")
            appendLine("|---|---|---|---|---|---|---|")
            catalog.forEach { c ->
                val last = c.latest
                appendLine("| ${c.task.kind.label} | ${c.task.title} | ${c.status.label} | ${last?.seq ?: ""} | ${c.meanSeq?.let { "%.1f".format(it) } ?: ""} | ${last?.takeIf { it.outcome != Outcome.SKIPPED }?.let { Scoring.duration(it.activeMs) } ?: ""} | ${c.reviews} |")
            }
            appendLine()
        }

        appendLine("## Event log")
        appendLine("Time since the session started, the task it happened in, then what happened.")
        appendLine("```")
        val evs = s.events.takeLast(maxEvents)
        if (evs.size < s.events.size) appendLine("(first ${s.events.size - evs.size} events left out)")
        evs.forEach { e -> appendLine("${clock(e.at - s.startedAt)} [${e.taskId ?: "-"}] ${e.type}${if (e.detail.isNotBlank()) ": " + e.detail.replace('\n', ' ') else ""}") }
        appendLine("```")

        if (!diagnostics.isNullOrBlank()) {
            appendLine()
            appendLine("## App diagnostics")
            appendLine("```")
            appendLine(diagnostics.trim())
            appendLine("```")
        }
        if (!logcat.isNullOrBlank()) {
            appendLine()
            appendLine("## App log (this app only)")
            appendLine("```")
            appendLine(logcat.trim())
            appendLine("```")
        }
    }

    private fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 100).toInt()
        val sec = s / 10
        return "%d:%02d:%02d.%d".format(sec / 3600, sec / 60 % 60, sec % 60, s % 10)
    }

    fun roundedSeq(v: Double) = (v * 10).roundToInt() / 10.0
}

// ---- review status of every feature and flow, across all saved sessions ----

enum class ReviewStatus(val label: String) {
    NOT_REVIEWED("Not reviewed"),
    SKIPPED("Skipped"),
    STRUGGLED("Couldn't do it"),
    REVIEWED("Reviewed"),
}

data class ItemReview(
    val task: UsabilityTask,
    /** Every attempt, oldest first (skips included). */
    val attempts: List<TaskResult>,
) {
    val latest: TaskResult? get() = attempts.lastOrNull()
    val reviews: Int get() = attempts.count { it.outcome != Outcome.SKIPPED }
    val meanSeq: Double? get() = Scoring.meanSeq(attempts)
    val status: ReviewStatus get() = when (latest?.outcome) {
        null -> ReviewStatus.NOT_REVIEWED
        Outcome.SKIPPED -> if (reviews > 0) lastReviewedStatus() else ReviewStatus.SKIPPED
        Outcome.GAVE_UP -> ReviewStatus.STRUGGLED
        Outcome.DONE -> ReviewStatus.REVIEWED
    }

    private fun lastReviewedStatus() =
        if (attempts.last { it.outcome != Outcome.SKIPPED }.outcome == Outcome.GAVE_UP) ReviewStatus.STRUGGLED else ReviewStatus.REVIEWED
}

object Catalog {
    fun build(sessions: List<UsabilitySession>): List<ItemReview> {
        val all = sessions.sortedBy { it.startedAt }.flatMap { it.results }.sortedBy { it.endedAt }
        return UsabilityTasks.all.map { t -> ItemReview(t, all.filter { it.taskId == t.id }) }
    }

    /** The plain word for an ease score: 1-2 hard, 3-4 so-so, 5 fine, 6-7 easy. */
    fun seqWords(seq: Double): String = when {
        seq >= 5.5 -> "easy"
        seq >= 4.5 -> "fine"
        seq >= 2.5 -> "so-so"
        else -> "hard"
    }
}
