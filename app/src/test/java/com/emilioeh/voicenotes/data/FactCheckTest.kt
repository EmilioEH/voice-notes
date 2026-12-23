package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FactCheckTest {
    private val passage = "Caffeine has a half-life of about five hours in healthy adults. Me: I paid forty dollars for parking. " +
        "A study of office workers found that ten minutes of daily stretching improved flexibility."

    @Test fun keepsOnlyGeneralClaimsWhoseWordsAreInThePassage() {
        val reply = """
            1. Caffeine has a half-life of about five hours in healthy adults. | "half-life of about five hours" | general | Caffeine
            2. I paid forty dollars for parking. | "I paid forty dollars for parking" | general
            3. Daily stretching improves flexibility more than weekly sessions. | "ten minutes of daily stretching improved flexibility" | study | my stretching
            4. Coffee cures headaches in everyone. | "coffee cures headaches" | general
        """.trimIndent()
        val got = FactCheck.parseClaims(reply, passage)
        assertEquals(2, got.size)
        assertEquals(FactCheck.Kind.GENERAL, got[0].kind)
        assertEquals(FactCheck.Kind.STUDY, got[1].kind)
        assertEquals("Caffeine", got[0].topic)
        assertEquals("", got[1].topic)
        assertTrue(FactCheck.parseClaims("NONE", passage).isEmpty())
    }

    @Test fun nothingPersonalGoesOnline() {
        assertTrue(FactCheck.shareable("Ibuprofen can raise blood pressure in some people."))
        assertFalse(FactCheck.shareable("My blood pressure looks fine today."))
        assertFalse(FactCheck.shareable("Dana should take ibuprofen only when needed.", listOf("Dana")))
        assertFalse(FactCheck.shareable("Call the clinic at 555-123-4567 to move it."))
        assertFalse(FactCheck.shareable("Too short."))
        assertFalse(FactCheck.shareable("Parking at the clinic cost forty dollars."))
        assertFalse(FactCheck.shareable("The follow-up appointment moved to next week."))
        assertTrue(FactCheck.generalPrompt(listOf(FactCheck.Claim("Ibuprofen can raise blood pressure.", "x", FactCheck.Kind.GENERAL))).contains("1. Ibuprofen"))
        assertTrue(FactCheck.shareableTopic("Ibuprofen"))
        assertFalse(FactCheck.shareableTopic("our family doctor"))
        assertFalse(FactCheck.shareableTopic("Dana", listOf("Dana")))
        assertEquals("caffeine half life five hours healthy adults", FactSources.keywords("Caffeine has a half-life of about five hours in healthy adults."))
    }

    @Test fun readsTheChecks() {
        assertEquals(setOf(0, 2), FactCheck.parseBacked("1 | yes\n2 | no\n**3** | yes", 3))
        val c = FactCheck.parseVerify("contradicted | 2 | The wall can't be seen from the Moon without help.", 3)!!
        assertEquals(FactCheck.Verdict.CONTRADICTED, c.verdict)
        assertEquals(2, c.source)
        assertEquals(FactCheck.Verdict.UNCLEAR, FactCheck.parseVerify("supported | 0 | nothing", 2)!!.verdict)
        assertNull(FactCheck.parseVerify("I think it's true", 2))
        assertEquals("how long caffeine stays in the body", FactCheck.parseClash("clash | how long caffeine stays in the body"))
        assertNull(FactCheck.parseClash("agree | caffeine"))
    }

    @Test fun countsAndFlags() {
        val c = Facts.Counts(claims = 34, checked = 14, supported = 2, pending = 0, contradicted = 1)
        assertEquals(11, c.unclear)
        assertEquals(
            "Fact check: 34 claims. 14 looked up online: 2 confirmed, 1 disagrees, 11 couldn't confirm.",
            com.emilioeh.voicenotes.ui.factsText(c, 0),
        )
        val fact = Facts.Claim("rec:x", "Sound travels faster in water than in air.", "q", FactCheck.Kind.GENERAL, backed = false, general = true)
        assertTrue(fact.mismatch && fact.flagged)
        val loose = fact.copy(general = false)
        assertFalse(loose.mismatch || loose.flagged)
        assertFalse(fact.copy(source = "read:y").mismatch)
    }
}
