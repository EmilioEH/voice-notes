package com.emilioeh.voicenotes.data

/**
 * Guesses speakers' names from what's said in the transcript, for the user to confirm with a tap.
 * "My name is Maria" or "this is Maria" names the person talking; "Thanks, Anthony" or
 * "Hi Anthony" names the person they're talking to. Nothing is named until the user says yes.
 */
object NameHints {

    /** [byVoice]: the guess comes from a remembered voice, not from words, and [quote] is empty. */
    data class Hint(val speaker: Int, val name: String, val quote: String, val byVoice: Boolean = false)

    private const val NAME = "([A-Z][a-z]+(?:[-'][A-Z][a-z]+)?)"

    /** The person talking says who they are. */
    private val self = listOf(
        Regex("""\bmy name is $NAME\b""", RegexOption.IGNORE_CASE) to 3,
        Regex("""\bmy name's $NAME\b""", RegexOption.IGNORE_CASE) to 3,
        Regex("""\b(?:I'm|I am) $NAME\b(?! (?:going|gonna|not|just|so|sure|glad|happy|sorry|here|good|fine|okay|calling|looking|trying|still))""") to 2,
        Regex("""^(?:hi|hey|hello|yeah|yes|so|okay|ok|well)?[,.]?\s*(?:this is|it's|it is) $NAME\b""", RegexOption.IGNORE_CASE) to 2,
        Regex("""^(?:hi|hey|hello)?[,.]?\s*$NAME here\b""", RegexOption.IGNORE_CASE) to 2,
    )

    /** The person talking names the person they're talking to. */
    private val greeting = Regex(
        """\b(?:hi|hey|hello|thanks|thank you|good morning|good afternoon|good evening|bye|goodbye|see you),? $NAME\b""",
        RegexOption.IGNORE_CASE,
    )
    private val askedBy = Regex(""",\s*$NAME\s*\?\s*$""")

    private val notNames = setOf(
        "i", "you", "we", "they", "he", "she", "it", "there", "here", "that", "this", "what", "so", "yes", "yeah", "no",
        "okay", "ok", "everyone", "everybody", "guys", "all", "again", "so", "much", "very", "for", "man", "dude", "sir",
        "madam", "maam", "ma'am", "buddy", "folks", "team", "god", "lord", "good", "great", "sure", "right", "well", "just",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "today", "tomorrow", "tonight",
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november",
        "december", "morning", "afternoon", "evening", "bye", "hello", "hi", "hey", "thanks", "thank", "please", "sorry",
        "speaker", "not", "the", "a", "an", "and", "but", "or", "anyway", "calling", "back", "one", "two", "both",
        "english", "spanish", "google", "gemini", "claude", "siri", "alexa",
    )

    private fun ok(name: String) = name.length >= 2 && name.lowercase() !in notNames && name[0].isUpperCase()

    /**
     * Suggestions for the speakers that have no name yet. Each speaker gets at most one name and
     * each name goes to one speaker, the best supported; names already used, and ones the user
     * turned down (as "speaker:lowercase name"), aren't suggested.
     */
    fun suggest(segments: List<Segment>, named: Map<Int, String>, dismissed: Set<String> = emptySet()): List<Hint> {
        val turns = segments.filter { it.speaker >= 0 && it.text.isNotBlank() }
        if (turns.isEmpty()) return emptyList()
        val score = HashMap<Pair<Int, String>, Int>()
        val quote = HashMap<Pair<Int, String>, String>()
        fun add(speaker: Int, name: String, weight: Int, text: String) {
            if (speaker < 0 || !ok(name)) return
            val key = speaker to name.replaceFirstChar { it.uppercase() }
            score[key] = (score[key] ?: 0) + weight
            quote.putIfAbsent(key, text.trim())
        }
        for ((i, s) in turns.withIndex()) {
            val text = s.text.trim()
            for ((re, w) in self) re.findAll(text).forEach { add(s.speaker, it.groupValues[1], w, text) }
            // Greeting someone names the last other person who spoke, or the next one.
            greeting.findAll(text).forEach { m ->
                val other = turns.subList(0, i).lastOrNull { it.speaker != s.speaker }?.speaker
                    ?: turns.drop(i + 1).firstOrNull { it.speaker != s.speaker }?.speaker
                if (other != null) add(other, m.groupValues[1], 1, text)
            }
            askedBy.find(text)?.let { m ->
                turns.drop(i + 1).firstOrNull { it.speaker != s.speaker }?.let { add(it.speaker, m.groupValues[1], 1, text) }
            }
        }
        val taken = named.values.map { it.trim().lowercase() }.toMutableSet()
        val done = named.keys.toMutableSet()
        val out = ArrayList<Hint>()
        for ((key, _) in score.entries.sortedByDescending { it.value }) {
            val (speaker, name) = key
            if (speaker in done || name.lowercase() in taken) continue
            if ("$speaker:${name.lowercase()}" in dismissed) continue
            out += Hint(speaker, name, quote[key].orEmpty())
            done += speaker
            taken += name.lowercase()
        }
        return out.sortedBy { it.speaker }
    }
}
