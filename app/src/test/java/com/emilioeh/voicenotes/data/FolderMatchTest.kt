package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class FolderMatchTest {

    private fun unit(vararg x: Float): FloatArray {
        val n = sqrt(x.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(x.size) { x[it] / n }
    }

    private fun vecs(vararg rows: FloatArray) = Vectors.of(rows.toList())!!

    @Test fun memberScoreAveragesEachPassagesBestMatch() {
        val c = vecs(unit(1f, 0f, 0f), unit(0f, 1f, 0f))
        val m = vecs(unit(1f, 0f, 0f), unit(0f, 0f, 1f))
        // First passage matches exactly (1), the second matches nothing (0).
        assertEquals(0.5f, FolderMatch.memberScore(c, m), 1e-5f)
    }

    @Test fun picksTheFolderWithTheClosestItem() {
        val sleep = FolderSide("sleep", listOf(vecs(unit(1f, 0.1f, 0f))), null)
        val money = FolderSide("money", listOf(vecs(unit(0f, 1f, 0.1f))), null)
        val c = vecs(unit(1f, 0.05f, 0f), unit(0.9f, 0.2f, 0f))
        val ranked = FolderMatch.rank(c, listOf(money, sleep))
        assertEquals("sleep", ranked.first().first)
        assertEquals("sleep", FolderMatch.pick(ranked)?.first)
    }

    @Test fun nearTieOrWeakFitSuggestsNothing() {
        assertNull(FolderMatch.pick(listOf("a" to 0.80f, "b" to 0.795f)))
        assertNull(FolderMatch.pick(listOf("a" to FolderMatch.CUT - 0.01f, "b" to 0.1f)))
    }

    @Test fun aFolderTheUserSaidNoToIsntSuggested() {
        assertNull(FolderMatch.pick(listOf("a" to 0.9f, "b" to 0.2f), skip = setOf("a")))
    }

    @Test fun emptyFolderIsJudgedByItsName() {
        val travel = FolderSide("travel", emptyList(), unit(0f, 0f, 1f))
        val c = vecs(unit(0f, 0.1f, 1f))
        val score = FolderMatch.folderScore(c, travel)!!
        assertEquals(FolderMatch.nameScore(c, unit(0f, 0f, 1f)) + FolderMatch.NAME_LIFT, score, 1e-5f)
    }

    @Test fun spreadTakesRowsFromAcrossTheItem() {
        val rows = (0 until 10).map { i -> FloatArray(2) { i.toFloat() } }
        val s = Vectors.of(rows)!!.spread(5)
        assertEquals(5, s.rows)
        assertEquals(listOf(0f, 2f, 4f, 6f, 8f), (0 until 5).map { s.v[it * 2] })
    }

    @Test fun withOneFolderTheBarIsHigher() {
        // A lone folder has no runner-up to beat, so a middling fit isn't enough.
        assertNull(FolderMatch.pick(listOf("test" to 0.55f), folders = 1))
        assertEquals("test", FolderMatch.pick(listOf("test" to 0.62f), folders = 1)?.first)
        // Two folders but only one scored (the other is empty with a vague name): same higher bar.
        assertNull(FolderMatch.pick(listOf("a" to 0.55f), folders = 2))
    }

    @Test fun vagueNamesAreKnown() {
        listOf("Test", "tests", "Misc", "New folder", "Folder 2", "stuff", "Other ").forEach { assertTrue(it, FolderMatch.vagueName(it)) }
        listOf("Travel", "Family", "Work meetings", "Sleep").forEach { assertFalse(it, FolderMatch.vagueName(it)) }
    }

    @Test fun emptyFolderWithAWeakNameMatchGetsNothing() {
        val travel = FolderSide("travel", emptyList(), unit(0f, 0f, 1f))
        // Mostly unrelated to the name: below NAME_MIN.
        assertNull(FolderMatch.folderScore(vecs(unit(1f, 0f, 0.1f)), travel))
        // An empty folder with no usable name (a vague one is passed as null) is never scored.
        assertNull(FolderMatch.folderScore(vecs(unit(0f, 0f, 1f)), FolderSide("test", emptyList(), null)))
    }

    @Test fun alikeItemsThatFitNoFolderFormANewFolder() {
        val a = vecs(unit(1f, 0.1f, 0f), unit(1f, 0.2f, 0f))
        val b = vecs(unit(1f, 0.15f, 0f), unit(1f, 0.1f, 0.05f))
        val c = vecs(unit(0f, 0f, 1f), unit(0f, 0.1f, 1f))
        assertEquals(listOf(setOf("a", "b")), FolderMatch.groups(listOf(Triple("a", a, 0f), Triple("b", b, 0f), Triple("c", c, 0f))).map { it.toSet() })
        // When one of them already fits a folder about as well, no new folder.
        assertTrue(FolderMatch.groups(listOf(Triple("a", a, 0.999f), Triple("b", b, 0f))).isEmpty())
        // Nothing alike, nothing offered.
        assertTrue(FolderMatch.groups(listOf(Triple("a", a, 0f), Triple("c", c, 0f))).isEmpty())
    }

    @Test fun modelReplyBecomesAFolderName() {
        assertEquals("Family", FolderNaming.tidy("Folder name: family.", emptyList()))
        assertEquals("Home repairs", FolderNaming.tidy("\"Home repairs\"\nThese are about fixing the house.", emptyList()))
        assertNull(FolderNaming.tidy("Test", emptyList()))
        assertNull(FolderNaming.tidy("Family", listOf("family")))
        assertNull(FolderNaming.tidy("Things we talked about at dinner with the kids", emptyList()))
        assertEquals("Family" to "They are about the kids.", FolderNaming.parse("Name: family\nWhy: they are about the kids", emptyList()))
        assertEquals("Dinosaurs" to null, FolderNaming.parse("Dinosaurs", emptyList()))
    }
}
