package com.emilioeh.voicenotes.data

/**
 * The fact checker's questions and answer readers (part 3 of connections).
 *
 * 1. Claims: the language model lists short factual claims about the world in a passage (a reading's part, or
 *    a recording's notes), each with the words that state it. Anything about the person or people they know is
 *    left out, and [shareable] drops any claim that still sounds personal, so only general claims go further.
 * 2. Check one, on the phone: does the passage really say the claim? A claim the notes made up gets flagged.
 * 3. Check two, online: the claim alone (never the recording or anything around it) is searched on Wikipedia,
 *    or on Semantic Scholar for claims about studies, and the checker model reads what came back.
 * 4. Two claims from different items that say opposite things become their own kind of link.
 */
object FactCheck {

    enum class Kind { GENERAL, STUDY }

    data class Claim(val text: String, val quote: String, val kind: Kind, val topic: String = "")

    enum class Verdict { SUPPORTED, CONTRADICTED, UNCLEAR }

    // ------------------------------------------------------------------ 1. claims

    const val CLAIMS_SYSTEM =
        "You find factual claims about the world in a passage: things an encyclopedia or a study could confirm or " +
            "refute. You only use what the passage says, and you never include anything personal."

    /** Most claims taken from one part. */
    const val PER_PART = 3

    /** Most of a passage the claims question reads, so it always fits the model's room. */
    const val PASSAGE_CHARS = 6000

    fun claimsPrompt(passage: String, most: Int = PER_PART): String = buildString {
        append("Passage:\n\"\"\"\n").append(passage.trim().take(PASSAGE_CHARS)).append("\n\"\"\"\n\n")
        append("List up to ").append(most).append(" factual claims the passage makes about the world: ")
        append("science, health, history, numbers, how things work, what a study found.\n")
        append("A claim must be true or false about the world in general, not about one character, one person, one ")
        append("place or one event in the passage.\n")
        append("Leave out: anything about the speaker, the writer or people they know; opinions, plans, feelings, ")
        append("advice, and events in someone's life; anything that happens in a story.\n")
        append("Write each claim so it stands alone in plain words, with no names of private people and no ")
        append("\"I\", \"we\", \"you\", \"my\" or \"our\".\n")
        append("After it, give the exact words from the passage that state it, then \"study\" if the claim is about ")
        append("what a study or research found, otherwise \"general\". Last, give the topic: the name of the ")
        append("encyclopedia article that would answer it, in one to four words.\n\n")
        append("Answer one claim per line, in this exact form:\n")
        append("1. claim | \"exact words\" | general | topic\n\n")
        append("If there are no such claims, answer only: NONE")
    }

    private val PERSONAL = Regex(
        """\b(i|i'm|i've|i'd|me|my|mine|myself|we|we're|we've|our|ours|you|you're|your|yours|he|she|him|her|his|hers|mom|dad|wife|husband|son|daughter|boss)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** Words that tie a claim to one day, one visit or one person's money, so it's not a general fact. */
    private val ONE_TIME = Regex(
        """\$|\b(dollars?|bucks|euros?|pounds|paid|cost me|today|tonight|yesterday|tomorrow|this morning|last night|appointment|visit|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val CONTACT = Regex("""@|https?://|www\.|\b\d{3}[-. )]\d{3}[-. ]\d{4}\b""")

    /**
     * Whether a claim may go online: short, general and with nothing personal in it. [privateNames] are names
     * known to belong to people in the item (speakers, people named in the notes).
     */
    fun shareable(claim: String, privateNames: Collection<String> = emptyList()): Boolean {
        val words = claim.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size < 4 || words.size > 30) return false
        if (PERSONAL.containsMatchIn(claim) || CONTACT.containsMatchIn(claim) || ONE_TIME.containsMatchIn(claim)) return false
        val squashed = " " + Links.squash(claim) + " "
        if (privateNames.any { n -> n.isNotBlank() && squashed.contains(" " + Links.squash(n) + " ") }) return false
        return true
    }

    /** Whether a claim's topic may go online: a few general words with nothing personal in them. */
    fun shareableTopic(topic: String, privateNames: Collection<String> = emptyList()): Boolean {
        val words = topic.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 5 || topic.length > 50) return false
        if (PERSONAL.containsMatchIn(topic) || CONTACT.containsMatchIn(topic) || ONE_TIME.containsMatchIn(topic)) return false
        val squashed = " " + Links.squash(topic) + " "
        return privateNames.none { n -> n.isNotBlank() && squashed.contains(" " + Links.squash(n) + " ") }
    }

