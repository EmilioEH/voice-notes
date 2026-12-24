package com.emilioeh.voicenotes.e2e

import android.Manifest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.data.Segment
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.e2e.E2e.shot
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Folder suggestions (backlog item 4): with a Health folder and a Work folder already holding things,
 * a new article about naps on Home gets "Move to Health", one tap moves it, and No is remembered.
 * With only a vaguely named empty folder ("Test"), nothing is sent there; two items about the same
 * camping trip are offered as a new folder with a name instead.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FolderIdeasTest {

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

    // Read ids come from the clock, so leave a moment between them.
    private fun article(title: String, body: String) = runBlocking { app.reads.addText("$title\n\n$body", title) }.also { Thread.sleep(20) }

    @Test fun t01_suggestsTheRightFolder_moveAndNo() {
        val health = app.folders.create("Health")
        val work = app.folders.create("Work")

        val meeting = E2e.seedMeeting()
        app.store.save(app.store.get(meeting.id)!!.copy(folderId = work.id))

        val call = app.store.create("Call with the dentist", "recorded", "wav", createdAt = System.currentTimeMillis() - 3_600_000)
        E2e.writeWav(app.store.audioFile(call), 10)
        app.store.save(call.copy(durationMs = 10_000L, folderId = health.id))
        app.store.saveTranscript(
            call.id,
            listOf(
                Segment(0, 5_000, "Your cleaning is moved to Tuesday. The dentist wants to check the sore tooth and your gums.", 1),
                Segment(5_000, 10_000, "Keep flossing every night and come in sooner if the pain in your jaw gets worse.", 1),
            ),
            model = "seeded", language = "en",
        )
        val sleep = article(
            "How sleep helps memory",
            "During deep sleep the brain replays what happened during the day and moves new memories into long " +
                "term storage. People who stay up all night before an exam remember less than people who sleep. " +
                "Coffee late in the day cuts down deep sleep, even for people who fall asleep without trouble.",
        )
        app.reads.save(app.reads.get(sleep.id)!!.copy(folderId = health.id))

        // New, not in a folder yet.
        val naps = article(
            "Why short naps help",
            "A nap of twenty minutes leaves you more alert without the grogginess of deep sleep. Longer naps reach " +
                "deep sleep, which helps memory but can make it harder to fall asleep at night. Doctors suggest " +
                "napping before three in the afternoon and keeping a regular bedtime.",
        )
        val tips = article(
            "Sleeping through the night",
            "Waking up at three in the morning is common. Keep the bedroom dark and cool, skip screens in bed, " +
                "and avoid alcohol before bed because it breaks up sleep in the second half of the night.",
        )
        val guitar = article(
            "Tuning a guitar by ear",
            "Start with the low E string. Press the fifth fret and match the open A string to it. Repeat on each " +
                "string, except the G string, where you press the fourth fret to tune the B string.",
        )

        log("step: install the search model")
        E2e.installModel(app.models.byId(ModelCatalog.SEARCH_ID)!!)
        assertTrue("search model not ready", app.knowledge.modelReady)

        log("step: work out folder ideas (nothing indexed yet, so new items are sampled)")
        val started = System.currentTimeMillis()
        runBlocking { app.folderIdeas.refresh() }
        log("ideas in ${System.currentTimeMillis() - started} ms: ${app.folderIdeas.ideas.value}")
        fun idea(key: String) = app.folderIdeas.ideaFor(key)
        assertEquals("naps goes to Health", health.id, idea("read:${naps.id}")?.folderId)
        assertEquals("night waking goes to Health", health.id, idea("read:${tips.id}")?.folderId)
        log("guitar idea (expect none): ${idea("read:${guitar.id}")}")
        assertTrue("Health is a best fit for naps", health.id in app.folderIdeas.bestFits("read:${naps.id}"))

        log("step: the Library shows the suggestions")
        scenario = ActivityScenario.launch(E2e.openIntent())
        openLibrary()
        // The rows sit below the folders, so scroll down to them.
        runCatching {
            compose.waitUntil(30_000) {
                runCatching { compose.onNodeWithTag("library-list").performScrollToNode(hasTestTag("idea-move")); true }.getOrDefault(false)
            }
        }.onFailure { shot("folder-ideas-00-no-pill"); throw it }
        compose.waitForIdle()
        shot("folder-ideas-01-home")
        assertTrue("pill names the folder", seen("Move to Health"))

        // Move the first suggested item with its pill.
        // The bar can cover the pill at the bottom of the screen, so press it
        // through its click action rather than a tap at its spot.
        compose.onAllNodesWithTag("idea-move", useUnmergedTree = true).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        E2e.waitFor(10_000, "an item moved into Health") {
            app.reads.get(naps.id)?.folderId == health.id || app.reads.get(tips.id)?.folderId == health.id
        }
        compose.waitUntil(5_000) { seen("Undo") }
        shot("folder-ideas-02-moved")

        // Say No to the other one: the idea goes and doesn't come back.
        val left = listOf(naps, tips).first { app.reads.get(it.id)?.folderId == null }
        compose.waitUntil(10_000) { idea("read:${left.id}") != null }
        compose.onNodeWithTag("library-list").performScrollToNode(hasTestTag("idea-no"))
        compose.onAllNodesWithTag("idea-no", useUnmergedTree = true).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000) { idea("read:${left.id}") == null }
        runBlocking { app.folderIdeas.refresh() }
        assertNull("No is remembered", idea("read:${left.id}"))
        assertNull("still in no folder", app.reads.get(left.id)?.folderId)
        shot("folder-ideas-03-said-no")

        // The idea for a moved item is gone; the folder it moved to is kept.
        val moved = listOf(naps, tips).first { it.id != left.id }
        assertNotNull(app.reads.get(moved.id)?.folderId)
        assertNull(idea("read:${moved.id}"))
    }

    @Test fun t02_vagueFolderGetsNothing_alikeItemsGetANewFolder() {
        val test = app.folders.create("Test")
        val fire = article(
            "Camping night by the fire",
            "We set up the tent by the lake and built a campfire. The kids roasted marshmallows for s'mores and " +
                "one caught fire and fell in the coals. We watched the sparks and embers float up and counted shooting " +
                "stars until the fire burned down, then everyone climbed into sleeping bags.",
        )
        val morning = article(
            "Camping trip, the next morning",
            "In the morning at the campsite we cooked pancakes on the camp stove and the kids collected sticks for the " +
                "fire. Everyone talked about the s'mores that caught fire and the shooting stars from the night before. " +
                "We packed up the tent and sleeping bags and drove home from the lake.",
        )
        val guitar = article(
            "Tuning a guitar by ear",
            "Start with the low E string. Press the fifth fret and match the open A string to it. Repeat on each " +
                "string, except the G string, where you press the fourth fret to tune the B string.",
        )

        log("step: install the search model")
        E2e.installModel(app.models.byId(ModelCatalog.SEARCH_ID)!!)
        assertTrue("search model not ready", app.knowledge.modelReady)

        runBlocking {
            val src = app.knowledge.sources().associateBy { it.key }
            val v = listOf(fire, morning, guitar).associate { it.title to app.knowledge.vectorsOf(src["read:${it.id}"]!!)!!.spread(8) }
            log("alike: camping pair ${com.emilioeh.voicenotes.data.FolderMatch.pairScore(v[fire.title]!!, v[morning.title]!!)}, " +
                "camping and guitar ${com.emilioeh.voicenotes.data.FolderMatch.pairScore(v[fire.title]!!, v[guitar.title]!!)}")
            app.folderIdeas.refresh()
        }
        log("ideas: ${app.folderIdeas.ideas.value}; new folders: ${app.folderIdeas.newFolders.value}")
        listOf(fire, morning, guitar).forEach { assertNull("nothing goes to Test: ${it.title}", app.folderIdeas.ideaFor("read:${it.id}")) }
        val idea = app.folderIdeas.newFolders.value.firstOrNull()
        assertNotNull("a new folder is offered", idea)
        assertEquals("the two camping items", setOf("read:${fire.id}", "read:${morning.id}"), idea!!.keys.toSet())
        assertNotNull("the new folder has a name", idea.name)

        log("step: the Library shows a dot on New folder, not a card")
        scenario = ActivityScenario.launch(E2e.openIntent())
        openLibrary()
        runCatching { compose.waitUntil(30_000) { tagged("idea-dot") } }.onFailure { shot("folder-ideas-10-no-dot"); throw it }
        compose.waitForIdle()
        shot("folder-ideas-10-home-dot")
        assertTrue("no card in the feed", !tagged("new-folder-card"))

        log("step: the item's menu has a dot and opens the same idea")
        compose.onNodeWithTag("library-list").performScrollToNode(hasText(fire.title))
        // Press the row itself: after scrolling it can sit under the bar.
        compose.onAllNodes(hasTestTag("read-row") and hasText(fire.title, substring = true)).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(20_000) { tagged("overflow") && tagged("idea-dot") }
        shot("folder-ideas-11-item-menu-dot")
        compose.onNodeWithTag("overflow").performClick()
        compose.waitUntil(10_000) { tagged("menu-folder-idea") }
        compose.onNodeWithTag("menu-folder-idea").performClick()
        compose.waitUntil(10_000) { tagged("new-folder-sheet") }
        compose.waitUntil(10_000) { count("idea-excerpt") == 2 }
        compose.waitForIdle()
        shot("folder-ideas-12-item-sheet")
        assertEquals("one checkbox per item", 2, count("idea-item-check"))
        assertTrue("no empty folder button on the item's sheet", !tagged("empty-folder"))
        E2e.device.pressBack()
        compose.waitUntil(10_000) { !tagged("new-folder-sheet") }
        E2e.device.pressBack()
        compose.waitUntil(20_000) { tagged("library-list") }

        log("step: New folder opens the ideas; untick one item and make the folder")
        compose.onNodeWithTag("library-list").performScrollToNode(hasTestTag("new-folder"))
        compose.onAllNodesWithTag("new-folder", useUnmergedTree = true).onFirst().performClick()
        compose.waitUntil(10_000) { tagged("new-folder-sheet") }
        compose.waitUntil(10_000) { count("idea-excerpt") == 2 }
        compose.waitForIdle()
        shot("folder-ideas-13-home-sheet")
        assertTrue("the sheet still lets you make an empty folder", tagged("empty-folder"))
        assertTrue("the sheet names the folder", seen(idea.name!!))
        val morningIndex = idea.keys.indexOf("read:${morning.id}")
        compose.onAllNodesWithTag("idea-item-check", useUnmergedTree = true)[morningIndex].performClick()
        compose.waitUntil(5_000) { seen("Make folder with 1") }
        shot("folder-ideas-14-one-unticked")
        compose.onNodeWithTag("new-folder-make", useUnmergedTree = true).performClick()
        E2e.waitFor(10_000, "the new folder made with the ticked item only") {
            val made = app.folders.folders.value.firstOrNull { it.name == idea.name }
            made != null && app.reads.get(fire.id)?.folderId == made.id
        }
        compose.waitUntil(5_000) { seen("Undo") }
        shot("folder-ideas-15-made")
        assertNull("the unticked item stays in no folder", app.reads.get(morning.id)?.folderId)
        assertNull("guitar stays in no folder", app.reads.get(guitar.id)?.folderId)
        assertTrue("Test is still there", app.folders.get(test.id) != null)
    }

    private fun openLibrary() {
        compose.waitUntil(30_000) { tagged("tab-library") }
        compose.onNodeWithTag("tab-library").performClick()
        compose.waitUntil(30_000) { tagged("library-list") }
    }

    private fun count(tag: String) = runCatching {
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size
    }.getOrDefault(0)

    private fun tagged(tag: String) = runCatching {
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }

    private fun seen(text: String) = runCatching {
        compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false).also { if (!it) E2e.dismissSystemNotResponding() }
}
