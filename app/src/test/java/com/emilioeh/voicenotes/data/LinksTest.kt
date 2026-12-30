package com.emilioeh.voicenotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/** Connections without any model: key points, tags and matching, all on made-up text. */
class LinksTest {

    @Test fun keepsOnlyPointsWhoseQuoteIsInThePassage() {
        val passage = "Bridges are tested with loads far beyond what they will carry. " +
            "Engineers call the extra room a safety margin, and it is never spent on purpose."
        val reply = """
            1. Bridges are built to hold far more than they will ever carry. | tested with loads far beyond what they will carry
            2. Margins are never used up on purpose. | the extra room a safety margin, and it is never spent
            3. Steel is the best material for bridges. | steel always wins
            idea | exact quote
        """.trimIndent()
        val points = Links.parsePoints(reply, passage, 3)
        assertEquals(2, points.size)
        assertEquals("Bridges are built to hold far more than they will ever carry.", points[0].first)
        assertTrue(points.none { it.first.contains("Steel") })
    }

    @Test fun quoteCheckIgnoresCaseAndPunctuation() {
        val passage = "The plan was simple: water the seedlings every morning, before the sun gets high."
        val points = Links.parsePoints("Water early in the day. | \"Water the seedlings every morning before the sun\"", passage, 3)
        assertEquals(1, points.size)
    }

    @Test fun readsTagLines() {
        val reply = """
            1 | concrete: toddler bedtime; evening routine | abstract: small habits add up; consistency builds trust; routines lower friction
            2. concrete: bridge design | abstract: room for error, plan for the worst
            **3** | concrete: sales calls | abstract:
        """.trimIndent()
        val tags = Links.parseTags(reply, 3)
        assertEquals(listOf("toddler bedtime", "evening routine"), tags[0].concrete)
        assertEquals(3, tags[0].abstract.size)
        assertEquals(listOf("room for error", "plan for the worst"), tags[1].abstract)
        assertTrue(tags[2].isEmpty)
    }

    @Test fun cutsAReadingIntoParts() {
        val para = (1..120).joinToString(" ") { "word$it" }
        val blocks = listOf("Chapter one" to true) + List(30) { para to false }
        val parts = Links.sections(blocks, words = 1200, max = 8)
        assertTrue(parts.size in 2..3)
        assertEquals(0, parts[0].firstBlock)
        val many = Links.sections(List(200) { para to false }, words = 1200, max = 8)
        assertEquals(8, many.size)
    }

    @Test fun findsTheParagraphOfAQuote() {
        val blocks = listOf("First paragraph about soil.", "Second one: roots follow the water.", "Third.")
        assertEquals(1, Links.blockOf("roots follow the water", blocks, 0))
        assertEquals(2, Links.blockOf("not here at all", blocks, 2))
    }

    // ------------------------------------------------------------------ matching

    /** Made-up meaning vectors: tags that mean the same thing share a direction. */
    private val space = mapOf(
        "small habits add up" to v(1f, 0f, 0f, 0f, 0f),
        "tiny steps compound" to v(0.95f, 0.1f, 0f, 0f, 0f),
        "consistency over intensity" to v(0.85f, 0.2f, 0f, 0f, 0.1f),
        "room for error" to v(0f, 1f, 0f, 0f, 0f),
        "toddler bedtime" to v(0f, 0f, 1f, 0f, 0f),
        "parenting" to v(0f, 0f, 0.95f, 0.1f, 0f),
        "running training" to v(0f, 0f, 0f, 1f, 0f),
        "bridge design" to v(0f, 0f, 0f, 0f, 1f),
    )