    private val CLAIM_NUMBER = Regex("""^\d+[.)]\s*""")

    /** The claims in the model's answer whose words really are in [passage] and that may go online. */
    fun parseClaims(reply: String, passage: String, privateNames: Collection<String> = emptyList(), most: Int = PER_PART): List<Claim> {
        if (Regex("""^\s*\**\s*NONE\b""", RegexOption.IGNORE_CASE).containsMatchIn(reply.trim())) return emptyList()
        val hay = Links.squash(passage)
        val out = ArrayList<Claim>()
        for (raw in reply.lines()) {
            val line = raw.trim().removePrefix("-").removePrefix("*").trim().replace(CLAIM_NUMBER, "")
            val parts = line.split('|').map { it.trim() }
            if (parts.size < 2) continue
            val text = parts[0].trim('"', '*', '“', '”').trim()
            val quote = parts[1].trim('"', '*', '“', '”').trim()
            val kind = if (parts.getOrNull(2)?.contains("study", true) == true) Kind.STUDY else Kind.GENERAL
            val topic = parts.getOrNull(3)?.trim('"', '*', '“', '”', '.')?.trim().orEmpty()
                .takeIf { shareableTopic(it, privateNames) }.orEmpty()
            val q = Links.squash(quote)
            if (text.length < 15 || q.length < 8 || !hay.contains(q)) continue
            if (!shareable(text, privateNames)) continue
            if (out.any { Links.squash(it.text) == Links.squash(text) }) continue
            out += Claim(text.trimEnd('.') + ".", quote, kind, topic)
            if (out.size >= most) break
        }
        return out
    }

    // ------------------------------------------------------------------ 2. check one: the passage says it

    const val BACKED_SYSTEM = "You check whether a passage really says each claim made from it. You are strict about meaning."

    fun backedPrompt(claims: List<Claim>, passage: String): String = buildString {
        append("Passage:\n\"\"\"\n").append(passage.trim().take(PASSAGE_CHARS)).append("\n\"\"\"\n\n")
        append("Each numbered claim below was made from the passage. For each, answer yes if the passage says it ")
        append("with the same meaning, and no if the passage doesn't say it, says less, or says something else.\n\n")
        claims.forEachIndexed { i, c -> append(i + 1).append(". ").append(c.text).append('\n') }
        append("\nAnswer one line per claim, in order, in this exact form:\n1 | yes\n2 | no\n")
    }

    private val YES_LINE = Regex("""^\s*\**\s*(\d+)\s*\**\s*[.):|-]*\s*\**\s*(yes|no)\b""", RegexOption.IGNORE_CASE)

    /** The claim numbers (from 0) the passage backs. Anything not clearly backed counts as not backed. */
    fun parseBacked(reply: String, count: Int): Set<Int> {
        val out = HashSet<Int>()
        for (line in reply.lines()) {
            val m = YES_LINE.find(line) ?: continue
            val n = m.groupValues[1].toIntOrNull() ?: continue
            if (n in 1..count && m.groupValues[2].equals("yes", true)) out += n - 1
        }
        return out
    }

    // ------------------------------------------------------------------ the gate before anything goes online

    const val GENERAL_SYSTEM = "You decide which statements are general claims about the world that could be checked."

    fun generalPrompt(claims: List<Claim>): String = buildString {
        append("For each numbered statement, answer yes if it is a general claim about the world, true or false, that an ")
        append("encyclopedia or a study could check: how the body, food, medicines, nature or things work, or ")
        append("what a study found about people in general. ")
        append("Answer no if it is about one particular person, family, visit, purchase, day, place, story or event, ")
        append("or if it is an opinion or advice.\n")
        append("Examples of yes: Vitamin C is needed to make collagen. Some medicines can raise heart rate. Cracking your knuckles causes arthritis. Sound travels ")
        append("faster in water than in air. A study found that walking after meals lowers blood sugar.\n")
        append("Examples of no: The rent went up by fifty dollars. The knee feels better now. The girl found a key ")
        append("under the mat. Most of the group finished the course.\n\n")
        claims.forEachIndexed { i, c -> append(i + 1).append(". ").append(c.text).append('\n') }
        append("\nAnswer one line per statement, in order, in this exact form:\n1 | yes\n2 | no\n")
    }

