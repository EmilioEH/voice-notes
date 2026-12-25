package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The daily recap: one day's recordings, what was learned and decided in them, the pieces listened
 * to, and what's left to follow up on. Built from the notes already on the phone, so it is always
 * up to date; only the short "In short" paragraph is written by the language model (see [RecapStore]).
 */
object DayRecap {

    /** One recording made that day, with what its notes say. */
    data class NoteDay(
        val recording: Recording,
        /** The Overview, or null while the notes aren't made yet. */
        val overview: String?,
        val people: List<Person>,
        val keyPoints: List<NotesFormat.KeyPoint>,
        val decisions: List<NoteItem>,
        /** Its to-dos, with when each was ticked off. */
        val todos: List<Loop>,
        /** What kind of recording the notes say it was ("casual" for a walk or play), when known. */
        val kind: String? = null,
        /** What the person recording said to themselves in between, in a casual recording. */
        val asides: List<NotesFormat.KeyPoint> = emptyList(),
    ) {
        val hasNotes: Boolean get() = overview != null
        val casual: Boolean get() = kind == NotesFormat.CASUAL

        /**
         * The few things worth keeping from it: what was said to the recorder in a casual recording,
         * otherwise its first two key points (the notes list the most important first).
         */
        val learned: List<NotesFormat.KeyPoint> get() = if (casual) asides else keyPoints.take(2)
    }

    /** A piece listened to that day, with the passages marked that day. */
    data class Heard(val read: Read, val moments: List<Moment>)

    data class Day(
        val date: LocalDate,
        val notes: List<NoteDay>,
        val heard: List<Heard>,
        /** On today only: open to-dos from earlier days that are due today or past due. */
        val alsoDue: List<Loop>,
        /** The person who makes the recordings, when it can be told (see [you]). */
        val you: String? = null,
    ) {
        val isEmpty: Boolean get() = notes.isEmpty() && heard.isEmpty()
    }

