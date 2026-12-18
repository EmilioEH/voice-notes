package com.emilioeh.voicenotes.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

class KnowledgeTest {
    private fun unit(vararg v: Float): FloatArray { val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); return FloatArray(v.size) { v[it] / n } }

    private fun item(key: String, vararg chunks: Pair<String, FloatArray>) = ItemIndex(
        key, 1L, "m", chunks.map { Chunk(it.first, ChunkPart.TRANSCRIPT, startMs = 0) },
        chunks.flatMap { it.second.toList() }.toFloatArray(), chunks.first().second.size,
    )

    @Test fun savesAndReadsBack() {
        val f = File.createTempFile("idx", ".idx")
        val a = ItemIndex(
            "rec:1", 42L, "arctic", listOf(Chunk("héllo ✓", ChunkPart.NOTES, section = "Overview"), Chunk("b", ChunkPart.TEXT, block = 3, page = 2)),
            floatArrayOf(1f, 0f, 0f, 1f), 2,
        )
        a.write(f)
        val b = ItemIndex.read(f)!!
        assertEquals("rec:1", b.key); assertEquals(42L, b.stamp); assertEquals("arctic", b.model)
        assertEquals(a.chunks, b.chunks)
        assertArrayEquals(a.vectors, b.vectors, 0f)
        f.writeText("broken")
        assertNull(ItemIndex.read(f))
        f.delete()
    }

    @Test fun closestMeaningFirst() {
        val items = listOf(
            item("rec:a", "the beta ships friday" to unit(1f, 0f, 0f), "lunch order" to unit(0f, 1f, 0f)),
            item("rec:b", "budget review" to unit(0f, 0f, 1f)),
        )
        val hits = VectorSearch.search(items, unit(0.9f, 0.1f, 0f), "when does it ship", { null })
        assertEquals("the beta ships friday", hits.first().chunk.text)
        assertTrue(hits.zipWithNext().all { (x, y) -> x.score >= y.score })
    }

    @Test fun thisPieceThenItsFolderThenEverythingElse() {
        val items = listOf(
            item("rec:other", "x" to unit(1f, 0f)),
            item("rec:folder", "y" to unit(0.8f, 0.6f)),
            item("rec:open", "z" to unit(0.6f, 0.8f)),
        )
        val folders = mapOf("rec:folder" to "f1", "rec:open" to "f1")
        val hits = VectorSearch.search(items, unit(1f, 0f), "q", { folders[it] }, Scope("rec:open", setOf("f1")))
        assertEquals(listOf("rec:open", "rec:folder", "rec:other"), hits.map { it.key })
        assertEquals(listOf(Tier.THIS_PIECE, Tier.THIS_FOLDER, Tier.ELSEWHERE), hits.map { it.tier })
        val only = VectorSearch.search(items, unit(1f, 0f), "q", { folders[it] }, Scope(null, setOf("f1"), onlyInScope = true))
        assertEquals(setOf("rec:open", "rec:folder"), only.map { it.key }.toSet())
    }

    @Test fun aWeakMatchInTheFolderDoesntPushAStrongOneDown() {
        val items = listOf(
            item("rec:other", "launch party room" to unit(1f, 0f)),
            item("rec:folder", "dentist call" to unit(0.1f, 1f)),
        )
        val hits = VectorSearch.search(items, unit(1f, 0f), "launch party room", { if (it == "rec:folder") "f1" else null }, Scope(null, setOf("f1")))
        assertEquals(listOf("rec:other", "rec:folder"), hits.map { it.key })
        assertEquals(Tier.THIS_FOLDER, hits[1].tier)
    }

    @Test fun aNameInTheQuestionTipsTheBalance() {
        val items = listOf(item("rec:a", "Marco will send the report" to unit(1f, 1f), "Anthony will send the report" to unit(1f, 1f)))
        val hits = VectorSearch.search(items, unit(1f, 1f), "when did Anthony say he'd send it", { null })
        assertEquals("Anthony will send the report", hits.first().chunk.text)
    }

    @Test fun oneItemCantFillTheList() {
        val many = (1..10).map { "p$it" to unit(1f, it / 100f) }.toTypedArray()
        val hits = VectorSearch.search(listOf(item("rec:a", *many), item("rec:b", "q" to unit(0f, 1f))), unit(1f, 0f), "q", { null })
        assertEquals(VectorSearch.PER_ITEM, hits.count { it.key == "rec:a" })
        assertEquals(1, hits.count { it.key == "rec:b" })
    }

    @Test fun thePieceBeingAskedAboutCanGiveMore() {
        val many = (1..10).map { "p$it" to unit(1f, it / 100f) }.toTypedArray()
        val items = listOf(item("read:book", *many), item("read:other", *many))
        val hits = VectorSearch.search(items, unit(1f, 0f), "q", { "f1" }, Scope("read:book", setOf("f1")), limit = 20, pieceLimit = 8)
        assertEquals(8, hits.count { it.key == "read:book" })
        assertEquals(VectorSearch.PER_ITEM, hits.count { it.key == "read:other" })
    }
}
