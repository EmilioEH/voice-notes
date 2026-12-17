package com.emilioeh.voicenotes.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Turns the time words of a to-do ("tomorrow", "by Friday", "end of the month", "Dec 19") into a day,
 * counted from the day the recording was made. Only plain, common phrases are read; anything unclear
 * gives null, so the to-do keeps its words and shows under "Unscheduled" instead of a wrong day.
 */
object TodoTime {

    /** Where a to-do sits on the to-dos page. */
    enum class When(val label: String) {
        PAST_DUE("Past due"),
        TODAY("Today"),
        SOON("Next 7 days"),
        LATER("Later"),
        NO_DATE("Unscheduled"),
    }

    private val weekdays = DayOfWeek.values().associateBy { it.getDisplayName(TextStyle.FULL, Locale.US).lowercase() } +
        DayOfWeek.values().associateBy { it.getDisplayName(TextStyle.SHORT, Locale.US).lowercase() } +
        mapOf("tues" to DayOfWeek.TUESDAY, "weds" to DayOfWeek.WEDNESDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY)

    private val months: Map<String, Month> = Month.values().associateBy { it.getDisplayName(TextStyle.FULL, Locale.US).lowercase() } +
        Month.values().associateBy { it.getDisplayName(TextStyle.SHORT, Locale.US).lowercase() } +
        mapOf("sept" to Month.SEPTEMBER)

