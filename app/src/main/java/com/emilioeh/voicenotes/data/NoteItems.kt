package com.emilioeh.voicenotes.data

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * One line of a note's To-dos or Agreements, split into what, who and by when.
 * [key] stays the same while the words do, so a tick survives the app reading the note again.
 */
data class NoteItem(
    val text: String,
    val who: String?,
    val by: String?,
    val key: String,
    /** Where in the recording it was said, and the words, for to-dos made with their source line. */
    val atMs: Long? = null,
    val said: String? = null,
)

/** A to-do that's still owed (or was ticked off), with the note it came from. */
data class Loop(val recording: Recording, val item: NoteItem, val doneAt: Long?)

/** A speaker in a note: their number and the name to show. */
data class Person(val speaker: Int, val name: String)

object NoteItems {

    private val checkbox = Regex("""^\s*[-*•]\s*\[[ xX]?\]\s*""")
    private val bullet = Regex("""^\s*(?:[-*•]|\d+[.)])\s+""")
    private val trailingParen = Regex("""\s*\(([^()]*)\)\s*\.?\s*$""")

    /** The to-dos in a note's To-dos text, each with the line it came from when the note has one. */
    fun todos(markdown: String?): List<NoteItem> {
        if (markdown.isNullOrBlank()) return emptyList()
        val out = mutableListOf<NoteItem>()
        for (raw in lines(markdown)) {
            val src = NotesFormat.readSource(raw)
            if (src != null) {
                if (out.isNotEmpty() && out.last().atMs == null) out[out.size - 1] = out.last().copy(atMs = src.first, said = src.second)
                continue
            }
            val line = when {
                checkbox.containsMatchIn(raw) -> raw.replace(checkbox, "")
                bullet.containsMatchIn(raw) -> raw.replace(bullet, "")
                else -> continue
            }
            item(clean(line), personFirst = false)?.let { out += it }
        }
        return out
    }

    /** The decisions in a note's Decisions text: "- Name: what was decided". */
    fun decisions(markdown: String?): List<NoteItem> = agreements(markdown)

    /**
     * The agreements in a note's Agreements or Decisions text: "- Name: what was agreed (by: when)",
     * each with the line it came from when the note has one ("  > 4:12 Name: words" under it).
     */
    fun agreements(markdown: String?): List<NoteItem> {
        if (markdown.isNullOrBlank()) return emptyList()
        val out = mutableListOf<NoteItem>()
        for (raw in lines(markdown)) {
            val src = NotesFormat.readSource(raw)
            if (src != null) {
                if (out.isNotEmpty() && out.last().atMs == null) out[out.size - 1] = out.last().copy(atMs = src.first, said = src.second)
                continue
            }
            if (!bullet.containsMatchIn(raw) && !checkbox.containsMatchIn(raw)) continue
            item(clean(raw.replace(checkbox, "").replace(bullet, "")), personFirst = true)?.let { out += it }
        }
        return out
    }

    private fun lines(markdown: String) = markdown
        .replace(Regex("^_Made with [^\n]*_\\s*"), "")
        .lines()
        .filter { it.isNotBlank() }
        .filterNot { l ->
            val t = l.trim().trimEnd('.')
            listOf("No action items", "No agreements", "No decisions", "No to-dos").any { t.equals(it, true) }
        }

    private fun clean(s: String) = s.replace("**", "").replace("__", "").trim()

    private fun item(line: String, personFirst: Boolean): NoteItem? {
        var text = line
        var who: String? = null
        var by: String? = null

        if (personFirst) {
            val colon = text.indexOf(':')
            if (colon in 1..40) {
                val name = text.substring(0, colon).trim()
                if (name.split(' ').size <= 4) {
                    who = name
                    text = text.substring(colon + 1).trim()
                }
            }
        }

        trailingParen.find(text)?.let { m ->
            val parts = m.groupValues[1].split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
            var used = false
            val leftover = mutableListOf<String>()
            for (p in parts) {
                val lower = p.lowercase()
                when {
                    lower.startsWith("who:") || lower.startsWith("owner:") -> {
                        who = who ?: p.substringAfter(':').trim().ifEmpty { null }; used = true
                    }
                    lower.startsWith("by:") || lower.startsWith("due:") || lower.startsWith("when:") -> {
                        by = p.substringAfter(':').trim().ifEmpty { null }; used = true
                    }
                    lower.startsWith("by ") || lower.startsWith("due ") -> { by = p.substringAfter(' ').trim(); used = true }
                    who == null && looksLikeName(p) -> { who = p; used = true }
                    else -> leftover += p
                }
            }
            if (used) {
                text = text.substring(0, m.range.first).trim()
                if (leftover.isNotEmpty()) text += " (" + leftover.joinToString(", ") + ")"
            }
        }
        text = text.trim().trimEnd(';', ',').trim()
        if (text.isEmpty()) return null
        if (who != null && (who.equals("unknown", true) || who.equals("none", true) || who == "?")) who = null
        if (by != null && (by.equals("unknown", true) || by.equals("none", true) || by == "?")) by = null
        return NoteItem(text, who, by, key(text))
    }

