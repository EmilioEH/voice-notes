package com.emilioeh.voicenotes.storage

import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Reading back what the older app saved. Made-up content only. */
class OldCopiesTest {

    private fun rec(title: String) = Recording("x", title, 1_765_000_000_000, 60_000, "audio.wav", "recorded")
    private fun saved(title: String, segs: List<Segment>, names: Map<Int, String> = emptyMap()) = StorageMirror.transcriptText(rec(title), segs, names)

    @Test fun speakers_namesAndTimes() {
        val text = saved(
            "Fence: posts, paint & more",
            listOf(
                Segment(0, 4_000, "Let's look at the fence.", 1), Segment(4_000, 9_000, "It leans.", 1),
                Segment(9_000, 15_000, "Two things: paint, and posts.", 0), Segment(65_000, 70_000, "Then we agree.", 2),
                Segment(3_700_000, 3_705_000, "Bye.", 1),
            ),
            mapOf(1 to "Theo", 2 to "Aunt May"),
        )
        val p = OldCopies.parse(text, 3_710_000)
        assertEquals("Fence: posts, paint & more", p.title)
        assertEquals(listOf("Let's look at the fence. It leans.", "Two things: paint, and posts.", "Then we agree.", "Bye."), p.segments.map { it.text })
        assertEquals(listOf(0L, 9_000L, 65_000L, 3_700_000L), p.segments.map { it.startMs })
        assertEquals(3_710_000L, p.segments.last().endMs)
        // The unnamed speaker keeps its number, and the text made from it again is the same.
        assertEquals("Speaker 1", com.emilioeh.voicenotes.data.Speakers.name(p.segments[1].speaker, p.names))
        assertEquals(setOf("Theo", "Aunt May"), p.names.values.toSet())
        assertEquals(p.segments[0].speaker, p.segments[3].speaker)
        assertEquals(text, saved("Fence: posts, paint & more", p.segments, p.names))
    }

    @Test fun noSpeakers_lineByLine() {
        val text = saved("Seeds", listOf(Segment(0, 3_000, "Reminder: buy seeds."), Segment(3_000, 6_000, "And soil."), Segment(6_000, 8_000, "Done.")))
        val p = OldCopies.parse(text, 8_000)
        assertEquals(listOf("Reminder: buy seeds.", "And soil.", "Done."), p.segments.map { it.text })
        assertTrue(p.segments.all { it.speaker == -1 })
        assertTrue(p.names.isEmpty())
        assertEquals(text, saved("Seeds", p.segments))
    }

    @Test fun oneTurn_knowsANameFromOtherTranscripts() {
        val alone = saved("Shed", listOf(Segment(0, 9_000, "Shelves on the long wall.", 0)), mapOf(0 to "Sam"))
        val words = saved("Shed", listOf(Segment(0, 9_000, "Reminder: shelves.")))
        val both = saved("Call", listOf(Segment(0, 1_000, "Hi.", 0), Segment(1_000, 2_000, "Hello.", 1)), mapOf(0 to "Sam"))
        val known = OldCopies.namesIn(listOf(alone, words, both))
        assertEquals(setOf("Sam"), known)
        assertEquals("Sam", OldCopies.parse(alone, 9_000, known).names[0])
        assertEquals("Reminder: shelves.", OldCopies.parse(words, 9_000, known).segments[0].text)
        assertEquals(0, OldCopies.parse(saved("Shed", listOf(Segment(0, 9_000, "Hm.", 0))), 9_000).segments[0].speaker)
    }

    @Test fun emptyTranscript() {
        assertTrue(OldCopies.parse(saved("Nothing", emptyList()), 1_000).segments.isEmpty())
    }

    @Test fun find_layouts() {
        val root = Files.createTempDirectory("old").toFile()
        fun put(dir: String, n: Int = 100) = File(root, dir).apply { mkdirs() }.let { File(it, "Audio.wav").writeBytes(ByteArray(n)) }
        put("2026-12-01 08.40 Shed ideas"); put("Garden/2026-12-02 09.00 Beds"); put("Vox Motif library/2026-12-03 10.00 Mine")
        File(root, "Transcript runs.csv").writeText("a")
        File(root, "2026-12-04 10.00 No sound").mkdirs()
        val found = OldCopies.find(Place.Plain(root)).sortedBy { it.createdAt }
        assertEquals(listOf("2026-12-01 08.40 Shed ideas" to null, "2026-12-02 09.00 Beds" to "Garden"), found.map { it.dirName to it.folder })
        val keys = found.map { it.key to it.folder }
        // The folder above it works too.
        val up = Files.createTempDirectory("up").toFile()
        root.renameTo(File(up, "Vox"))
        assertEquals(keys, OldCopies.find(Place.Plain(up)).sortedBy { it.createdAt }.map { it.key to it.folder })
        up.deleteRecursively()
    }

    @Test fun stillCopying_byItsOwnHeader() {
        val root = Files.createTempDirectory("part").toFile()
        val dir = File(root, "2026-12-01 08.40 Shed").apply { mkdirs() }
        val f = File(dir, "Audio.wav")
        fun wav(says: Int, has: Int) = f.writeBytes("RIFF".toByteArray() + byteArrayOf(says.toByte(), (says shr 8).toByte(), 0, 0) + ByteArray(has - 8))
        wav(992, 500)
        val c = { OldCopies.find(Place.Plain(root)).single() }
        assertTrue(OldCopies.stillCopying(c()))
        assertFalse("an old file with an odd header still comes in", OldCopies.stillCopying(c(), System.currentTimeMillis() + 3_600_000))
        wav(992, 1000)
        assertFalse(OldCopies.stillCopying(c()))
        root.deleteRecursively()
    }
}
