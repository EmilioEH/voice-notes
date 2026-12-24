package com.emilioeh.voicenotes.data

/**
 * Quick tags for lines that sound like a to-do or a decision, from plain word patterns (no model),
 * so they can show while recording. They're only hints: the notes model still decides what is a
 * real to-do or decision, and these lines get a second look from it.
 */
object LiveTags {
    enum class Tag(val label: String) { TODO("To-do"), DECISION("Decision") }

    private val DECISION = Regex(
        """\b(we (have )?decided|i['’]ve decided|decided to|we agreed|agreed (to|on)|let['’]s go with|""" +
            """we['’]ll go with|we['’]re going with|going with the|the plan is|settled on|final decision|""" +
            """we['’]ll stick with|it['’]s decided)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Someone says they (or we) will do something later. */
    private val PLAN = Regex(
        """\b(i['’]ll|i will|i['’]m going to|we['’]ll|we will|let me|i need to|we need to|you need to|""" +
            """i have to|we have to|i should|remind me|don['’]t forget|remember to|follow up|""" +
            """make sure (to|you|we|i))\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Someone asks another person to do something. */
    private val REQUEST = Regex("""\b(can you|could you|would you mind)\b""", RegexOption.IGNORE_CASE)

    /** Things said in the moment that aren't plans ("I'll be right back", "let me see"). */
    private val NOT_A_PLAN = Regex(
        """\b(i['’]ll be right back|let me (see|think|check that|guess)|i['’]ll tell you what|can you hear me|""" +
            """could you repeat|can you see|(i['’]ll|let me|i will|i['’]m going to) (show|tell) you|""" +
            """i['’]ll (say|admit|be honest)|i (have|need) to say|i['’]d (also )?say|i would say)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The tag for one sentence, or null. A decision wins over a to-do. */
    fun tag(text: String): Tag? = when {
        DECISION.containsMatchIn(text) -> Tag.DECISION
        (PLAN.containsMatchIn(text) || REQUEST.containsMatchIn(text)) && !NOT_A_PLAN.containsMatchIn(text) -> Tag.TODO
        else -> null
    }

    /** True when [text] sounds like someone says they'll do something later (a request to someone else doesn't count). */
    fun soundsLikePlan(text: String): Boolean =
        !DECISION.containsMatchIn(text) && PLAN.containsMatchIn(text) && !NOT_A_PLAN.containsMatchIn(text)

    /** True when [text] sounds like something was decided. */
    fun soundsLikeDecision(text: String): Boolean = tag(text) == Tag.DECISION
}