    private fun looksLikeName(p: String): Boolean {
        val words = p.split(' ').filter { it.isNotEmpty() }
        return words.size in 1..3 && words.all { it.first().isUpperCase() } && p.none { it.isDigit() }
    }

    fun key(text: String): String =
        text.lowercase().filter { it.isLetterOrDigit() || it == ' ' }.split(' ').filter { it.isNotEmpty() }
            .joinToString(" ").take(80)

    /**
     * The speaker number a who-name points at: a renamed speaker's name, or "Speaker 2".
     * Null when it's someone else, like "Everyone" or a person who wasn't recorded.
     */
    fun speakerFor(who: String?, people: List<Person>): Int? {
        if (who.isNullOrBlank()) return null
        val w = who.trim().lowercase()
        people.firstOrNull { it.name.lowercase() == w }?.let { return it.speaker }
        Regex("""^speaker\s*(\d+)$""").find(w)?.let { m ->
            val k = m.groupValues[1].toInt() - 1
            return people.firstOrNull { it.speaker == k }?.speaker ?: k.takeIf { it >= 0 }
        }
        // "Ana" for a speaker named "Ana López", or the other way round.
        people.firstOrNull { p -> p.name.lowercase().split(' ').first() == w.split(' ').first() && !p.name.startsWith("Speaker ") }
            ?.let { return it.speaker }
        return null
    }

    /** The name to show for a who-name: the speaker's current name when it points at one. */
    fun displayWho(who: String?, people: List<Person>): String? {
        if (who == null) return null
        val k = speakerFor(who, people) ?: return who
        return people.firstOrNull { it.speaker == k }?.name ?: who
    }

    // ------------------------------------------------------------------ across notes

    private data class Cached<T>(val stamp: Long, val value: T)
    private val peopleCache = ConcurrentHashMap<String, Cached<List<Person>>>()
    private val todoCache = ConcurrentHashMap<String, Cached<List<NoteItem>>>()

    private fun stamp(vararg files: File) = files.sumOf { if (it.exists()) it.lastModified() + it.length() else 0L }

    /** Who talks in a note, in the order they first talk, with their current names. */
    fun people(store: RecordingStore, id: String): List<Person> {
        val d = store.dir(id)
        val s = stamp(File(d, "transcript.json"), File(d, "speakers.json"))
        peopleCache[id]?.takeIf { it.stamp == s }?.let { return it.value }
        val segs = store.transcript(id).orEmpty()
        val names = store.speakerNames(id)
        val list = Speakers.ids(segs).map { Person(it, Speakers.name(it, names)) }
        peopleCache[id] = Cached(s, list)
        return list
    }

    private fun todosOf(store: RecordingStore, id: String): List<NoteItem> {
        val f = File(store.dir(id), "outputs/${OutputType.TODOS.key}.md")
        val s = stamp(f)
        todoCache[id]?.takeIf { it.stamp == s }?.let { return it.value }
        val list = todos(store.output(id, OutputType.TODOS))
        todoCache[id] = Cached(s, list)
        return list
    }

    /** Every to-do across all notes, newest note first, with when it was ticked off. */
    fun loops(store: RecordingStore): List<Loop> =
        store.recordings.value.sortedByDescending { it.createdAt }.flatMap { rec ->
            val ticks = store.ticks(rec.id)
            todosOf(store, rec.id).map { Loop(rec, it, ticks[it.key]) }
        }
}
