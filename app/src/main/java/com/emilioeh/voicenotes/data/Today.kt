package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Read
import java.time.LocalDate

/** What goes on the Today page: which piece to keep listening to, which to-dos come first, which day's recap shows. */
object Today {

    fun started(r: Read): Boolean = r.position > 0 && r.sentences > 0

    /** Heard to the end: the last sentence was reached. */
    fun finished(r: Read): Boolean = r.sentences > 0 && r.position >= r.sentences - 1

    /**
     * The piece started last and not finished: the one that's open now ([openId]), or the one read
     * or listened to most recently.
     */
    fun keepListening(reads: List<Read>, openId: String? = null): Read? {
        val going = reads.filter { started(it) && !finished(it) }
        return going.firstOrNull { it.id == openId }
            ?: going.maxWithOrNull(compareBy<Read> { it.openedAt }.thenBy { it.heardDays.maxOrNull() ?: 0L }.thenBy { it.createdAt })
    }

    /** How far along a piece is, 0 to 1. */
    fun fraction(r: Read): Float = if (r.sentences <= 1) 0f else (r.position.toFloat() / (r.sentences - 1)).coerceIn(0f, 1f)

    fun minutesLeft(r: Read): Int = maxOf(1, Math.round(r.minutes * (1f - fraction(r))))

    /** "9 min", "3 h", "3 h 20 min". */
    fun minutesText(m: Int): String = when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} min"
    }

    /** How long a recording is, in words: "30 sec", "6 min", "1 h 5 min". */
    fun lengthText(ms: Long): String = if (ms < 60_000) "${maxOf(1, Math.round(ms / 1000f))} sec" else minutesText(Math.round(ms / 60_000f))

    /** One line on where a piece stands: "9 min left", "3 h 20 min, not started", "14 min, finished". */
    fun standing(r: Read): String = when {
        finished(r) && started(r) -> minutesText(r.minutes) + ", finished"
        started(r) -> minutesText(minutesLeft(r)) + " left"
        else -> minutesText(r.minutes) + ", not started"
    }

    data class OpenTodo(val loop: Loop, val due: LocalDate?)

    /** Every to-do still open: the soonest due first, then those with no day, newest note first. */
    fun openTodos(store: RecordingStore): List<OpenTodo> {
        val open = NoteItems.loops(store).filter { it.doneAt == null }
        val picked = open.map { it.recording.id }.distinct().associateWith { store.schedules(it) }
        return inOrder(
            open.map { l ->
                val set = picked[l.recording.id]?.get(l.item.key)?.let { LocalDate.ofEpochDay(it) }
                OpenTodo(l, set ?: TodoTime.resolve(l.item.by, l.recording.createdAt))
            },
        )
    }

    fun inOrder(todos: List<OpenTodo>): List<OpenTodo> =
        todos.sortedWith(compareBy<OpenTodo> { it.due ?: LocalDate.MAX }.thenByDescending { it.loop.recording.createdAt })

    /**
     * The day whose recap shows first. Today once it has a recap of its own, otherwise the last day
     * with something in it (usually yesterday), otherwise today. [days] is newest first (see [DayRecap.days]).
     */
    fun recapDay(days: List<LocalDate>, today: LocalDate, todayWritten: Boolean): LocalDate =
        if (todayWritten) today else days.firstOrNull { it.isBefore(today) } ?: today

    /** The day's recap in a few lines: what the app wrote, or the first line of each recording's notes until then. */
    fun recapText(day: DayRecap.Day, written: String?): String? =
        written?.takeIf { it.isNotBlank() }
            ?: day.notes.mapNotNull { DayRecap.firstSentence(it.overview) }.take(3).joinToString(" ").ifBlank { null }

    /** Who a recording is with, for its line in a list: "with Theo", "with Priya, Theo and 2 more". [you] is left out. */
    fun withWho(people: List<Person>, you: String?): String? {
        val names = people.map { it.name }.filterNot { it.startsWith("Speaker ") || it == you }.distinct()
        return when {
            names.isEmpty() -> null
            names.size == 1 -> "with ${names[0]}"
            names.size == 2 -> "with ${names[0]} and ${names[1]}"
            names.size == 3 -> "with ${names[0]}, ${names[1]} and ${names[2]}"
            else -> "with ${names[0]}, ${names[1]} and ${names.size - 2} more"
        }
    }
}