    private val numberWords = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "a couple" to 2, "a couple of" to 2, "few" to 3, "a few" to 3,
    )

    private val monthNames = months.keys.sortedByDescending { it.length }.joinToString("|")
    private val weekdayNames = weekdays.keys.sortedByDescending { it.length }.joinToString("|")
    private val ord = """(\d{1,2})(?:st|nd|rd|th)?"""
    private val monthDay = Regex("""\b($monthNames)\.?\s+$ord\b""")
    private val dayMonth = Regex("""\b(?:the\s+)?$ord\s+(?:of\s+)?($monthNames)\b""")
    private val slash = Regex("""\b(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?\b""")
    private val dayOnly = Regex("""\bthe\s+(\d{1,2})(?:st|nd|rd|th)\b""")
    private val inSome = Regex("""\bin\s+(\d+|a couple of|a couple|a few|few|an|a|one|two|three|four|five|six|seven|eight|nine|ten)\s+(day|days|week|weeks|month|months)\b""")
    private val weekday = Regex("""\b(next\s+|this\s+|coming\s+)?($weekdayNames)\b""")

    /** The day [words] point at, said in a recording made at [madeAtMs]; null when it isn't clear. */
    fun resolve(words: String?, madeAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate? {
        if (words.isNullOrBlank()) return null
        val base = Instant.ofEpochMilli(madeAtMs).atZone(zone).toLocalDate()
        return resolve(words, base)
    }

    fun resolve(words: String, base: LocalDate): LocalDate? {
        val t = " " + words.lowercase().replace(Regex("[,;!?]"), " ").replace(Regex("\\s+"), " ").trim() + " "

        // Exact dates first: they say the most.
        monthDay.find(t)?.let { m -> return dated(base, months.getValue(m.groupValues[1]), m.groupValues[2].toInt()) }
        dayMonth.find(t)?.let { m -> return dated(base, months.getValue(m.groupValues[2]), m.groupValues[1].toInt()) }
        slash.find(t)?.let { m ->
            val mo = m.groupValues[1].toInt(); val d = m.groupValues[2].toInt()
            if (mo in 1..12 && d in 1..31) {
                val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
                return if (y != null) runCatching { LocalDate.of(y, mo, d) }.getOrNull() else dated(base, Month.of(mo), d)
            }
        }

        if (Regex("""\bday after tomorrow\b""").containsMatchIn(t)) return base.plusDays(2)
        if (Regex("""\b(tomorrow|tmrw|tmr)\b""").containsMatchIn(t)) return base.plusDays(1)
        if (Regex("""\b(today|tonight|this (morning|afternoon|evening)|end of (the )?day|eod|later today|right after|after (this|the) (call|meeting))\b""").containsMatchIn(t)) return base

        inSome.find(t)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: numberWords[m.groupValues[1]] ?: return@let
            return when {
                m.groupValues[2].startsWith("day") -> base.plusDays(n.toLong())
                m.groupValues[2].startsWith("week") -> base.plusWeeks(n.toLong())
                else -> base.plusMonths(n.toLong())
            }
        }

        weekday.find(t)?.let { m ->
            val day = weekdays.getValue(m.groupValues[2])
            // "Friday" means the coming Friday; said on a Friday, it means next week's.
            val coming = base.with(TemporalAdjusters.next(day))
            return if (m.groupValues[1].trim() == "next" && coming.toEpochDay() - base.toEpochDay() <= 2) coming.plusWeeks(1) else coming
        }

        if (Regex("""\b(end of (the )?week|this week|by the weekend|this weekend|before the weekend)\b""").containsMatchIn(t)) {
            return if (base.dayOfWeek >= DayOfWeek.FRIDAY) base else base.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY))
        }
        if (Regex("""\b(next week)\b""").containsMatchIn(t)) return base.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        if (Regex("""\b(end of (the )?month|this month)\b""").containsMatchIn(t)) return base.with(TemporalAdjusters.lastDayOfMonth())
        if (Regex("""\bnext month\b""").containsMatchIn(t)) return base.plusMonths(1).withDayOfMonth(1)

        dayOnly.find(t)?.let { m ->
            val d = m.groupValues[1].toInt()
            if (d in 1..31) {
                val here = runCatching { base.withDayOfMonth(d) }.getOrNull()
                if (here != null && !here.isBefore(base)) return here
                return runCatching { base.plusMonths(1).withDayOfMonth(d) }.getOrNull()
            }
        }
        return null
    }

    /** Month and day with no year: the one nearest after the recording, allowing a little past. */
    private fun dated(base: LocalDate, month: Month, day: Int): LocalDate? {
        val d = runCatching { LocalDate.of(base.year, month, day) }.getOrNull() ?: return null
        return if (d.isBefore(base.minusDays(60))) runCatching { LocalDate.of(base.year + 1, month, day) }.getOrNull() else d
    }

    /** Which group a to-do due on [day] goes in, seen from [today]. */
    fun group(day: LocalDate?, today: LocalDate): When = when {
        day == null -> When.NO_DATE
        day.isBefore(today) -> When.PAST_DUE
        day == today -> When.TODAY
        !day.isAfter(today.plusDays(7)) -> When.SOON
        else -> When.LATER
    }

    private val short = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

    /**
     * The words to show for a to-do's time: what was said, then the day it works out to when the words
     * don't already say it ("by tomorrow · Thu, Dec 18").
     */
    /** The words for a day picked by hand: "today", "tomorrow" or "Fri, Dec 18". */
    fun dayName(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        today.minusDays(1) -> "yesterday"
        else -> short.format(day)
    }

    /** Quick picks for scheduling: Today, Tomorrow, This weekend (Saturday), Next week (Monday). */
    fun quickPicks(today: LocalDate): List<Pair<String, LocalDate>> {
        val sat = today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))
        val mon = today.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY))
        return listOfNotNull(
            "Today" to today,
            "Tomorrow" to today.plusDays(1),
            ("This weekend" to sat).takeIf { sat.isAfter(today.plusDays(1)) },
            "Next week" to mon,
        )
    }

    fun label(words: String?, day: LocalDate?, today: LocalDate): String? {
        if (words.isNullOrBlank()) return null
        val said = "by " + words.trim().removePrefix("by ").removePrefix("By ")
        if (day == null) return said
        val nice = when (day) {
            today -> "today"
            today.plusDays(1) -> "tomorrow"
            today.minusDays(1) -> "yesterday"
            else -> short.format(day)
        }
        return if (said.lowercase().removePrefix("by ") == nice) said else "$said · $nice"
    }
}
