package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Moment
import com.emilioeh.voicenotes.listen.Read
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DayRecapTest {
    private val zone = ZoneId.of("America/Chicago")
    private val today = LocalDate.of(2026, 12, 17)
    private fun ms(d: LocalDate, hour: Int) = d.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun rec(id: String, at: Long) = Recording(id, "Talk $id", at, 60_000, "a.wav", "recorded")
    private fun read(id: String, heard: List<LocalDate> = emptyList(), moments: List<Long> = emptyList()) = Read(
        id, "", "Piece $id", "", 0, emptyList(),
        moments = moments.mapIndexed { i, t -> Moment("m$i", i, "passage", t) },
        heardDays = heard.map { it.toEpochDay() },
    )

    @Test fun daysIncludeTodayAndEveryDayWithSomething() {
        val days = DayRecap.days(
            listOf(rec("a", ms(today.minusDays(2), 9)), rec("b", ms(today.minusDays(2), 15))),
            listOf(read("r", heard = listOf(today.minusDays(5)), moments = listOf(ms(today.minusDays(1), 20)))),
            today, zone,
        )
        assertEquals(listOf(today, today.minusDays(1), today.minusDays(2), today.minusDays(5)), days)
    }

    @Test fun lateEveningCountsInTheLocalDay() {
        // 11 PM in Chicago is already the next day in UTC.
        assertEquals(today, DayRecap.dayOf(ms(today, 23), zone))
    }

    @Test fun heardMeansMovedOnThatDayOrMarkedSomething() {
        val reads = listOf(
            read("listened", heard = listOf(today)),
            read("marked", moments = listOf(ms(today, 10), ms(today.minusDays(1), 10))),
            read("other", heard = listOf(today.minusDays(1))),
        )
        val h = DayRecap.heard(reads, today, zone)
        assertEquals(listOf("listened", "marked"), h.map { it.read.id })
        assertEquals(1, h[1].moments.size)
    }

    @Test fun firstSentence() {
        assertEquals("Ana and the team planned the launch.", DayRecap.firstSentence("Ana and the team planned the launch. The beta ships Friday."))
        assertEquals("No full stop here", DayRecap.firstSentence("No full stop here"))
        assertNull(DayRecap.firstSentence("  "))
        val long = DayRecap.firstSentence("word ".repeat(100), max = 30)!!
        assertTrue(long.endsWith("…") && long.length <= 31)
    }

    @Test fun tidyDropsHeadingsListsAndQuotes() {
        assertEquals(
            "Mostly about the launch. The beta ships Friday.",
            DayRecap.tidy("## Recap\n\"- Mostly about the launch.\n- The beta ships Friday.\""),
        )
        assertEquals("A calm day.", DayRecap.tidy("Recap of the day:\nA calm day."))
    }

    @Test fun promptHasEachRecordingAndFitsItsLimit() {
        val n = DayRecap.NoteDay(
            rec("a", ms(today, 9)), "Ana and Sam planned the launch.",
            listOf(Person(0, "Ana"), Person(1, "Speaker 2")),
            listOf(NotesFormat.KeyPoint("The beta ships Friday", emptyList())),
            listOf(NoteItem("Ship Friday", "Ana", null, "ship friday")),
            emptyList(),
        )
        val noNotes = n.copy(recording = rec("b", ms(today, 10)), overview = null)
        val p = DayRecap.prompt(listOf(n, noNotes), emptyList())
        assertTrue(p.contains("Recording 1: Talk a"))
        assertTrue(p.contains("With: Ana\n"))
        assertTrue(!p.contains("Talk b"))
        val cut = DayRecap.prompt(listOf(n.copy(overview = "x ".repeat(2000))), emptyList(), perNote = 300)
        assertTrue(cut.length < 1200)
    }

    @Test fun youAreWhoeverIsInMostRecordings() {
        assertEquals("Sam", DayRecap.youOf(listOf(setOf("Sam", "Lily"), setOf("Sam", "Kai"), setOf("Ana"))))
        assertNull(DayRecap.youOf(listOf(setOf("Sam", "Lily"))))
        assertNull(DayRecap.youOf(listOf(setOf("Ana"), setOf("Ben"), setOf("Cy"))))
    }

    @Test fun kindOfRecordingIsReadLeniently() {
        assertEquals("casual", com.emilioeh.voicenotes.ai.NotesMaker.kindOf("Casual."))
        assertEquals("errand", com.emilioeh.voicenotes.ai.NotesMaker.kindOf("errand"))
        assertEquals("work", com.emilioeh.voicenotes.ai.NotesMaker.kindOf("I think it's a chat"))
    }
}
