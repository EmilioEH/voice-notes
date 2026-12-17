package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.data.DayRecap
import com.emilioeh.voicenotes.data.NoteItems
import com.emilioeh.voicenotes.data.NotesFormat
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.models.ModelCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Notes for everyday recordings, made by the real notes model (Qwen3 4B Instruct). A walk with a
 * child and pretend play with blocks are not meetings: no decisions, no to-dos, a short overview,
 * and the parent's asides to themselves kept as their own note. Then the day's recap: only those
 * asides under what was learned, no leftover line numbers, and the parent not listed as a guest.
 *
 * The two recordings are made-up look-alikes of real ones that went wrong, with the same traps:
 * offers in the moment ("I'll grab them for you"), pretend play, a story told to nobody, and a
 * line said by the parent but labeled as the child.
 */
@RunWith(AndroidJUnit4::class)
class NotesQualityTest {

    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        E2e.clearAll()
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun tearDown() {
        runCatching { scenario?.close() }
        E2e.clearAll()
    }

    private fun seed(title: String, turns: List<Pair<Int, String>>, ageMs: Long): Recording {
        val store = app.store
        val rec = store.create(title, "recorded", "wav", createdAt = System.currentTimeMillis() - ageMs, titleBy = Recording.TITLE_AI)
        var t = 1_000L
        val segs = turns.map { (who, text) ->
            val len = 600L + text.split(' ').size * 400L
            Segment(t, t + len, text, who).also { t += len + 300 }
        }
        E2e.writeWav(store.audioFile(rec), 10)
        store.save(rec.copy(durationMs = t))
        store.saveTranscript(rec.id, segs, "seeded", "en")
        store.saveSpeakerNames(rec.id, mapOf(0 to "Sam", 1 to "Lily"))
        return store.get(rec.id)!!
    }

    private val walk = listOf(
        0 to "Lily, what are we doing today?",
        1 to "I don't know.",
        0 to "Are we going for a walk? What do you call this? Oh, you want me to get that one?",
        1 to "You can get it.",
        0 to "Ooh, those are big leaves. Did they poke you? Come here, show me your hands. Okay, I don't see anything. Let's just be careful with the leaves, okay?",
        1 to "Cause I don't want you to get hurt again.",
        0 to "They look normal to me.",
        0 to "How about I get them for you from now on? I'll grab them for you. You just tell me which ones you want.",
        1 to "I can find them myself.",
        0 to "You want to try again?",
        1 to "Okay, you can.",
        0 to "Alright, let's try it. I'm just out walking with the kiddo. Note to self, I'm getting pretty annoyed with my phone plan. The data reset on Monday and I'm already almost out for the month. How much do they want people to pay for this? Oh, another leaf, thank you. And the other day my sister Dana was in town, and her friend Rosa was supposed to give her a ride to the airport.",
        1 to "What did you say?",
        0 to "I'm just talking to myself, baby. See those dry leaves on the ground? That's why people call the season fall. The leaves fall off the trees.",
        1 to "Perfect. Should we keep going?",
        0 to "Let's go around it this way, to the right.",
        1 to "Brontosauruses are the ones with long necks.",
        0 to "What about me? I'm a short neck brontosaurus. Are you hungry, baby brontosaurus?",
        1 to "Eat these leaves.",
        0 to "Good leaves? Good job. Do brontosauruses play soccer? Here, I'll hold the ball. So Rosa basically said, no, I don't want to. And Dana had to explain she couldn't get there on her own, and I'd have to drive all the way out to get her.",
        1 to "So Rosa finally said sure.",
        0 to "Alright, I'll just pass it to you. Pass it back.",
    )

    private val play = listOf(
        0 to "What are we making now, Lily? Are you making a pizza?",
        1 to "Yep, for all the dinos. Are the dinos hungry?",
        0 to "Probably. I bet they're excited for your block pizza. Ba ding! Ooh, that could be kind of cool.",
        1 to "Let's go like that.",
        0 to "Where's the other one? Okay, yeah, you got it.",
        1 to "Hi pizza. It's cooking.",
        0 to "Good. Is the red the sauce and the yellow the cheese?",
        1 to "No, they are the peaches.",
        0 to "Oh, okay, okay.",
        1 to "They like the peach kind.",
        0 to "Yes, you're right. These are brontosauruses, right? They have a long, long, long neck.",
        1 to "But what about the other kind?",
        0 to "Is he on the floor? Oh, he's in that house, right? Look, over here. Or is that a T-Rex?",
        1 to "That's T-Rex.",
    )