    fun dayOf(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    /** The days with something to show, newest first. Today is always one of them. */
    fun days(recordings: List<Recording>, reads: List<Read>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<LocalDate> {
        val set = HashSet<LocalDate>()
        set += today
        recordings.forEach { set += dayOf(it.createdAt, zone) }
        reads.forEach { r ->
            r.heardDays.forEach { set += LocalDate.ofEpochDay(it) }
            r.moments.forEach { set += dayOf(it.at, zone) }
        }
        return set.filter { !it.isAfter(today) }.sortedDescending()
    }

    /** The pieces listened to on [date]: moved on in that day, or with a passage marked that day. */
    fun heard(reads: List<Read>, date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<Heard> =
        reads.mapNotNull { r ->
            val marked = r.moments.filter { dayOf(it.at, zone) == date }.sortedBy { it.at }
            if (date.toEpochDay() in r.heardDays || marked.isNotEmpty()) Heard(r, marked) else null
        }

    /** The first sentence of an overview, for one line under a recording's title. */
    fun firstSentence(text: String?, max: Int = 220): String? {
        val t = text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (t.isEmpty()) return null
        val end = Regex("""[.!?](\s|$)""").find(t)?.range?.first
        val s = if (end != null) t.substring(0, end + 1) else t
        return if (s.length <= max) s else s.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':') + "…"
    }

    /**
     * The name of the person who makes the recordings: the named speaker found in most of the recent
     * recordings, when they're in at least two and in most of those with names. Null when it can't be
     * told. A voice profile will make this exact later.
     */
    fun you(store: RecordingStore, recent: Int = 40): String? {
        val recs = store.recordings.value.sortedByDescending { it.createdAt }.take(recent)
        val named = recs.map { r -> NoteItems.people(store, r.id).map { it.name }.filterNot { it.startsWith("Speaker ") }.toSet() }
            .filter { it.isNotEmpty() }
        return youOf(named)
    }

    /** [you] from each recording's named speakers. */
    fun youOf(named: List<Set<String>>): String? {
        if (named.size < 2) return null
        val (name, count) = named.flatten().groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
        return name.takeIf { count >= 2 && count * 10 >= named.size * 6 }
    }

    /** Builds [date]'s recap from what's on the phone. */
    fun load(store: RecordingStore, reads: List<Read>, date: LocalDate, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Day {
        val loops = NoteItems.loops(store)
        val recs = store.recordings.value.filter { dayOf(it.createdAt, zone) == date }.sortedBy { it.createdAt }
        val notes = recs.map { rec ->
            val summary = store.output(rec.id, OutputType.SUMMARY)
            val split = NotesFormat.splitSummary(summary)
            NoteDay(
                recording = rec,
                overview = split?.first?.takeIf { it.isNotBlank() },
                people = NoteItems.people(store, rec.id),
                keyPoints = split?.second?.let { NotesFormat.keyPoints(it) }.orEmpty().filterNot { it.text.startsWith("Nothing stood out") },
                decisions = NoteItems.decisions(store.output(rec.id, OutputType.DECISIONS)),
                // Older notes can list the same to-do twice in other words; show it once.
                todos = NotesFormat.withoutRepeats(loops.filter { it.recording.id == rec.id }, { it.item.text }),
                kind = NotesFormat.kind(summary),
                asides = NotesFormat.asides(summary),
            )
        }
        val ids = recs.map { it.id }.toSet()
        val alsoDue = if (date != today) emptyList() else loops.filter { l ->
            if (l.doneAt != null || l.recording.id in ids) return@filter false
            val picked = store.schedules(l.recording.id)[l.item.key]?.let { LocalDate.ofEpochDay(it) }
            val due = picked ?: TodoTime.resolve(l.item.by, l.recording.createdAt, zone)
            due != null && !due.isAfter(today)
        }
        return Day(date, notes, heard(reads, date, zone), alsoDue, you(store))
    }

    // ------------------------------------------------------------------ "In short", written by the model

    const val SYSTEM = "You write short daily recaps for someone who records their conversations, meetings, " +
        "calls and ideas on their phone. You only use what is in the notes you are given. Never invent names, " +
        "numbers, dates or facts."

    /**
     * The model's question for [notes]: each recording's notes, then a request for 2 to 4 sentences.
     * Each recording's part is cut to [perNote] characters so a busy day still fits.
     */
    fun prompt(notes: List<NoteDay>, heard: List<Heard>, perNote: Int = 1400, you: String? = null): String = buildString {
        val everyday = allEveryday(notes)
        append("Here are the notes from the recordings made today, in the order they were made.\n")
        if (you != null) append("The person who made them is $you; call them 'you'.\n")
        append('\n')
        notes.filter { it.hasNotes }.forEachIndexed { i, n ->
            val part = buildString {
                append("Recording ${i + 1}: ").append(n.recording.title)
                if (n.casual) append(" (everyday time with family or friends)")
                append('\n')
                val names = n.people.map { it.name }.filterNot { it.startsWith("Speaker ") || it == you }
                if (names.isNotEmpty()) append("With: ").append(names.joinToString(", ")).append('\n')
                append("Overview: ").append(n.overview!!.replace('\n', ' ')).append('\n')
                if (!everyday && n.asides.isNotEmpty()) append("Said to themselves:\n").append(n.asides.take(4).joinToString("\n") { "- " + it.text }).append('\n')
                if (!n.casual && n.keyPoints.isNotEmpty()) append("Key points:\n").append(n.keyPoints.take(6).joinToString("\n") { "- " + it.text }).append('\n')
                if (n.decisions.isNotEmpty()) append("Decided:\n").append(n.decisions.take(5).joinToString("\n") { "- " + (it.who?.let { w -> "$w: " } ?: "") + it.text }).append('\n')
                if (n.todos.isNotEmpty()) append("To-dos:\n").append(n.todos.take(6).joinToString("\n") { "- " + (it.item.who?.let { w -> "$w: " } ?: "") + it.item.text }).append('\n')
            }
            append(if (part.length <= perNote) part else part.take(perNote).substringBeforeLast('\n') + "\n")
            append('\n')
        }
        if (heard.isNotEmpty()) {
            append("Also listened to: ").append(heard.take(5).joinToString("; ") { it.read.title }).append("\n\n")
        }
        append(
            if (everyday)
                "Write one short sentence, at most 20 words, about the day, like a note to self: it was everyday " +
                    "time with family or friends, and what they did, like 'An easy day with Ava: a walk and a " +
                    "pretend game.' Keep each recording's activity apart and don't retell stories. Plain text, no " +
                    "heading, no list, no greeting."
            else
                "Write a recap of the day in 2 to 4 short sentences, like a note to self: what it was mostly about, " +
                    "anything settled, and what still needs doing. Name people the way the notes do. " +
                    "Plain text, no heading, no list, no greeting.",
        )
    }

    /** True when every recording with notes that day was everyday time, like a walk or play. */
    fun allEveryday(notes: List<NoteDay>): Boolean = notes.filter { it.hasNotes }.let { it.isNotEmpty() && it.all { n -> n.casual } }

    /** The model's answer tidied: no heading, no quotes, no list marks, at most [max] sentences. */
    fun tidy(raw: String, max: Int = 5): String {
        val t = raw.lines().map { it.trim().trim('"', '“', '”').trim().removePrefix("-").removePrefix("*").trim() }
            .filterNot { it.isEmpty() || it.startsWith("#") || it.lowercase().startsWith("recap") && it.endsWith(":") }
            .joinToString(" ")
            .replace("**", "").trim().trim('"').trim()
        val sentences = Regex("""[^.!?]+[.!?]+""").findAll(t).map { it.value.trim() }.toList()
        return if (sentences.size > max) sentences.take(max).joinToString(" ") else t
    }

    /** Changes whenever the notes the paragraph is written from change. */
    fun stamp(store: RecordingStore, recordingIds: List<String>): Long = recordingIds.sorted().fold(17L) { acc, id ->
        val d = store.dir(id)
        val parts = listOf("outputs/${OutputType.SUMMARY.key}.md", "outputs/${OutputType.DECISIONS.key}.md", "outputs/${OutputType.TODOS.key}.md", "speakers.json")
            .map { File(d, it) }.sumOf { if (it.exists()) it.lastModified() / 1000 + it.length() else 0L }
        acc * 31 + id.hashCode() + parts
    }
}

/** A day's "In short" paragraph, kept in filesDir/recaps/<epoch day>.json. */
data class WrittenRecap(val text: String, val stamp: Long, val madeAt: Long, val model: String?)

class RecapStore(private val dir: File) {
    init { dir.mkdirs() }

    /** Bumped on every save, so the recap page shows a new paragraph as soon as it's written. */
    private val _version = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val version: kotlinx.coroutines.flow.StateFlow<Long> = _version

    /** Recaps were brought back from a saved copy. */
    fun reload() { _version.value = _version.value + 1 }

    private fun file(day: LocalDate) = File(dir, "${day.toEpochDay()}.json")

    fun get(day: LocalDate): WrittenRecap? = file(day).takeIf { it.exists() }?.let { f ->
        runCatching {
            val o = JSONObject(f.readText())
            WrittenRecap(o.getString("text"), o.optLong("stamp"), o.optLong("madeAt"), o.optString("model").ifBlank { null })
        }.getOrNull()
    }

    @Synchronized
    fun save(day: LocalDate, r: WrittenRecap) {
        val o = JSONObject().put("text", r.text).put("stamp", r.stamp).put("madeAt", r.madeAt).put("model", r.model ?: "")
        val tmp = File(dir, "${day.toEpochDay()}.json.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file(day))
        _version.value = _version.value + 1
    }
}
