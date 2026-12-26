package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class VoicesTest {
    private fun named(n: String) = Voices.all.first { it.name == n }

    @Test fun everyoneIsThereOnceInTheirGroup() {
        assertEquals(mapOf(Voices.Group.WOMEN to 16, Voices.Group.MEN to 14, Voices.Group.CHARACTERS to 12), Voices.all.groupingBy { it.group }.eachCount())
        assertEquals(42, Voices.all.map { it.id }.toSet().size)
        assertEquals(42, Voices.all.map { it.name }.toSet().size)
        assertEquals("Maeve", Voices.byId(Voices.DEFAULT)?.name)
    }

    @Test fun theLineHasAFixedOrder() {
        assertEquals("British, adult, middle voice, lively and steady", named("Maeve").line)
        val people = Regex("(British|American), (young|young adult|adult|middle-aged), (lower|middle|higher) voice, (calm|lively) and (slow|steady|quick)")
        Voices.all.filter { it.group != Voices.Group.CHARACTERS }.forEach { assertTrue(it.line, people.matches(it.line)) }
    }

    @Test fun aVoiceTheAppNoLongerHasBecomesMaeve() {
        assertEquals(Voices.DEFAULT, Voices.known("af_heart"))
        assertEquals(Voices.DEFAULT, Voices.known(null))
        assertEquals(named("Teddy").id, Voices.known(named("Teddy").id))
    }

    @Test fun someoneElseWithTheSameAccentGivesTheAnswers() {
        Voices.all.forEach { v ->
            val o = Voices.byId(Voices.other(v.id))!!
            assertTrue(v.name, o.id != v.id)
            if (v.group != Voices.Group.CHARACTERS) assertEquals(v.line.substringBefore(","), o.line.substringBefore(","))
        }
    }

    /** Quiet, then a second of sound, then quiet: only the sound stays, with a little room on both sides. */
    @Test fun theQuietAroundASentenceGoes() {
        val rate = 24_000
        val made = FloatArray(rate * 2) { if (it in 6_000 until 30_000) 0.2f * sin(it * 0.06f) else 0f }
        val t = Trim(rate, 1.5f)
        var ready = 0
        made.toList().chunked(1_920).forEach { t.add(it.toFloatArray()); assertTrue(t.ready >= ready); ready = t.ready }
        val out = t.whole()
        assertTrue("${out.size}", out.size in 24_000..24_000 + 4 * rate / 25)
        assertTrue(abs(out.max() - 0.3f) < 0.01f)
    }

    /** What was handed to the player stays as it was while more arrives. */
    @Test fun aLongSentenceKeepsWhatWasAlreadyPlayed() {
        val made = FloatArray(24_000 * 9) { 0.3f * sin(it * 0.05f) }
        val t = Trim(24_000, 1f)
        made.toList().chunked(1_920).forEach { t.add(it.toFloatArray()) }
        assertEquals(made.size, t.ready)
        for (k in made.indices step 997) assertEquals(made[k], t.sound[k], 1e-6f)
    }
}