    private fun v(vararg x: Float): FloatArray {
        val n = sqrt(x.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(x.size) { x[it] / n }
    }

    private fun tagged(src: String, text: String, concrete: List<String>, abstract: List<String>) =
        Links.Tagged(Links.Point(src, text), Links.Tags(concrete, abstract))

    @Test fun linksTheSameIdeaAcrossDifferentSubjects() {
        val bedtime = tagged("rec:1", "A short bedtime routine every night works better than a long one now and then.", listOf("toddler bedtime"), listOf("small habits add up", "consistency over intensity"))
        val running = tagged("read:2", "Easy runs most days build more fitness than rare hard ones.", listOf("running training"), listOf("tiny steps compound"))
        val bridge = tagged("read:3", "Bridges are built to carry far more than they need to.", listOf("bridge design"), listOf("room for error"))
        val links = Links.match(listOf(bedtime, running, bridge), { space[it] }, { null })
        assertEquals(1, links.size)
        val l = links[0]
        assertEquals(setOf("rec:1", "read:2"), setOf(l.a.source, l.b.source))
        assertTrue(l.shared.isNotEmpty())
    }

    @Test fun sameSubjectCountsAgainstALink() {
        val a = tagged("rec:1", "A short bedtime routine every night works better than a long one now and then.", listOf("toddler bedtime"), listOf("small habits add up"))
        val b = tagged("rec:2", "Reading one book each night settles her faster than a big weekend outing.", listOf("parenting"), listOf("tiny steps compound"))
        val c = tagged("read:3", "Easy runs most days build more fitness than rare hard ones.", listOf("running training"), listOf("tiny steps compound"))
        val links = Links.match(listOf(a, b, c), { space[it] }, { null })
        // a~c and b~c cross subjects; a~b share the parenting subject, so it scores lowest.
        val ab = links.firstOrNull { setOf(it.a.source, it.b.source) == setOf("rec:1", "rec:2") }
        val crossBest = links.filter { "read:3" in setOf(it.a.source, it.b.source) }.maxOf { it.score }
        assertTrue(ab == null || ab.score < crossBest)
    }

    @Test fun neverLinksWithinOneItemOrOneFolder() {
        val a = tagged("rec:1", "Small daily practice beats cramming.", listOf("piano practice"), listOf("small habits add up"))
        val b = tagged("rec:1", "Ten minutes a day adds up over a year.", listOf("piano practice"), listOf("tiny steps compound"))
        val c = tagged("read:9", "Easy runs most days build more fitness than rare hard ones.", listOf("running training"), listOf("tiny steps compound"))
        val sameItem = Links.match(listOf(a, b), { space[it] }, { null })
        assertTrue(sameItem.isEmpty())
        val sameFolder = Links.match(listOf(a, c), { space[it] }, { "folder-1" })
        assertTrue(sameFolder.isEmpty())
        val otherFolders = Links.match(listOf(a, c), { space[it] }, { if (it == "rec:1") "music" else "sport" })
        assertEquals(1, otherFolders.size)
    }

    @Test fun centringSpreadsCrowdedVectorsApart() {
        // Ten made-up tags that all lean the same way, with two that share a second direction.
        val common = 0.9f
        val vs = (0 until 10).associate { i ->
            val x = FloatArray(12)
            x[0] = common
            x[1 + i] = 0.3f
            if (i == 1) x[1] = 0.3f // tag 1 also leans toward tag 0's own direction
            "tag$i" to v(*x)
        }
        val before = Links.dot(vs["tag0"]!!, vs["tag5"]!!)
        val c = Links.centred(vs)
        val after = Links.dot(c["tag0"]!!, c["tag5"]!!)
        assertTrue("unrelated tags look alike before ($before)", before > 0.8f)
        assertTrue("unrelated tags come apart after ($after)", after < 0.2f)
        assertTrue(Links.dot(c["tag0"]!!, c["tag1"]!!) > after + 0.2f)
        for (x in c.values) assertEquals(1f, Links.dot(x, x), 1e-4f)
        // Too few tags to trust an average: left as they are.
        val few = vs.entries.take(3).associate { it.key to it.value }
        assertTrue(Links.centred(few) === few)
    }

    @Test fun picksTheBestAndSpreadsThemOut() {
        fun link(a: String, b: String, s: Float) = Links.Link(Links.Point(a, "point $a"), Links.Point(b, "point $b"), "t", "t", s)
        val scored = (1..40).map { link("rec:hub", "read:$it", 0.9f - it * 0.01f) } +
            (1..20).map { link("rec:x$it", "read:y$it", 0.5f) }
        val picked = Links.pick(scored)
        assertTrue(picked.size <= Links.MAX_LINKS)
        assertTrue(picked.count { it.a.source == "rec:hub" } <= Links.PER_ITEM)
        assertEquals(0.89f, picked.first().score, 0.0001f)
        // Nothing is shown just to fill the page: no links in, no links out.
        assertTrue(Links.pick(emptyList()).isEmpty())
    }

    @Test fun eachItemShowsUpInAFewLinksAtMost() {
        fun link(a: String, pa: String, b: String, s: Float) = Links.Link(Links.Point(a, pa), Links.Point(b, "point $b"), "t", "t", s)
        // One recording with many points, each pairing with a different reading.
        val busy = (1..10).map { link("rec:busy", "point $it of the busy one", "read:$it", 0.9f - it * 0.01f) }
        val picked = Links.pick(busy)
        assertEquals(Links.PER_ITEM, picked.count { it.a.source == "rec:busy" })
        val sent = Links.toJudge(busy)
        assertEquals(Links.JUDGE_PER_ITEM, sent.size)
    }

    @Test fun dropsVagueTags() {
        for (t in listOf("context shapes meaning", "shared experience", "emotional resonance", "potential danger exists",
            "scale dictates consequence", "relationships define obligations")) assertTrue(t, Links.isVague(t))
        for (t in listOf("small habits add up", "feedback comes too late", "trust is built slowly", "room for error"))
            assertTrue(t, !Links.isVague(t))
        val tags = Links.parseTags("1 | concrete: kite flying; wind | abstract: shared experience; small pulls add up; context shapes meaning", 1)
        assertEquals(listOf("small pulls add up"), tags[0].abstract)
    }

    @Test fun readsWhichRecordingPointsToKeep() {
        val prompt = Links.checkPrompt(listOf("Ship a small beta first." to "Ana: let's ship a small beta on Friday", "The call took place in the office." to "Ben: hi everyone"))
        assertTrue(prompt.contains("1. Ship a small beta first."))
        assertTrue(prompt.contains("Said: \"Ben: hi everyone\""))
        assertEquals(setOf(0), Links.parseKeep("1 | keep\n2 | drop", 2))
        assertEquals(setOf(0, 2), Links.parseKeep("1 | Keep\n2. drop\n**3** | keep\n7 | keep", 3))
        assertTrue(Links.parseKeep("1 | drop\n2 | drop", 2).isEmpty())
        assertTrue(Links.parseKeep("", 3).isEmpty())
    }

    @Test fun readsTheCheckersVerdict() {
        assertEquals(4 to "small steady inputs beat rare big ones", Links.parseJudge("4 | small steady inputs beat rare big ones"))
        assertEquals(2 to "both mention change", Links.parseJudge("Score: 2 - both mention change."))
        assertEquals(5 to "slack keeps systems from breaking", Links.parseJudge("**5** | \"slack keeps systems from breaking\""))
        assertEquals(null, Links.parseJudge("I can't tell."))
        val p = Links.judgePrompt(Links.Point("rec:1", "Idea one here.", "words one"), Links.Point("read:2", "Idea two here.", "words two"))
        assertTrue(p.contains("Idea A: Idea one here.") && p.contains("Backed by: \"words two\""))
    }

    @Test fun saysHowFarTheLastLookGot() {
        assertEquals(
            "Last look: 28 ideas, and none were close enough to pair up.",
            Connections.funnelText(Connections.Funnel(28, 0, 0, 0, 0)),
        )
        assertEquals(
            "Last look: 28 ideas, 9 possible insights. The checker read them: 0 passed, 2 close calls.",
            Connections.funnelText(Connections.Funnel(28, 9, 9, 0, 2)),
        )
        assertEquals(
            "Last look: 60 ideas, 70 possible insights. The checker read the closest 40: 3 passed, 1 close call. 2 answers couldn't be read and will be asked again.",
            Connections.funnelText(Connections.Funnel(60, 70, 40, 3, 1, 2)),
        )
    }

    @Test fun readsTheWritersAnswer() {
        assertEquals(
            Links.Written.Link("small steps beat big plans", "A ships a beta each week. B grows one street at a time."),
            Links.parseWriter("Shared: small steps beat big plans\nWhy: A ships a beta each week.\nB grows one street at a time."),
        )
        assertEquals(
            Links.Written.Link("late signs of an early cause", "Both only showed the problem later."),
            Links.parseWriter("**Shared:** late signs of an early cause\n**Why:** Both only showed the problem later."),
        )
        assertEquals(Links.Written.None, Links.parseWriter("NONE"))
        assertEquals(null, Links.parseWriter("They are both about change."))
    }

    @Test fun showsTheCheckerThePersonsChoices() {
        val a = Links.Point("rec:x", "Idea one.", "said one", -1, -1)
        val b = Links.Point("read:y", "Idea two.", "wrote two", -1, 0)
        val plain = Links.judgePrompt(a, b)
        val taught = Links.judgePrompt(a, b, listOf(Links.Example("small steps win", "one", "two", true), Links.Example("people feel things", "three", "four", false)))
        assertTrue(plain.startsWith("Idea A: "))
        assertTrue(taught.contains("Kept: small steps win (one / two)"))
        assertTrue(taught.contains("Dismissed: people feel things (three / four)"))
        assertTrue(taught.endsWith(plain))
    }
}