    // ------------------------------------------------------------------ 3. check two: online

    /** One piece of what a source says, with where it came from. */
    data class Evidence(val title: String, val url: String, val text: String)

    const val VERIFY_SYSTEM =
        "You compare a claim with what reliable sources say. You only use the sources given. When they don't " +
            "clearly settle the claim, you say so."

    fun verifyPrompt(claim: String, evidence: List<Evidence>): String = buildString {
        append("Claim: ").append(claim.trim()).append("\n\n")
        append("What the sources say:\n")
        evidence.forEachIndexed { i, e ->
            append("[").append(i + 1).append("] ").append(e.title.trim()).append(": ")
            append(e.text.replace('\n', ' ').trim().take(900)).append('\n')
        }
        append("\nDo the sources support the claim, contradict it, or not settle it?\n")
        append("supported: a source clearly says the same thing.\n")
        append("contradicted: a source clearly says something that can't be true at the same time as the claim.\n")
        append("unclear: the sources are about something else, or don't say enough.\n")
        append("Only use a source that is about the same thing as the claim, not just one that shares some words.\n\n")
        append("Answer in one line: the verdict, a bar, the number of the source you used (0 if none), a bar, and ")
        append("what that source says, in plain words, at most 25 words. For example:\n")
        append("contradicted | 2 | The wall is too narrow to see from the Moon without a telescope.")
    }

    data class Checked(val verdict: Verdict, val source: Int, val says: String)

    private val VERDICT_LINE = Regex(
        """^\s*\**\s*(supported|contradicted|unclear)\s*\**\s*[|:\-]\s*\[?(\d+)?\]?\s*[|:\-]?\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** The verdict, the source it rests on (from 1, or 0) and what that source says; null when unreadable. */
    fun parseVerify(reply: String, sources: Int): Checked? {
        for (raw in reply.lines()) {
            val m = VERDICT_LINE.find(raw.trim()) ?: continue
            val verdict = when (m.groupValues[1].lowercase()) {
                "supported" -> Verdict.SUPPORTED
                "contradicted" -> Verdict.CONTRADICTED
                else -> Verdict.UNCLEAR
            }
            val src = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..sources } ?: 0
            val says = m.groupValues[3].trim().trim('"', '*').trim()
            // A verdict that names no source settles nothing.
            if (verdict != Verdict.UNCLEAR && src == 0) return Checked(Verdict.UNCLEAR, 0, says)
            return Checked(verdict, src, says)
        }
        return null
    }

    // ------------------------------------------------------------------ 4. claims that disagree

    const val CLASH_SYSTEM = "You decide whether two claims from different places say opposite things about the same fact."

    fun clashPrompt(a: String, b: String): String = buildString {
        append("Claim A: ").append(a.trim()).append('\n')
        append("Claim B: ").append(b.trim()).append("\n\n")
        append("Are A and B about the same fact, and can they not both be true?\n")
        append("Answer in one line: \"clash\" if they can't both be true, \"agree\" if they say the same, or ")
        append("\"different\" if they're about different things. Then a bar and the fact they disagree on, in plain ")
        append("words, at most 12 words. For example:\nclash | how long caffeine stays in the body")
    }

    /** The fact two claims disagree on, or null when they don't clash. */
    fun parseClash(reply: String): String? {
        for (raw in reply.lines()) {
            val m = Regex("""^\s*\**\s*(clash|agree|different)\s*\**\s*(?:[|:\-]\s*(.*))?$""", RegexOption.IGNORE_CASE).find(raw.trim()) ?: continue
            if (!m.groupValues[1].equals("clash", true)) return null
            return m.groupValues[2].trim().trim('"', '*', '.').trim().ifBlank { "the same fact" }
        }
        return null
    }
}
