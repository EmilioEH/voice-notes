package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.ui.FolderLooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class TodayTest {
    private val today = LocalDate.of(2026, 3, 12)

    private fun read(id: String, position: Int, sentences: Int, day: Long? = null, words: Int = 1500) = Read(
        id, "", id, "", 0, listOf(Block(List(words) { "word" }.joinToString(" "))), position, sentences, heardDays = listOfNotNull(day),
    )

    @Test fun `keeps listening to the last piece started and not finished`() {
        val reads = listOf(read("new", 0, 0), read("older", 5, 100, 10), read("latest", 5, 100, 12), read("done", 99, 100, 13))
        assertEquals("latest", Today.keepListening(reads)?.id)
        assertEquals("the one that's open wins", "older", Today.keepListening(reads, "older")?.id)
        assertEquals("a finished one doesn't, even when it's open", "latest", Today.keepListening(reads, "done")?.id)
        assertNull(Today.keepListening(listOf(read("new", 0, 0), read("done", 99, 100, 13))))
    }

    @Test fun `time left in words`() {
        assertEquals("5 min left", Today.standing(read("half", 50, 101)))
        assertEquals("10 min, not started", Today.standing(read("new", 0, 0)))
        assertEquals("10 min, finished", Today.standing(read("done", 100, 101)))
        assertEquals("1 min left", Today.standing(read("nearly", 99, 101)))
        assertEquals("3 h 20 min", Today.minutesText(200))
        assertEquals("2 h", Today.minutesText(120))
        assertEquals("30 sec", Today.lengthText(30_000))
        assertEquals("6 min", Today.lengthText(361_000))
    }

    @Test fun `to-dos due first, then the newest`() {
        fun todo(text: String, made: Long, due: LocalDate?) =
            Today.OpenTodo(Loop(Recording(id = text, title = text, createdAt = made, durationMs = 0, audioFileName = "a.wav", source = "recorded"), NoteItem(text, null, null, text), null), due)
        val sorted = Today.inOrder(listOf(todo("old", 1, null), todo("new", 3, null), todo("later", 2, today.plusDays(3)), todo("late", 1, today.minusDays(1))))
        assertEquals(listOf("late", "later", "new", "old"), sorted.map { it.loop.item.text })
    }

    @Test fun `recap shows the last day until today has its own`() {
        val yesterday = today.minusDays(1)
        assertEquals(yesterday, Today.recapDay(listOf(today, yesterday), today, todayWritten = false))
        assertEquals(today, Today.recapDay(listOf(today, yesterday), today, todayWritten = true))
        assertEquals("a brand-new app has only today", today, Today.recapDay(listOf(today), today, todayWritten = false))
    }

    @Test fun `who it was with`() {
        fun p(vararg n: String) = n.mapIndexed { i, s -> Person(i, s) }
        assertNull(Today.withWho(p("Sam", "Speaker 2"), "Sam"))
        assertEquals("with Theo", Today.withWho(p("Sam", "Theo"), "Sam"))
        assertEquals("with Priya, Theo and 2 more", Today.withWho(p("Priya", "Theo", "Ana", "Ben"), null))
    }

    @Test fun `a folder keeps its look and new ones differ`() {
        val first = FolderLooks.assign(emptyMap(), listOf("a", "b", "c"), 4)
        assertEquals(3, first.values.toSet().size)
        val later = FolderLooks.assign(first, listOf("b", "c", "d", "e"), 4)
        assertEquals(first["b"], later["b"])
        assertEquals(first["c"], later["c"])
        assertEquals("four folders, four looks", 4, later.values.toSet().size)
        assertEquals(5, FolderLooks.assign(later, listOf("b", "c", "d", "e", "f"), 4).size)
    }
}
