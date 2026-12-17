package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesFormatTest {
    private fun seg(speaker: Int, text: String, at: Long) = Segment(at, at + 1000, text, speaker)

    private val meeting = listOf(
        seg(0, "Thanks for coming in.", 0),
        seg(0, "Can you send me the tour dates?", 2000),
        seg(1, "Sure, I'll send them by Friday.", 5000),
        seg(1, "I usually write everything down in OneNote on the bus.", 8000),
        seg(0, "Okay, let's go with the Austin venue then.", 12000),
    )

    @Test fun numbersOneLinePerTurn() {
        val lines = NotesFormat.lines(meeting, mapOf(0 to "Ana"))
        assertEquals(3, lines.size)
        assertEquals("[1] Ana: Thanks for coming in. Can you send me the tour dates?", lines[0].render())
        assertEquals("[2] Speaker 2: Sure, I'll send them by Friday. I usually write everything down in OneNote on the bus.", lines[1].render())
        assertEquals(5000L, lines[1].startMs)
    }

    @Test fun splitsLongTurns() {
        val long = (0 until 30).map { seg(0, "one two three four five six seven eight nine ten.", it * 1000L) }
        val lines = NotesFormat.lines(long, emptyMap(), maxWords = 80)
        assertTrue(lines.size >= 3)
        assertTrue(lines.all { it.text.split(' ').size <= 80 })
    }

    @Test fun readsToDoLinesAndDropsVagueTimes() {
        val raw = """
            - Speaker 2 | Send the tour dates | by Friday | 2
            - Ana | Book the Austin venue | not specified | 3
            - Ana | Share notes | when answering questions about gigs | 4
            - Who | what they will do | when | line number
        """.trimIndent()
        val t = NotesFormat.todos(raw)
        assertEquals(3, t.size)
        assertEquals("Speaker 2", t[0].who)
        assertEquals("Send the tour dates", t[0].what)
        assertEquals("Friday", t[0].by)
        assertEquals(2, t[0].line)
        assertNull(t[1].by)
        assertEquals(3, t[1].line)
        assertNull(t[2].by)
    }

    @Test fun noneMeansEmpty() {
        assertTrue(NotesFormat.todos("None").isEmpty())
        assertTrue(NotesFormat.decisions("None.").isEmpty())
        assertTrue(NotesFormat.bullets("Nothing was decided.").isEmpty())
    }

    @Test fun keepsWhenOnlyWhenItWasSaid() {
        assertEquals("Friday", NotesFormat.whenSaid("Friday", "sure, i'll send them by friday."))
        assertNull(NotesFormat.whenSaid("tomorrow", "sure, i'll send them by friday."))
        assertNull(NotesFormat.cleanWhen("-"))
        assertNull(NotesFormat.cleanWhen("during discussion"))
        assertNull(NotesFormat.cleanWhen("if interested in such tools"))
        assertEquals("next week", NotesFormat.cleanWhen("next week"))
    }

    @Test fun anHourLongTranscriptIsReadInPartsWithNothingLeftOut() {
        // About an hour of talk: 9,000 words in turns of 15 to 60 words between two people.
        val words = "we went over the budget and the launch plan for the spring and who owns each part".split(" ")
        var at = 0L
        var said = 0
        val segs = mutableListOf<Segment>()
        var k = 0
        while (said < 9_000) {
            val n = 15 + (k * 7) % 46
            segs += seg(k % 2, (0 until n).joinToString(" ") { words[(it + k) % words.size] }, at)
            at += n * 400L; said += n; k++
        }
        segs += seg(1, "I'll send Lucia the signed contract on Friday.", at)
        val lines = NotesFormat.lines(segs, mapOf(0 to "Ana", 1 to "Ben"))
        // Rough token count, a bit heavier than real tokenizers for English.
        val count = { t: String -> t.length / 3 }
        val budget = 8192 - 300 - 1150
        val parts = NotesFormat.split(lines, budget, count)
        assertTrue("An hour should take more than one part at 8K: ${parts.size}", parts.size in 2..4)
        assertEquals(lines, parts.flatten())
        parts.forEach { p -> assertTrue(p.sumOf { count(it.render()) + 1 } <= budget) }
        assertTrue(parts.last().last().text.contains("signed contract"))
    }

    @Test fun joinsWhoAndWhatWrittenOnTwoLines() {
        val d = NotesFormat.decisions("- Who: Maria\nWhat was decided: Move the cleaning to Tuesday at three.")
        assertEquals(1, d.size)
        assertEquals("Maria", d[0].who)
        assertTrue(d[0].what.startsWith("Move the cleaning"))
    }

    @Test fun dropsDecisionsThatOnlyNameSomeone() {
        val d = NotesFormat.decisions("- Maria (Speaker 1)\n- Speaker 2\n- Use Kokoro\n- Ana: Move the call to Tuesday")
        assertEquals(listOf("Use Kokoro", "Move the call to Tuesday"), d.map { it.what })
    }

    @Test fun readsDecisionsAndCheckAnswers() {
        val d = NotesFormat.decisions("- Ana: Go with the Austin venue\n- Everyone: Meet again in May")
        assertEquals(2, d.size)
        assertEquals("Ana", d[0].who)
        assertEquals("Go with the Austin venue", d[0].what)
        val v = NotesFormat.verdicts("1: yes\n2: No\n3. yes - they promised")
        assertEquals(mapOf(1 to true, 2 to false, 3 to true), v)
    }

    @Test fun findsTheSourceLine() {
        val lines = NotesFormat.lines(meeting, emptyMap())
        val todo = NotesFormat.Todo("Speaker 2", "Send the tour dates", "Friday", 2)
        val line = NotesFormat.lineFor(todo, lines)!!
        assertEquals(2, line.n)
        val src = NotesFormat.source(todo, line)
        assertEquals(5000L, src.atMs)
        assertTrue(src.said.contains("send them by Friday"))
        // A missing line number falls back to the line whose words match best.
        val guessed = NotesFormat.lineFor(NotesFormat.Todo("Ana", "Book the Austin venue", null, null), lines)
        assertEquals(3, guessed?.n)
    }

    @Test fun roundTripsThroughTheNoteFiles() {
        val summary = NotesFormat.summaryMarkdown("A planning call about the tour.", listOf("Austin is booked", "Dates come Friday"))
        val split = NotesFormat.splitSummary("_Made with Qwen_\n\n$summary")!!
        assertEquals("A planning call about the tour.", split.first)
        assertTrue(split.second.contains("- Austin is booked"))
        assertFalse(NotesFormat.isNewShape("Short overview.\n\n- point"))

        val todo = NotesFormat.Todo("Speaker 2", "Send the tour dates", "Friday", 2)
        val md = NotesFormat.todosMarkdown(listOf(todo to NotesFormat.Source(65000, "Speaker 2", "Sure, I'll send them by Friday.")))
        val items = NoteItems.todos(md)
        assertEquals(1, items.size)
        assertEquals("Send the tour dates", items[0].text)
        assertEquals("Speaker 2", items[0].who)
        assertEquals("Friday", items[0].by)
        assertEquals(65000L, items[0].atMs)
        assertEquals("Speaker 2: Sure, I'll send them by Friday.", items[0].said)

        assertTrue(NoteItems.todos(NotesFormat.todosMarkdown(emptyList())).isEmpty())
        assertTrue(NoteItems.decisions(NotesFormat.decisionsMarkdown(emptyList())).isEmpty())
        val decisions = NoteItems.decisions(NotesFormat.decisionsMarkdown(listOf(NotesFormat.Decision("Ana", "Go with Austin"))))
        assertEquals("Ana", decisions.single().who)
    }

    @Test fun readsLineNumbersOffTheEnd() {
        assertEquals("The launch moves to May" to listOf(4, 9), NotesFormat.lineRef("The launch moves to May | 4, 9"))
        assertEquals("Go with Austin" to listOf(12), NotesFormat.lineRef("Go with Austin (line 12)"))
        assertEquals("Go with Austin" to listOf(3), NotesFormat.lineRef("Go with Austin [3]"))
        // A year in brackets is part of the words, not a line number.
        assertEquals("The lease ends (2027)" to emptyList<Int>(), NotesFormat.lineRef("The lease ends (2027)"))
        assertEquals("Budget | Q3 plan" to emptyList<Int>(), NotesFormat.lineRef("Budget | Q3 plan"))
    }

    @Test fun keyPointsAreThemesWithTheirMoments() {
        val lines = NotesFormat.lines(meeting, mapOf(0 to "Ana"))
        val themes = NotesFormat.themes("- The tour dates come by Friday | 1, 2\n- The Austin venue is chosen | 3\n- A theme with no lines")
        assertEquals(listOf(1, 2), themes[0].lines)
        assertEquals(listOf(1, 2), NotesFormat.linesFor(themes[0], lines).map { it.n })
        // With no line numbers, the best-matching line stands in.
        assertEquals(1, NotesFormat.linesFor(NotesFormat.Theme("Austin venue", emptyList()), lines).size)

        val withMoments = themes.map { t -> t.text to NotesFormat.linesFor(t, lines).map { NotesFormat.source(t.text, it) } }
        val md = NotesFormat.summaryWithMoments("A planning call.", withMoments)
        val split = NotesFormat.splitSummary(md)!!
        val back = NotesFormat.keyPoints(split.second)
        assertEquals(3, back.size)
        assertEquals("The tour dates come by Friday", back[0].text)
        assertEquals(listOf(2000L, 5000L), back[0].moments.map { it.first })
        assertEquals(12000L, back[1].moments.single().first)
        assertTrue(back[1].moments.single().second.startsWith("Ana: "))
    }

    @Test fun decisionsKeepWhereTheyWereSaid() {
        val lines = NotesFormat.lines(meeting, mapOf(0 to "Ana"))
        val d = NotesFormat.decisions("- Ana: Go with the Austin venue | 3").single()
        assertEquals("Go with the Austin venue", d.what)
        assertEquals(3, d.line)
        val line = NotesFormat.lineFor(d, lines)!!
        val md = NotesFormat.decisionsWithSources(listOf(d to NotesFormat.source(d.what, line)))
        val items = NoteItems.decisions(md)
        assertEquals("Ana", items.single().who)
        assertEquals("Go with the Austin venue", items.single().text)
        assertEquals(12000L, items.single().atMs)
    }

    @Test fun findsPromisesTheModelSkipped() {
        val lines = NotesFormat.lines(meeting, mapOf(0 to "Ana"))
        assertEquals(listOf(2), NotesFormat.unclaimedPromises(lines, emptyList()).map { it.n })
        val found = listOf(NotesFormat.Todo("Speaker 2", "Send the tour dates", "Friday", 2))
        assertTrue(NotesFormat.unclaimedPromises(lines, found).isEmpty())
    }

    @Test fun aDecisionPointsAtThePersonWhoMadeIt() {
        val lines = NotesFormat.lines(meeting, mapOf(0 to "Ana"))
        // The model points at Ana's question; Speaker 2 answers in the next line.
        assertEquals(2, NotesFormat.lineFor(NotesFormat.Decision("Speaker 2", "Send the tour dates by Friday", 1), lines)!!.n)
        assertEquals(1, NotesFormat.lineFor(NotesFormat.Decision("Ana", "Ask for the tour dates", 1), lines)!!.n)
    }

    // ------------------------------------------------------------------ casual recordings (a walk with a child)

    private val walk = listOf(
        seg(0, "How about I get them for you from now on? I'll grab them for you.", 70_000),
        seg(1, "I find them that myself.", 83_000),
        seg(0, "You want to try again?", 86_000),
        seg(1, "Yeah.", 90_000),
        seg(0, "I'm out just walking with the kiddo. I am getting pretty frustrated by my phone plan running out of data.", 104_000),
        seg(1, "Look, a red one.", 120_000),
        seg(0, "Rosa basically said, no, I don't want to. And then my sister had to explain.", 335_000),
    )

    @Test fun lineRangesWithADashAreRead() {
        val t = NotesFormat.themes("- Lily and Sam go for a walk | 1, 3–5, 10")
        assertEquals("Lily and Sam go for a walk", t.single().text)
        assertEquals(listOf(1, 3, 4, 5, 10), t.single().lines)
    }

    @Test fun olderKeyPointsLoseLeftoverLineNumbers() {
        val p = NotesFormat.keyPoints("- Going for a walk and looking at leaves | 1, 3–5, 10, 12, 14, 18, 27\n  > 1:44 Sam: I said I'm taking a walk with Lily.")
        assertEquals("Going for a walk and looking at leaves", p.single().text)
        assertEquals(1, p.single().moments.size)
    }

    @Test fun aPointIsKeptOnlyWithALineThatBacksItUp() {
        val lines = NotesFormat.lines(walk, mapOf(0 to "Sam", 1 to "Lily"))
        val byN = lines.associateBy { it.n }
        // The model pointed at "You want to try again?" and the usage line; only the second backs it up.
        val point = "Sam is annoyed by the phone plan running out of data"
        val pointed = listOf(byN[3]!!, byN[5]!!)
        assertEquals(listOf(5), NotesFormat.backing(point, pointed, lines, listOf("Sam", "Lily")).map { it.n })
        // A point no line backs up is left out; names alone don't count.
        assertTrue(NotesFormat.backing("Lily likes dinosaurs", listOf(byN[2]!!), lines, listOf("Sam", "Lily")).isEmpty())
        // Pointing at nothing useful still finds the line that matches best.
        assertEquals(listOf(7), NotesFormat.backing("Rosa didn't want to give his sister a ride", listOf(byN[1]!!), lines, listOf("Sam")).map { it.n })
    }

    @Test fun repeatsInOtherWordsAreLeftOut() {
        val todos = listOf(
            NotesFormat.Todo("Sam", "Get the leaves for Lily", null, 1),
            NotesFormat.Todo("Sam", "Grab the leaves when Lily tells him which ones", null, 2),
            NotesFormat.Todo("Sam", "Get leaves for Lily", null, 1),
            NotesFormat.Todo("Sam", "Grab leaves on behalf of Lily and have her tell him which ones to get", null, 2),
            NotesFormat.Todo("Sam", "Email the landlord about the heater", null, 2),
        )
        val kept = NotesFormat.withoutRepeats(todos, { it.what }, { it.line })
        // All four are the same offer to get the leaves.
        assertEquals(listOf("Get the leaves for Lily", "Email the landlord about the heater"), kept.map { it.what })
    }

    @Test fun kindAndAsidesAreKeptApartFromKeyPoints() {
        val src = NotesFormat.Source(104_000, "Sam", "I am getting pretty frustrated by my phone plan running out of data.")
        val md = NotesFormat.summaryWithMoments(
            "A walk with Lily.",
            listOf("Looking for leaves" to emptyList()),
            listOf("Annoyed the phone plan's data runs out" to listOf(src)),
            NotesFormat.CASUAL,
        )
        assertEquals(NotesFormat.CASUAL, NotesFormat.kind(md))
        val split = NotesFormat.splitSummary(md)!!
        assertEquals("A walk with Lily.", split.first)
        assertEquals(listOf("Looking for leaves"), NotesFormat.keyPoints(split.second).map { it.text })
        val asides = NotesFormat.asides(md)
        assertEquals("Annoyed the phone plan's data runs out", asides.single().text)
        assertEquals(104_000L, asides.single().moments.single().first)
        assertFalse(NotesFormat.withoutKind(md).contains("kind"))
        assertNull(NotesFormat.kind(NotesFormat.summaryWithMoments("x", emptyList())))
    }
}
