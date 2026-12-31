package com.emilioeh.voicenotes

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import com.emilioeh.voicenotes.ai.VoiceScript
import com.emilioeh.voicenotes.data.Aloud
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Said
import com.emilioeh.voicenotes.listen.Sentences
import com.emilioeh.voicenotes.ui.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Tones and look-alike words worked out ahead, saved part by part, and changing how a word is said. Made-up text only. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AloudTest : HomeStage() {
    private fun tide(position: Int = 0, heard: Boolean = true) = Read(
        "tide", "", "The tide table and other quiet books", "", at(0, 9, 0),
        listOf(Block("Morning", heading = true), Block("The pipes were made of lead. Siobhan waited on the pier.")) + List(35) { Block("The tide came in twice that day. Nobody on the pier looked at the clock. She ran.") },
        position = position, sentences = if (heard) 108 else 0, heardDays = if (heard) listOf(java.time.LocalDate.now().toEpochDay()) else emptyList(),
    )

    private var asked = 0
    /** Stands in for the notes model: every third sentence is soft and slow, and look-alike words mean the first thing. */
    private fun answer(system: String, user: String): String {
        asked++
        return if ("two meanings" in user) Regex("""(?m)^(\d+)\. """).findAll(user).joinToString("\n") { "${it.groupValues[1]} | A" }
        else Regex("""(?m)^(\d+)\. """).findAll(user.substringAfter("Sentences:")).joinToString("\n") { it.groupValues[1].let { n -> if (n.toInt() % 3 == 0) "$n | soft | slow | short" else "$n | neutral | normal | short" } }
    }

    private fun fresh(r: Read) {
        clear(app); File(app.filesDir, "reads").listFiles()?.forEach { it.delete() }; app.aloud.reload()
        Said.load(app)
        app.reads.save(r)
    }

    @Test fun startsWhereTheListenerIs_savesEachPart_andPicksUpThere() = runBlocking {
        fresh(tide(position = 45))
        val ss = Sentences.of(app.reads.get("tide")!!.blocks).first
        assertEquals(108, ss.size)
        assertTrue(app.aloud.waiting())
        // Stopped after two parts, as when the phone comes off the charger or Android closes the app.
        assertTrue(app.aloud.work(2, { false }) { s, u, _ -> answer(s, u) })
        app.aloud.reload()
        assertEquals(setOf(2, 3), app.aloud.ready("tide", ss)!!.parts)
        assertEquals(80 - 45, app.aloud.readyAhead("tide", ss, 45))
        assertEquals(0, app.aloud.readyAhead("tide", ss, 10))
        // An answer that never came keeps nothing half done.
        assertTrue(app.aloud.work(9, { false }) { _, _, _ -> null })
        assertEquals(setOf(2, 3), app.aloud.ready("tide", ss)!!.parts)
        val before = asked
        assertEquals(false, app.aloud.work(Int.MAX_VALUE, { false }) { s, u, _ -> answer(s, u) })
        assertEquals("four parts left, and one question about look-alike words", before + 5, asked)
        app.aloud.reload()
        val r = app.aloud.ready("tide", ss)!!
        assertEquals((0..5).toSet(), r.parts)
        assertEquals(VoiceScript.Tone.SOFT, r.line(2)!!.tone)
        assertEquals(VoiceScript.Pace.SLOW, r.line(2)!!.pace)
        assertNull("read plainly", r.line(0))
        assertEquals(Said.senses("lead")!!.first().sound, r.here[1]!![5])
        assertEquals(false, app.aloud.waiting())
        // Another text under the same name doesn't get these.
        assertNull(app.aloud.ready("tide", ss.drop(1)))
        app.reads.delete("tide")
        assertEquals(false, File(app.filesDir, "reads/tide" + Aloud.ENDING).exists())
    }

    @Test fun aPieceNotStarted_getsItsOpening() = runBlocking {
        fresh(tide(heard = false).let { it.copy(blocks = it.blocks + it.blocks + it.blocks) })
        assertEquals(false, app.aloud.work(Int.MAX_VALUE, { false }) { s, u, _ -> answer(s, u) })
        assertEquals((0 until Aloud.OPENING).toSet(), app.aloud.ready("tide", Sentences.of(app.reads.get("tide")!!.blocks).first)!!.parts)
        assertEquals(false, app.aloud.waiting())
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")

    private fun words(name: String, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        app.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", false).commit()
        run({ c ->
            seed(c, link = false); c.reads.save(tide(position = 1))
            val voice = c.models.byId("phonon-31m")!!; val notes = c.models.byId("gemma4-e2b")!!
            listOf(voice, notes).forEach { m -> m.allFiles.map { File(c.models.dir(m), it) }.forEach { it.parentFile?.mkdirs(); it.writeText("test") } }
            c.models.rescan()
            runBlocking { Said.load(c); c.aloud.work(3, { false }) { s, u, _ -> answer(s, u) } }
        }) {
            vm.navigate(Screen.Focus("tide"))
            until("the piece") { has("voice-chip") && vm.core.listener.state.value.sentences.isNotEmpty() }
            until("the voice to give up") { vm.core.listener.state.value.error != null }
            vm.core.listener.clearError()
            compose.onNodeWithContentDescription("More options").performClick()
            until("the menu") { has("menu-tones") && has("menu-word") }
            whole("aloud-$name-menu")
            tag("menu-word").performClick()
            until("the sheet") { has("word-sound") }
            tag("word-sound").performTextReplacement("Thuh")
            compose.mainClock.advanceTimeBy(500)
            whole("aloud-$name-word")
            tag("word-save").performClick()
            until("the choice") { vm.core.reads.get("tide")!!.said == mapOf("the" to "thuh") }
            until("the sheet gone") { !has("word-sheet") }
            // A word with two sounds is a choice, for that place.
            tag("para-current").performTouchInput { longClick(percentOffset(0.72f, 0.2f)) }
            until("the word's card") { has("word-card") }
            whole("aloud-$name-meaning")
            tag("word-said").performClick()
            until("a sheet") { has("word-sheet") }
            vm.core.listener.clearError()
            compose.mainClock.advanceTimeBy(500)
            whole("aloud-$name-pressed")
        }
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = words("folded-dark")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = words("folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedBigText() = words("folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-night") fun openDark() = words("open-dark")
}
