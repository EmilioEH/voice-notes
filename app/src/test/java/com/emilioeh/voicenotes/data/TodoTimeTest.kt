package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class TodoTimeTest {
    // A Wednesday.
    private val wed = LocalDate.of(2026, 12, 16)
    private fun r(s: String) = TodoTime.resolve(s, wed)

    @Test fun relativeDays() {
        assertEquals(wed, r("today"))
        assertEquals(wed, r("tonight"))
        assertEquals(wed, r("end of day"))
        assertEquals(wed.plusDays(1), r("tomorrow"))
        assertEquals(wed.plusDays(1), r("by tomorrow morning"))
        assertEquals(wed.plusDays(2), r("the day after tomorrow"))
        assertEquals(wed.plusDays(3), r("in 3 days"))
        assertEquals(wed.plusWeeks(2), r("in two weeks"))
        assertEquals(wed.plusDays(2), r("in a couple of days"))
    }

    @Test fun weekdays() {
        assertEquals(LocalDate.of(2026, 12, 18), r("Friday"))
        assertEquals(LocalDate.of(2026, 12, 18), r("by Fri"))
        assertEquals(LocalDate.of(2026, 12, 21), r("Monday morning"))
        // Said on a Wednesday, "Wednesday" is next week's.
        assertEquals(LocalDate.of(2026, 12, 23), r("wednesday"))
        // "Next Thursday" said the day before means the week after.
        assertEquals(LocalDate.of(2026, 12, 24), r("next Thursday"))
        assertEquals(LocalDate.of(2026, 12, 22), r("next Tuesday"))
    }

    @Test fun weeksAndMonths() {
        assertEquals(LocalDate.of(2026, 12, 18), r("end of the week"))
        assertEquals(LocalDate.of(2026, 12, 21), r("next week"))
        assertEquals(LocalDate.of(2026, 12, 31), r("end of the month"))
        assertEquals(LocalDate.of(2027, 1, 1), r("next month"))
        // Said on a Saturday, "this week" is that day.
        val sat = LocalDate.of(2026, 12, 19)
        assertEquals(sat, TodoTime.resolve("this week", sat))
    }

    @Test fun dates() {
        assertEquals(LocalDate.of(2026, 12, 19), r("Dec 19"))
        assertEquals(LocalDate.of(2026, 12, 19), r("December 19th"))
        assertEquals(LocalDate.of(2026, 12, 19), r("the 19th of December"))
        assertEquals(LocalDate.of(2027, 1, 5), r("January 5"))
        assertEquals(LocalDate.of(2026, 12, 20), r("12/20"))
        assertEquals(LocalDate.of(2026, 12, 20), r("the 20th"))
        assertEquals(LocalDate.of(2027, 1, 3), r("the 3rd"))
        // A date a little in the past stays in this year (it's late, not next year's).
        assertEquals(LocalDate.of(2026, 12, 1), r("Dec 1"))
    }

    @Test fun unclearGivesNull() {
        assertNull(r("soon"))
        assertNull(r("when he can"))
        assertNull(r("before the launch"))
        assertNull(r("sometime"))
        assertNull(r("the month after"))
    }

    @Test fun groupsAndLabels() {
        assertEquals(TodoTime.When.NO_DATE, TodoTime.group(null, wed))
        assertEquals(TodoTime.When.PAST_DUE, TodoTime.group(wed.minusDays(1), wed))
        assertEquals(TodoTime.When.TODAY, TodoTime.group(wed, wed))
        assertEquals(TodoTime.When.SOON, TodoTime.group(wed.plusDays(7), wed))
        assertEquals(TodoTime.When.LATER, TodoTime.group(wed.plusDays(8), wed))

        assertEquals("by tomorrow", TodoTime.label("tomorrow", wed.plusDays(1), wed))
        assertEquals("by tomorrow · today", TodoTime.label("tomorrow", wed, wed))
        assertEquals("by Friday · Fri, Dec 18", TodoTime.label("Friday", LocalDate.of(2026, 12, 18), wed))
        assertEquals("by soon", TodoTime.label("soon", null, wed))
        assertNull(TodoTime.label(null, null, wed))
    }

    @Test fun quickPicks_skipWeekendWhenItIsTomorrow() {
        val picks = TodoTime.quickPicks(wed).toMap()
        assertEquals(wed, picks["Today"])
        assertEquals(wed.plusDays(1), picks["Tomorrow"])
        assertEquals(java.time.LocalDate.of(2026, 12, 19), picks["This weekend"])
        assertEquals(java.time.LocalDate.of(2026, 12, 21), picks["Next week"])
        val fri = java.time.LocalDate.of(2026, 12, 18)
        assertEquals(null, TodoTime.quickPicks(fri).toMap()["This weekend"])
    }
}
