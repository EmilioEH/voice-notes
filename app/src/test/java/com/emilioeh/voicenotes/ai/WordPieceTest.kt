package com.emilioeh.voicenotes.ai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class WordPieceTest {
    private val vocab = listOf(
        "[PAD]", "[UNK]", "[CLS]", "[SEP]", "the", "beta", "ships", "on", "friday", ".", ",", "un", "##aff", "##able",
        "cafe", "'", "s", "ana", "?", "launch", "##es",
    )
    private val wp = WordPiece(vocab.withIndex().associate { (i, t) -> t to i })

    @Test fun lowercasesAndSplitsPunctuation() {
        assertEquals(listOf("the", "beta", "ships", "on", "friday", "."), wp.tokens("The BETA ships on Friday."))
    }

    @Test fun wordPiecesAndUnknownWords() {
        assertEquals(listOf("un", "##aff", "##able"), wp.tokens("unaffable"))
        assertEquals(listOf("launch", "##es"), wp.tokens("launches"))
        assertEquals(listOf("[UNK]"), wp.tokens("zebra"))
    }

    @Test fun dropsAccentsAndKeepsApostrophesApart() {
        assertEquals(listOf("cafe"), wp.tokens("Café"))
        assertEquals(listOf("ana", "'", "s"), wp.tokens("Ana's"))
    }

    @Test fun addsMarkersAndCutsToLength() {
        assertArrayEquals(intArrayOf(2, 4, 5, 3), wp.encode("the beta"))
        assertArrayEquals(intArrayOf(2, 4, 3), wp.encode("the beta ships", maxLen = 3))
    }

    @Test fun controlCharactersAndOddSpacesAreIgnored() {
        assertEquals(listOf("the", "beta"), wp.tokens("the\u0000 beta​"))
    }

    /**
     * Against Hugging Face's own tokenizer with the real word list. CI downloads the word list and writes
     * the expected ids (.github/search-vocab.sh); without them this test is skipped.
     */
    @Test fun matchesHuggingFaceOnTheRealVocabulary() {
        val dir = File(System.getProperty("user.dir"), "build/search-vocab")
        val v = File(dir, "vocab.txt")
        val golden = File(dir, "golden.txt")
        assumeTrue("word list not downloaded", v.exists() && golden.exists())
        val real = v.bufferedReader().useLines { WordPiece.load(it) }
        val cases = golden.readLines().filter { it.isNotBlank() }
        assertTrue(cases.size >= 5)
        for (line in cases) {
            val text = String(java.util.Base64.getDecoder().decode(line.substringBefore('\t')), Charsets.UTF_8)
            val ids = line.substringAfter('\t').trim().split(' ').map { it.toInt() }.toIntArray()
            assertArrayEquals("ids for: $text", ids, real.encode(text, 512))
        }
    }
}
