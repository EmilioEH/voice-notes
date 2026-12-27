package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class SaidTest {
    @Before fun setUp() = Said.set(mapOf("colonel" to "kernel", "siobhan" to "shiv-awn", "quay" to "key"), mapOf("lead" to listOf(Said.Sense("led", "the metal"), Said.Sense("leed", "to guide"))))

    @Test fun knownWords_areSpelledBySound_andTheRestStays() {
        assertEquals("The kernel met shiv-awn at the key.", Said.say("The colonel met Siobhan at the quay."))
        assertEquals("Nothing to change here, at 9:30 — really.", Said.say("Nothing to change here, at 9:30 — really."))
        assertEquals("“shiv-awn's boat,” said the half-kernel.", Said.say("“Siobhan’s boat,” said the half-colonel."))
        assertEquals("shiv-awn's", Said.say("SIOBHAN'S"))
    }

    @Test fun aChoiceForThePlace_comesBeforeThePiece_beforeTheList() {
        val s = "The colonel took the lead."
        assertEquals("The kernel took the leed.", Said.say(s, here = mapOf(4 to "leed")))
        assertEquals("The koh-lo-nel took the lead.", Said.say(s, names = mapOf("colonel" to "koh-lo-nel")))
        assertEquals("The kur-nul took the lead.", Said.say(s, here = mapOf(1 to "kur-nul"), names = mapOf("colonel" to "koh-lo-nel")))
    }

    /** The word being said is found by counting, so the count can't change. */
    @Test fun theNumberOfWordsNeverChanges() {
        val s = "“Colonel,” she said, “Siobhan’s on the quay-side; go!”"
        assertEquals(ListenState.splitWords(s).size, ListenState.splitWords(Said.say(s)).size)
    }

    @Test fun wordsOnThePage() {
        assertEquals("O’Brien", Said.bare("“O’Brien’s"))
        assertEquals("Jean-Luc", Said.bare("(Jean-Luc),"))
        assertNull(Said.bare("—"))
        assertEquals("her-my-oh-nee", Said.tidy(" Her MY oh, nee! "))
        assertEquals("", Said.tidy(" 12 "))
    }
}
