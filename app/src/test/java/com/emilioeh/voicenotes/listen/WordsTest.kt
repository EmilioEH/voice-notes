package com.emilioeh.voicenotes.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The dictionary as it's packed with the app. */
class WordsTest {
    private val words = Words { listOf("src/main/assets/words.bin", "app/src/main/assets/words.bin").map(::File).first { it.exists() }.inputStream() }
    private fun first(w: String, before: String? = null) = words.uses(w, before).firstOrNull()?.let { "${it.word} ${it.kind}" }

    @Test fun findsWordsAsTheyStandOnThePage() {
        assertEquals("reticence noun", first("reticence"))
        assertTrue(words.uses("Reticence").first().senses.first().meaning.startsWith("the trait of being uncommunicative"))
        assertEquals("rope noun", first("ropes", "of"))
        assertEquals("hold verb", first("held", "them"))
        assertEquals("go verb", first("went", "she"))
        assertEquals("child noun", first("children", "the"))
        assertEquals("stop verb", first("stopped", "clock"))
        assertEquals("hope verb", first("hoping", "still"))
        assertEquals("carry verb", first("carries", "she"))
        assertEquals("heavy adjective", first("heavier", "is"))
        assertEquals("cafe noun", first("café", "the")?.replace("é", "e"))
        assertNotNull(first("zymurgy"))
    }

    @Test fun theWordBeforeSaysWhichUseComesFirst() {
        assertEquals("see verb", first("saw", "she"))
        assertEquals("saw noun", first("saw", "the"))
        assertEquals("see verb", first("saw", "Anna"))
        assertEquals("tied adjective", first("tied", "was"))
        assertEquals("left adjective", first("left", "the"))
        assertEquals("leave verb", first("left", "they"))
        assertEquals("reading noun", first("reading", "the"))
    }

    @Test fun namesOnlyWhereTheyAreNames() {
        assertEquals("Reading name", first("Reading", "to"))
        assertEquals("reading noun", first("Reading"))
        assertEquals("London name", first("London"))
        assertTrue(first("No")!!.startsWith("no "))
        assertEquals("I pronoun", first("I", "and"))
        assertEquals("the article", first("The"))
        assertEquals("whom pronoun", first("whom", "by"))
        assertEquals("albeit conjunction", first("albeit"))
    }

    @Test fun shortFormsAndUnknownWords() {
        assertEquals("short for “do not”", words.uses("don’t").single().senses.single().meaning)
        assertEquals("short for “they will”", words.uses("They'll").single().senses.single().meaning)
        assertEquals("short for “will not”", words.uses("won't").single().senses.single().meaning)
        assertTrue(words.uses("Zzyxish").isEmpty())
        assertTrue(words.uses("aaaaaa").isEmpty())
        assertTrue(words.uses("zzzzzz").isEmpty())
    }
}
