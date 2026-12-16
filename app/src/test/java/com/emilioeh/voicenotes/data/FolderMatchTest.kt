package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
