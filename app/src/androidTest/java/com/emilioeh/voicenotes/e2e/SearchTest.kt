package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.data.Tier
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The on-device search index (backlog item 1): put the search model on the phone, index a meeting,
 * a phone call and a saved article in two folders, and check that a plain question finds the right
 * passage, that a folder's own items come first, and that the test screen shows the answer.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SearchTest {

    @get:Rule val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        E2e.clearAll()
        runBlocking { app.knowledge.clear() }
        E2e.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun tearDown() {
        runCatching { scenario?.close() }
        E2e.clearAll()
        runCatching { runBlocking { app.knowledge.clear() } }
    }

    private fun seedCall(): Recording {
        val store = app.store
        val rec = store.create("Call with the dentist", "recorded", "wav", createdAt = System.currentTimeMillis() - 3_600_000, titleBy = Recording.TITLE_AI)
        E2e.writeWav(store.audioFile(rec), 20)
        store.save(rec.copy(durationMs = 20_000L))
        store.saveTranscript(
            rec.id,
            listOf(
                Segment(0, 5_000, "Hi, this is Bright Smile Dental calling about your cleaning.", 1),
                Segment(5_000, 10_000, "We moved your appointment to Tuesday at three in the afternoon.", 1),
                Segment(10_000, 15_000, "Okay, Tuesday at three works. How much will it cost?", 0),
                Segment(15_000, 20_000, "It's covered by your insurance, so there's nothing to pay.", 1),
            ),
            model = "seeded",
            language = "en",
        )
        return store.get(rec.id)!!
    }

    private fun seedArticle() = runBlocking {
        app.reads.addText(
            "Sleep and memory\n\n" +
                "During deep sleep the brain replays what happened during the day. This replay moves new memories " +
                "from the hippocampus into long term storage in the cortex, which is why a night of sleep after " +
                "learning something helps you remember it.\n\n" +
                "People who stay up all night before an exam remember less than people who sleep, even when they " +
                "study for the same number of hours. Naps help too, as long as they include some deep sleep.\n\n" +
                "Coffee late in the day cuts down deep sleep, even for people who fall asleep without trouble.",
            "How sleep helps memory",
        )
    }

    @Test fun t01_indexAndSearch_findsTheRightPassage() {
        val meeting = E2e.seedMeeting()
        val call = seedCall()
        val article = seedArticle()
        val health = app.folders.create("Health")
        app.store.save(app.store.get(call.id)!!.copy(folderId = health.id))
        app.reads.save(app.reads.get(article.id)!!.copy(folderId = health.id))

        log("step: install the search model")
        E2e.installModel(app.models.byId(ModelCatalog.SEARCH_ID)!!)
        assertTrue("search model not ready", app.knowledge.modelReady)

        log("step: index everything")
        val started = System.currentTimeMillis()
        runBlocking { app.knowledge.indexPending() }
        app.knowledge.refreshStatus()
        val st = app.knowledge.status.value
        log("indexed ${st.indexed} of ${st.total}, ${st.passages} passages in ${System.currentTimeMillis() - started} ms, error=${st.error}")
        assertEquals("items indexed", 3, st.indexed)
        assertEquals("items found", 3, st.total)

        fun ask(q: String, scope: com.emilioeh.voicenotes.data.Scope = com.emilioeh.voicenotes.data.Scope()) =
            runBlocking { app.knowledge.search(q, scope) }.also { hits ->
                log("query '$q' ->")
                hits.take(4).forEach { log("  ${"%.3f".format(it.hit.score)} ${it.hit.tier} ${it.title}: ${it.hit.chunk.text.take(90)}") }
            }

        val beta = ask("When does the beta ship?")
        assertEquals("beta question goes to the meeting", meeting.id, beta.first().recordingId)
        assertTrue("passage mentions Friday", beta.first().hit.chunk.text.contains("Friday"))

        val dentist = ask("what time is my teeth cleaning")
        assertEquals("cleaning question goes to the call", call.id, dentist.first().recordingId)
        assertTrue("passage mentions Tuesday", dentist.first().hit.chunk.text.contains("Tuesday"))
        assertTrue("passage carries a time", dentist.first().hit.chunk.startMs >= 0)

        val sleep = ask("why should I sleep before a test")
        assertEquals("sleep question goes to the article", article.id, sleep.first().readId)

        // Folder first: from inside Health, a Health item that matches comes first...
        val teeth = ask("teeth cleaning appointment", app.knowledge.scopeFor(null, health.id))
        assertEquals(call.id, teeth.first().recordingId)
        assertEquals(Tier.THIS_FOLDER, teeth.first().hit.tier)
        // ...but Health items that don't match never push a strong answer from elsewhere down.
        val party = ask("launch party room", app.knowledge.scopeFor(null, health.id))
        assertEquals("meeting first even from inside Health", meeting.id, party.first().recordingId)
        assertEquals(Tier.ELSEWHERE, party.first().hit.tier)

        // A changed transcript is picked up again; nothing else is redone.
        app.store.saveTranscript(
            meeting.id,
            listOf(Segment(0, 5_000, "We pushed the beta to Monday because of the login bug.", 0)),
            model = "seeded", language = "en",
        )
        assertEquals("only the changed meeting is waiting", 1, app.knowledge.pending().size)
        runBlocking { app.knowledge.indexPending() }
        val moved = ask("Why was the beta pushed back?")
        assertTrue("new passage found", moved.first().recordingId == meeting.id && moved.first().hit.chunk.text.contains("Monday"))

        log("step: the test screen")
        scenario = ActivityScenario.launch(E2e.openIntent())
        compose.waitUntil(30_000) { seen("More options", byDescription = true) }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.waitUntil(10_000) { tagged("menu-settings") }
        compose.onNodeWithTag("menu-settings").performClick()
        compose.waitUntil(10_000) { tagged("settings-advanced") }
        compose.onNodeWithTag("settings-advanced").performClick()
        compose.waitUntil(10_000) { tagged("menuSearchTest") }
        compose.onNodeWithTag("menuSearchTest").performScrollTo()
        compose.onNodeWithTag("menuSearchTest").performClick()
        compose.waitUntil(10_000) { tagged("searchBox") }
        shot("search-01-screen")
        compose.onNodeWithTag("searchBox").performTextInput("when is the dentist")
        compose.onNodeWithTag("searchGo").performClick()
        compose.waitUntil(60_000) { tagged("searchResult") }
        compose.waitForIdle()
        shot("search-02-results")
        assertTrue(
            "first result is the call",
            compose.onAllNodesWithText("Call with the dentist", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onAllNodesWithTag("searchResult").onFirst().performClick()
        compose.waitUntil(15_000) { !tagged("searchBox") }
        // Opens right at the passage, marked.
        compose.waitUntil(15_000) { tagged("foundPassage") }
        Thread.sleep(1_000); compose.waitForIdle()
        shot("search-03-opened-at-passage")

        // Back returns to the search as it was: same question, same results.
        E2e.device.pressBack()
        compose.waitUntil(15_000) { tagged("searchBox") }
        assertTrue("question kept", seen("when is the dentist"))
        assertTrue("results kept", tagged("searchResult"))
        shot("search-04-back")

        // A saved article opens at its paragraph.
        compose.onNodeWithTag("searchBox").performTextClearance()
        compose.onNodeWithTag("searchBox").performTextInput("sleep before an exam")
        compose.onNodeWithTag("searchGo").performClick()
        compose.waitUntil(60_000) {
            runCatching {
                compose.onAllNodesWithTag("searchResult").onFirst()
                    .assert(androidx.compose.ui.test.hasText("How sleep helps memory", substring = true))
                true
            }.getOrDefault(false)
        }
        compose.onAllNodesWithTag("searchResult").onFirst().performClick()
        compose.waitUntil(15_000) { tagged("foundPassage") }
        shot("search-05-reading-at-passage")
    }

    private fun tagged(tag: String) = runCatching {
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    private fun seen(text: String, byDescription: Boolean = false) = runCatching {
        if (byDescription) {
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
        } else {
            compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }
}