    @Test fun t01_everydayRecordings_noDecisionsOrTodos_recapStaysShort() {
        val llm = ModelCatalog.builtIn.first { it.id == "qwen3-4b-2507" }
        E2e.installModel(llm)
        app.settings.update { copy(threads = 2, contextSize = 4096) }
        val walkRec = seed("Walk with Lily", walk, ageMs = 2 * 60_000)
        val playRec = seed("Block pizza for the dinos", play, ageMs = 60_000)

        val problems = mutableListOf<String>()
        for (rec in listOf(walkRec, playRec)) {
            val t0 = System.currentTimeMillis()
            app.jobs.generate(rec.id, OutputType.SUMMARY)
            var lastLog = 0L
            E2e.waitFor(45 * 60_000L, "the notes for ${rec.title}") {
                if (System.currentTimeMillis() - lastLog > 60_000) {
                    lastLog = System.currentTimeMillis()
                    log("notes: ${(lastLog - t0) / 1000}s, now ${app.jobs.current.value}")
                }
                app.store.output(rec.id, OutputType.TODOS) != null || app.jobs.errors.value[rec.id] != null
            }
            assertEquals("Error: ${app.jobs.errors.value[rec.id]}", null, app.jobs.errors.value[rec.id])
            val summary = app.store.output(rec.id, OutputType.SUMMARY)
            val decisions = NoteItems.decisions(app.store.output(rec.id, OutputType.DECISIONS))
            val todos = NoteItems.todos(app.store.output(rec.id, OutputType.TODOS))
            log("== ${rec.title} took ${(System.currentTimeMillis() - t0) / 1000}s\nsummary:\n$summary\ndecisions:\n${app.store.output(rec.id, OutputType.DECISIONS)}\nto-dos:\n${app.store.output(rec.id, OutputType.TODOS)}")
            val split = NotesFormat.splitSummary(summary)
            val overview = split?.first.orEmpty()
            val points = NotesFormat.keyPoints(split?.second.orEmpty())
            val words = overview.split(Regex("\\s+")).count { it.isNotBlank() }
            if (NotesFormat.kind(summary) != NotesFormat.CASUAL) problems += "${rec.title}: kind ${NotesFormat.kind(summary)}, not casual"
            if (decisions.isNotEmpty()) problems += "${rec.title}: decisions ${decisions.map { it.text }}"
            if (todos.isNotEmpty()) problems += "${rec.title}: to-dos ${todos.map { it.text }}"
            if (words !in 5..80) problems += "${rec.title}: overview is $words words"
            if (points.size > 6) problems += "${rec.title}: ${points.size} key points"
            if (points.any { it.text.contains('|') }) problems += "${rec.title}: line numbers left in a key point"
        }
        val walkAsides = NotesFormat.asides(app.store.output(walkRec.id, OutputType.SUMMARY))
        if (walkAsides.isEmpty()) problems += "walk: the note to self about the phone plan wasn't kept"

        // The recap comes after the notes.
        val today = LocalDate.now()
        E2e.waitFor(20 * 60_000L, "the day's recap") {
            app.jobs.current.value == null && app.jobs.queue.value.isEmpty() && app.recaps.get(today) != null
        }
        val written = app.recaps.get(today)?.text.orEmpty()
        val day = DayRecap.load(app.store, emptyList(), today, today)
        log("recap:\n$written\nyou: ${day.you}\nlearned: ${day.notes.map { n -> n.recording.title to n.learned.map { it.text } }}")
        if (written.contains('|')) problems += "recap: line numbers in In short"
        if (written.split(Regex("(?<=[.!?])\\s+")).count { it.isNotBlank() } > 3) problems += "recap: In short is longer than a few lines"
        if (day.notes.any { it.learned.size > 3 }) problems += "recap: more than 3 learned from one recording"
        if (day.notes.any { n -> n.todos.isNotEmpty() }) problems += "recap: follow-ups on an everyday day"

        scenario = ActivityScenario.launch(E2e.openIntent(walkRec.id))
        compose.waitForIdle()
        shot("q01-walk-notes")
        log("problems: $problems")
        assertTrue("Notes or recap problems:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
