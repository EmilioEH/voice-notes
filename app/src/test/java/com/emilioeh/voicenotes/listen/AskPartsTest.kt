package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskPartsTest {

    // ---------------- when a spoken question ends

    private fun run(end: SpeechEnd, levels: List<Float>): SpeechEnd.Result {
        var r = SpeechEnd.Result.GOING
        for (l in levels) {
            r = end.feed(l)
            if (r != SpeechEnd.Result.GOING) return r
        }
        return r
    }

    private fun frames(ms: Int, level: Float) = List(ms / 20) { level }

    @Test fun questionEndsAfterAPause() {
        val e = SpeechEnd()
        val levels = frames(300, 0.003f) + frames(400, 0.003f) + frames(2000, 0.08f) + frames(1500, 0.004f)
        assertEquals(SpeechEnd.Result.ENDED, run(e, levels))
        assertTrue(e.heardSpeech)
    }

    @Test fun shortPausesInsideTheQuestionDontEndIt() {
        val e = SpeechEnd()
        val levels = frames(300, 0.003f) + frames(800, 0.08f) + frames(600, 0.004f) + frames(800, 0.08f)
        assertEquals(SpeechEnd.Result.GOING, run(e, levels))
    }

    @Test fun silenceGivesUpAfterTheWait() {
        val e = SpeechEnd(waitMs = 4000)
        assertEquals(SpeechEnd.Result.NOTHING_HEARD, run(e, frames(5000, 0.003f)))
        assertFalse(e.heardSpeech)
    }

    @Test fun aClickIsNotAQuestion() {
        val e = SpeechEnd(waitMs = 3000)
        val levels = frames(300, 0.003f) + frames(100, 0.2f) + frames(4000, 0.003f)
        assertEquals(SpeechEnd.Result.NOTHING_HEARD, run(e, levels))
    }

    @Test fun noisyRoomNeedsAClearlyLouderVoice() {
        val e = SpeechEnd(waitMs = 3000)
        // Steady road noise at 0.03 never counts as speech.
        assertEquals(SpeechEnd.Result.NOTHING_HEARD, run(e, frames(300, 0.03f) + frames(4000, 0.035f)))
        val e2 = SpeechEnd()
        assertEquals(SpeechEnd.Result.ENDED, run(e2, frames(300, 0.03f) + frames(1000, 0.15f) + frames(1500, 0.03f)))
    }

    @Test fun alwaysStopsAtTheLimit() {
        val e = SpeechEnd(maxMs = 5000)
        assertEquals(SpeechEnd.Result.ENDED, run(e, frames(300, 0.003f) + frames(10_000, 0.1f)))
    }

    // ---------------- cutting the answer into sentences while it's written

    private fun stream(vararg parts: String): List<String> {
        val s = SentenceStream()
        val out = ArrayList<String>()
        parts.forEach { out += s.feed(it) }
        out += s.finish()
        return out
    }

    @Test fun sentencesComeOutAsSoonAsTheyreDone() {
        val s = SentenceStream()
        assertEquals(emptyList<String>(), s.feed("The launch moved to"))
        assertEquals(emptyList<String>(), s.feed(" Friday the 14th."))
        // Only once the next one starts is the first known to be over.
        assertEquals(listOf("The launch moved to Friday the 14th."), s.feed(" Ana will"))
        assertEquals(listOf("Ana will send the slides."), s.feed(" send the slides.") + s.finish())
    }

    @Test fun numbersAndShortBitsDontCutASentence() {
        assertEquals(
            listOf("Yes. It costs 3.5 dollars a month, about 42 a year."),
            stream("Yes. It costs 3", ".5 dollars a month, about 42 a year."),
        )
    }

    @Test fun hiddenReasoningIsNeverSpoken() {
        assertEquals(
            listOf("It was in March, at the second meeting."),
            stream("<thi", "nk>Let me look. The user wants a date.</th", "ink>\n\nIt was in March, at the second meeting."),
        )
        assertEquals(listOf("Nothing here covers that."), stream("<think>\n\n</think>\n\nNothing here covers that."))
    }

    @Test fun markdownIsTidiedAndSourceMarksStay() {
        assertEquals(
            listOf("The main point is that sleep helps memory [2].", "Two studies show it."),
            stream("**The main point** is that *sleep* helps memory [2].\n- Two studies show it."),
        )
        assertEquals("It was in March [2,3].", SentenceStream.tidy("It was in March [Passage 2, 3]."))
    }

    @Test fun aSourceMarkAfterTheFullStopStaysWithItsSentence() {
        val s = SentenceStream()
        assertEquals(emptyList<String>(), s.feed("Ana sends the slides on Friday. ["))
        assertEquals(listOf("Ana sends the slides on Friday. [2]"), s.feed("2] Then the team reviews them. [3"))
        assertEquals(emptyList<String>(), s.feed("]"))
        assertEquals(listOf("Then the team reviews them. [3]"), s.finish())
    }

    @Test fun sourceMarksComeOffTheSentenceAsNumbers() {
        assertEquals(AnswerLine("It was in March.", listOf(2, 3)), AskPrompt.parse("It was in March [2,3]."))
        assertEquals(AnswerLine("Ana sends the slides on Friday.", listOf(2)), AskPrompt.parse("Ana sends the slides on Friday. [2]"))
        assertEquals(AnswerLine("No marks here.", emptyList()), AskPrompt.parse("No marks here."))
    }

    @Test fun anUnmarkedSentenceIsMatchedToThePassageItsWordsCameFrom() {
        val passages = listOf(
            AskPassage("James lived with his two horrible aunts, Sponge and Spiker.", "James", AskPrompt.JUST_HEARD),
            AskPassage("Inside the peach he met the Centipede, the Earthworm and the Grasshopper.", "James", AskPrompt.THIS_PIECE),
        )
        assertEquals(2, AskPrompt.guessSource("He meets the Centipede, the Earthworm and an old Grasshopper.", passages))
        assertEquals(1, AskPrompt.guessSource("His aunts are called Sponge and Spiker.", passages))
        assertEquals(null, AskPrompt.guessSource("This doesn't seem to cover it.", passages))
    }

    @Test fun theSourceShowsTheSentenceTheAnswerLeanedOn() {
        val parts = AskPrompt.sentencesOf("The peach grew huge. Inside it lived the Centipede and the Earthworm! Then it rolled away.")
        assertEquals(3, parts.size)
        assertEquals(1, AskPrompt.bestSentence(parts, "Who are the insects? The Centipede and the Earthworm."))
    }

    @Test fun spokenAndWrittenAnswersAreAskedForDifferently() {
        assertTrue(AskPrompt.system(true).contains("out loud"))
        assertTrue(!AskPrompt.system(false).contains("out loud"))
        assertTrue(AskPrompt.system(false).contains("[2]"))
    }

    @Test fun unfinishedThinkingLeavesNothing() {
        assertEquals(emptyList<String>(), stream("<think>I wonder about this"))
    }

    // ---------------- what the model reads

    private val count: (String) -> Int = { t -> t.split(Regex("\\s+")).count { it.isNotBlank() } }

    @Test fun promptPutsWhatWasHeardThenPassagesThenTheQuestion() {
        val passages = listOf(
            AskPassage("Ana said the beta ships Friday.", "Launch notes", AskPrompt.THIS_PIECE, 0.8f, block = 3),
            AskPassage("The budget is 40 thousand.", "Q3 planning", "Work", 0.5f, readId = "x"),
        )
        val (p, kept) = AskPrompt.build("When does the beta ship?", "Launch notes", listOf("We talked about dates."), passages, count, recentAt = 12)
        assertEquals(AskPrompt.JUST_HEARD, kept[0].where)
        assertEquals(12, kept[0].sentence)
        assertEquals(passages, kept.drop(1))
        assertTrue(p.indexOf("We talked about dates.") < p.indexOf("Ana said the beta ships Friday."))
        assertTrue(p.contains("[1] What they just heard in \"Launch notes\""))
        assertTrue(p.contains("[2] From this piece:"))
        assertTrue(p.contains("[3] From \"Q3 planning\" (Work):"))
        assertTrue(p.trimEnd().endsWith("Question: When does the beta ship?"))
    }

    @Test fun passagesStopAtTheBudget() {
        val big = AskPassage(List(500) { "word" }.joinToString(" "), "Long", AskPrompt.THIS_PIECE)
        val small = AskPassage("Small fact here.", "Short", "Work")
        val (p, kept) = AskPrompt.build("q?", "T", emptyList(), listOf(big, big, small), count, budget = 700)
        assertEquals(listOf(big, small), kept)
        assertTrue(p.contains("[2] From \"Short\" (Work):"))
        assertTrue(count(p) < 760)
    }

    @Test fun whatWasHeardTakesLessRoomWhenTheQuestionIsntAboutIt() {
        val heard = List(40) { i -> "Sentence number $i is about the aunts and their house." }
        val (wide, _) = AskPrompt.build("q?", "T", heard, emptyList(), count, budget = 900)
        val (narrow, _) = AskPrompt.build("q?", "T", heard, emptyList(), count, budget = 900, recentShare = 8)
        assertTrue(count(wide) in 250..310)
        assertTrue(count(narrow) < 125)
        assertTrue(narrow.contains("Sentence number 39"))
    }

    @Test fun questionsAboutWhatWasJustHeard() {
        assertTrue(AskPrompt.aboutWhatWasHeard("What does that mean?"))
        assertTrue(AskPrompt.aboutWhatWasHeard("Why did he do that?"))
        assertTrue(AskPrompt.aboutWhatWasHeard("Who is she?"))
        assertFalse(AskPrompt.aboutWhatWasHeard("What caused the peach to grow?"))
        assertFalse(AskPrompt.aboutWhatWasHeard("What are the things that turn the peach into magic?"))
    }

    @Test fun knowsTheNotCoveredLine() {
        assertTrue(AskPrompt.saysNotCovered("This doesn't seem to cover it."))
        assertTrue(AskPrompt.saysNotCovered("The passages don't answer that."))
        assertFalse(AskPrompt.saysNotCovered("She didn't say goodbye to her aunts [2]."))
        assertFalse(AskPrompt.saysNotCovered("A cyclone carried the house to Oz [5]."))
    }

    @Test fun whileReadingItSaysWhereItsLooking() {
        fun p(section: String?) = AskPassage("x", "James and the Giant Peach", AskPrompt.THIS_PIECE, section = section)
        assertEquals(null, com.emilioeh.voicenotes.ui.readingLine(emptyList()))
        assertEquals("Reading 2 passages", com.emilioeh.voicenotes.ui.readingLine(listOf(p(null), p(null))))
        assertEquals("Reading 3 passages from Chapter 1 and Chapter 5", com.emilioeh.voicenotes.ui.readingLine(listOf(p("1"), p("5"), p("1"))))
        assertEquals(
            "Reading 5 passages from Chapter 1, Chapter 5, Chapter 9 and more",
            com.emilioeh.voicenotes.ui.readingLine(listOf(p("1"), p("5"), p("9"), p("12"), p(null))),
        )
    }

    @Test fun whatWasHeardKeepsItsEnd() {
        val heard = (1..300).joinToString(" ") { "w$it" }
        val trimmed = AskPrompt.trimToTokens(heard, count, 50)
        assertEquals(50, count(trimmed))
        assertTrue(trimmed.endsWith("w300"))
    }

    @Test fun keywordBlocksFindTheQuestionsWords() {
        val blocks = listOf(
            "Introduction to the study.",
            "Participants slept eight hours before the memory test.",
            "The weather was nice.",
            "Memory improved after sleep in every group.",
        )
        assertEquals(listOf(1, 3), AskPrompt.keywordBlocks(blocks, "What did sleep do to memory?").sorted())
        assertEquals(emptyList<Int>(), AskPrompt.keywordBlocks(blocks, "the and of"))
    }

    @Test fun geminiGetsTheQuestionFirstAndThePassages() {
        val t = AskPrompt.forGemini(
            "Is this study any good?", "Sleep and memory", "They tested 40 students.",
            listOf(AskPassage("Only 40 students took part.", "Sleep and memory", AskPrompt.THIS_PIECE)),
        )
        assertTrue(t.startsWith("Is this study any good?"))
        assertTrue(t.contains("Just heard:\nThey tested 40 students."))
        assertTrue(t.contains("Passage 1 (this piece):\nOnly 40 students took part."))
    }

    @Test fun answersUseAnotherVoiceWithTheSameAccent() {
        val voices = listOf("af_heart", "af_bella", "am_michael", "bf_emma", "bm_george")
        assertEquals("af_bella", AskPrompt.answerVoice("af_heart", voices))
        assertEquals("bf_emma", AskPrompt.answerVoice("bm_george", voices))
        assertEquals("af_heart", AskPrompt.answerVoice("af_heart", listOf("af_heart")))
    }

    @Test fun sourceLabelsNameChapterAndPageNotThisPiece() {
        assertEquals("Chapter 3", AskPrompt.chapterName("3"))
        assertEquals("Chapter IV", AskPrompt.chapterName("iv."))
        assertEquals("The Old Man", AskPrompt.chapterName("The Old Man"))
        val inPiece = AskPassage("x", "James and the Giant Peach", AskPrompt.THIS_PIECE, section = "7", page = 41)
        assertEquals("Chapter 7 · page 41", inPiece.label)
        assertEquals("Chapter 7", inPiece.copy(page = 0).label)
        assertEquals("page 41", inPiece.copy(section = null).label)
        assertEquals("", inPiece.copy(section = null, page = 0).label)
        assertEquals("What you just heard", inPiece.copy(where = AskPrompt.JUST_HEARD).label)
        assertEquals("James and the Giant Peach · Chapter 7 · page 41", inPiece.copy(where = "Books").label)
        assertEquals("Launch notes · Work", AskPassage("x", "Launch notes", "Work").label)
    }

    @Test fun placeOfFindsTheChapterAndPage() {
        val blocks = listOf(
            Block("1", heading = true), Block("James lived with his aunts.", page = 3), Block("They were horrible."),
            Block("2", heading = true, page = 9), Block("The old man came.", page = 9),
        )
        assertEquals("1" to 3, AskPrompt.placeOf(blocks, 2))
        assertEquals("2" to 9, AskPrompt.placeOf(blocks, 4))
        assertEquals(null to 0, AskPrompt.placeOf(blocks, 99))
        assertEquals(null to 0, AskPrompt.placeOf(listOf(Block("No headings here.")), 0))
    }

    @Test fun epubKeepsPrintedPageNumbers() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
            put("OEBPS/book.opf", """<package><metadata><dc:title>Peach</dc:title></metadata><manifest><item id="c1" href="c1.xhtml"/><item id="c2" href="c2.xhtml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            put("OEBPS/c1.xhtml", """<html><body><span epub:type="pagebreak" id="page5" title="5"></span><h2>1</h2><p>James lived with his two aunts in a house on a hill.</p><p>One day <span role="doc-pagebreak" aria-label="6"></span>an old man came.</p><span class="pagenum">7</span><p>He gave James a bag of tiny green things.</p></body></html>""")
            put("OEBPS/c2.xhtml", """<html><body><h2>2</h2><p>The peach began to grow and grow.</p></body></html>""")
        }
        val a = Documents.epub(out.toByteArray(), null)
        val pages = a.blocks.associate { it.text to it.page }
        assertEquals(5, pages["James lived with his two aunts in a house on a hill."])
        assertEquals(5, pages["One day an old man came."])
        assertEquals(7, pages["He gave James a bag of tiny green things."])
        assertEquals(7, pages["The peach began to grow and grow."])
        assertTrue(a.blocks.none { it.text == "7" })
    }

    @Test fun keywordBlocksWeighRareWordsOverTheBooksSubject() {
        val blocks = listOf(
            "The peach grew bigger than a house, a huge peach on the hill.",
            "James climbed into the peach, and the peach was warm inside.",
            "The old man gave James a bag of magic green things that would turn everything wonderful.",
            "Crowds came to see the peach. Everyone talked about the peach.",
        )
        assertEquals(2, AskPrompt.keywordBlocks(blocks, "What are the things that turn the peach into magic?").first())
    }
}
