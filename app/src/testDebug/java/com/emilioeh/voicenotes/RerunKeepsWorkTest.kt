package com.emilioeh.voicenotes

import androidx.test.core.app.ApplicationProvider
import com.emilioeh.voicenotes.data.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Running the speech or speaker models again keeps the user's fixes and speaker names. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RerunKeepsWorkTest {
    private val store get() = ApplicationProvider.getApplicationContext<VoiceNotesApp>().store

    private fun fresh(): String {
        store.recordings.value.forEach { store.delete(it.id) }
        val rec = store.create("Call with the bank", "recorded", "wav")
        store.saveTranscript(
            rec.id,
            listOf(
                Segment(0, 4_000, "Hi, this is Dana from the bank.", 0),
                Segment(4_000, 9_000, "I'm calling about the late fee.", 1),
                Segment(9_000, 14_000, "We can waive it this one time.", 0),
            ),
            model = "first", language = "en",
        )
        return rec.id
    }

    @Test fun retranscribingKeepsFixesAndNames() {
        val id = fresh()
        store.saveSpeakerNames(id, mapOf(0 to "Dana", 1 to "Me"))
        val t = store.transcript(id)!!
        store.editTranscript(id, listOf(t[0], t[1].copy(text = "I'm calling about the $15 late fee."), t[2]))

        // The new run numbers the voices the other way round and words one line differently.
        val kept = store.saveTranscript(
            id,
            listOf(
                Segment(0, 4_100, "Hi, this is Dana from the bank.", 1),
                Segment(4_100, 9_000, "I'm calling about the fifteen late fee.", 0),
                Segment(9_000, 14_000, "We can waive it this one time.", 1),
            ),
            model = "second", language = "en",
        )
        assertTrue(kept.edits)
        assertEquals(2, kept.names)
        val now = store.transcript(id)!!
        assertEquals("I'm calling about the $15 late fee.", now[1].text)
        assertEquals(mapOf(1 to "Dana", 0 to "Me"), store.speakerNames(id))
        assertTrue(store.isEdited(id))

        // Undo goes back to the new run, and the names still fit it.
        store.restoreOriginalTranscript(id)
        assertEquals("I'm calling about the fifteen late fee.", store.transcript(id)!![1].text)
        assertEquals("Dana", store.speakerNames(id)[store.transcript(id)!![0].speaker])
    }

    @Test fun retranscribingWithNoEditsIsPlain() {
        val id = fresh()
        val kept = store.saveTranscript(id, listOf(Segment(0, 14_000, "One line.")), model = "second", language = "en")
        assertFalse(kept.edits)
        assertFalse(store.isEdited(id))
        assertEquals(listOf("One line."), store.transcript(id)!!.map { it.text })
    }

    @Test fun findingSpeakersAgainKeepsNames() {
        val id = fresh()
        store.saveSpeakerNames(id, mapOf(0 to "Dana"))
        // The diarizer calls Dana's voice 5 and the other voice 2.
        val kept = store.saveSpeakers(id, listOf(Triple(0L, 4_000L, 5), Triple(4_000L, 9_000L, 2), Triple(9_000L, 14_000L, 5)))
        assertEquals(1, kept)
        val t = store.transcript(id)!!
        assertEquals("Dana", store.speakerNames(id)[t[0].speaker])
        assertEquals(t[0].speaker, t[2].speaker)
    }
}
