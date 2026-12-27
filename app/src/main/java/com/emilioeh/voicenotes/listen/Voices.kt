package com.emilioeh.voicenotes.listen

import com.emilioeh.voicenotes.listen.Voices.Group.MEN
import com.emilioeh.voicenotes.listen.Voices.Group.WOMEN
import java.io.File

/**
 * Everyone who can read aloud: Phonon's English voices. Accent and age are their maker's words. Pitch,
 * liveliness and pace come from having each of them read the same 106 words and measuring the sound
 * (voice-bench branch), so "lower" or "quick" is next to the other women, or the other men.
 */
object Voices {
    enum class Group(val label: String) { WOMEN("Women"), MEN("Men"), CHARACTERS("Characters"), ADDED("Added by you") }
    enum class Pitch(val word: String) { LOWER("lower voice"), MIDDLE("middle voice"), HIGHER("higher voice") }
    enum class Pace(val word: String) { SLOW(" and slow"), STEADY(""), QUICK(" and quick") }

    /**
     * [line] says what to expect, always in the same order: accent, age, pitch, feel. The pace is only
     * named when it stands out. [gain] brings every
     * voice to about the same loudness, and [hello] is what it says when you try it.
     */
    class Voice(
        val id: String, val name: String, val group: Group, val gain: Float, val line: String, val hello: String,
        internal val accent: String = "", internal val pitch: Pitch = Pitch.MIDDLE,
        /** Where its voice file is, for one that didn't come with the reading voice. */
        val file: File? = null,
    ) {
        constructor(id: String, name: String, group: Group, accent: String, age: String, pitch: Pitch, lively: Boolean, pace: Pace, gain: Float) : this(
            id, name, group, gain, "$accent, $age, ${pitch.word}, ${if (lively) "lively" else "calm"}${pace.word}",
            "Hello, I'm $name. I'd be happy to read to you.", accent, pitch,
        )

        constructor(id: String, name: String, gain: Float, line: String, hello: String) : this(id, name, Group.CHARACTERS, gain, line, hello)
    }

    private const val BRITISH = "British"
    private const val AMERICAN = "American"

    /** Maeve, picked by ear from the first samples. */
    const val DEFAULT = "6PWnV0Nq4wu7RVBT"

    val all: List<Voice> = listOf(
        Voice("6PWnV0Nq4wu7RVBT", "Maeve", WOMEN, BRITISH, "adult", Pitch.MIDDLE, lively = true, Pace.STEADY, 1.36f),
        Voice("gfP44RlHwr2kEwk7", "Bryony", WOMEN, BRITISH, "middle-aged", Pitch.MIDDLE, lively = false, Pace.STEADY, 1.38f),
        Voice("y9bQqIDnyxwqK01t", "Elodie-Rose", WOMEN, BRITISH, "young", Pitch.HIGHER, lively = false, Pace.SLOW, 1.32f),
        Voice("GgfEkEJtxZR7gnpy", "Freya", WOMEN, BRITISH, "young", Pitch.HIGHER, lively = false, Pace.STEADY, 1.32f),
        Voice("gDT1nz7Ie36ZhL-C", "Imogen", WOMEN, BRITISH, "adult", Pitch.HIGHER, lively = false, Pace.STEADY, 1.15f),
        Voice("m9MxpY6IUGXtWp76", "Lottie", WOMEN, BRITISH, "young adult", Pitch.HIGHER, lively = true, Pace.STEADY, 1.4f),
        Voice("uem82D50GRv2Dwma", "Pippa", WOMEN, BRITISH, "adult", Pitch.HIGHER, lively = false, Pace.STEADY, 1.35f),
        Voice("4rdlkbxRv4m3UQTW", "Tilly", WOMEN, BRITISH, "middle-aged", Pitch.MIDDLE, lively = false, Pace.STEADY, 1.36f),
        Voice("D6COLz20Hw7uh3UK", "Brooklyn", WOMEN, AMERICAN, "young adult", Pitch.MIDDLE, lively = true, Pace.STEADY, 1.48f),
        Voice("nGzMHMPAWGaJFHOo", "Delia", WOMEN, AMERICAN, "middle-aged", Pitch.LOWER, lively = true, Pace.STEADY, 1.3f),
        Voice("vjFyp2BcCyTlUmYb", "Everly", WOMEN, AMERICAN, "middle-aged", Pitch.LOWER, lively = false, Pace.SLOW, 1.45f),
        Voice("bXwrkHhURL1VFJdG", "Hadley", WOMEN, AMERICAN, "middle-aged", Pitch.MIDDLE, lively = true, Pace.SLOW, 1.45f),
        Voice("4SZHfMpw-p46Ywgs", "Harper", WOMEN, AMERICAN, "adult", Pitch.MIDDLE, lively = true, Pace.STEADY, 1.41f),
        Voice("NIWIOv5vTi5eRMj8", "Juniper", WOMEN, AMERICAN, "young adult", Pitch.LOWER, lively = true, Pace.STEADY, 1.5f),
        Voice("Bla6SbVMczYnOhfK", "Marlowe", WOMEN, AMERICAN, "young adult", Pitch.MIDDLE, lively = true, Pace.STEADY, 1.57f),
        Voice("NbpkqMVS3CJeq2j8", "Zoey", WOMEN, AMERICAN, "adult", Pitch.MIDDLE, lively = false, Pace.QUICK, 1.4f),
        Voice("X6NceqF285Gr04gb", "Alfie", MEN, BRITISH, "young adult", Pitch.MIDDLE, lively = true, Pace.QUICK, 1.15f),
        Voice("zUCxzrOrugTSis03", "Edwin", MEN, BRITISH, "middle-aged", Pitch.HIGHER, lively = true, Pace.STEADY, 1.08f),
        Voice("YyKcxPG7iIgS3jsK", "Hugh", MEN, BRITISH, "middle-aged", Pitch.MIDDLE, lively = true, Pace.STEADY, 1.06f),
        Voice("CF0NgaMwHMMrHZn0", "Reuben", MEN, BRITISH, "middle-aged", Pitch.LOWER, lively = false, Pace.STEADY, 1.4f),
        Voice("JOW0vchyswkQUMDS", "Spencer", MEN, BRITISH, "middle-aged", Pitch.MIDDLE, lively = false, Pace.SLOW, 1.27f),
        Voice("Zn7g6NxLqXlJb7Qi", "Teddy", MEN, BRITISH, "young adult", Pitch.HIGHER, lively = true, Pace.STEADY, 1.5f),
        Voice("dME3IWyZBvmh1n1q", "Toby", MEN, BRITISH, "adult", Pitch.HIGHER, lively = false, Pace.STEADY, 1.32f),
        Voice("LMDIYE0Oa377Qh6Z", "Easton", MEN, AMERICAN, "young adult", Pitch.MIDDLE, lively = false, Pace.QUICK, 1.46f),
        Voice("40QrMVgAxFiUnP9f", "Micah", MEN, AMERICAN, "young adult", Pitch.LOWER, lively = true, Pace.QUICK, 1.38f),
        Voice("d9XCyhjo4JhkHF1d", "Miles", MEN, AMERICAN, "young adult", Pitch.MIDDLE, lively = false, Pace.QUICK, 1.64f),
        Voice("qIxlZ7Ei8KvWlyQH", "Preston", MEN, AMERICAN, "middle-aged", Pitch.LOWER, lively = false, Pace.STEADY, 1.36f),
        Voice("_6Aslh2DxfmnRLmP", "Russell", MEN, AMERICAN, "adult", Pitch.LOWER, lively = true, Pace.QUICK, 1.29f),
        Voice("6MFfc37kq0sBjBjy", "Sterling", MEN, AMERICAN, "middle-aged", Pitch.MIDDLE, lively = false, Pace.QUICK, 1.27f),
        Voice("0zLApsZfVLLNaEGl", "Trevor", MEN, AMERICAN, "middle-aged", Pitch.MIDDLE, lively = true, Pace.SLOW, 1.36f),
        Voice("dGyGDKo2osj7h3s7", "Azgorath", 1.04f, "Ancient demon, very deep, calm and slow", "I am Azgorath. I have waited a long time to read to you."),
        Voice("xPDpsV3F592srkjA", "Captain Silas Blackwater", 1.17f, "Old British pirate captain, deep and gravelly, hearty", "Ahoy! Captain Silas Blackwater, at your service. Shall we set sail on a story?"),
        Voice("QXNr0SvkukLB4wPq", "Fairy Godmother", 1.69f, "Kind older woman, low and warm, soothing", "Hello, my dear. I'm your fairy godmother. Shall we have a story?"),
        Voice("cXoIXJ2llS8S0WOW", "Fennick the Young Elf", 1.48f, "Elf boy of about ten, warm and eager", "Hi, I'm Fennick! Can I read to you? I love stories!"),
        Voice("cYtsRSxV5q9IMehn", "Grub the Ogre", 1.08f, "Big, kind ogre, gruff and slow, with warm humor", "Hello! I'm Grub. I live under a bridge, and I like reading."),
        Voice("gSgG5Tor0GPEnqzC", "Master Aldric", 0.88f, "Old British wizard, rich and kindly, takes his time", "Good day. I am Master Aldric. Let us open the book and begin."),
        Voice("nOykTmcH9ydsGGIc", "Morwenna of the Deep", 1.26f, "Low, husky woman, slow and close, with a hint of danger", "I am Morwenna of the Deep. Come closer, and let me read to you."),
        Voice("lX3LavMNdlIbgEHH", "Old Mortlake", 1.02f, "Old gravedigger, raspy and half whispered, long pauses", "They call me Old Mortlake. Sit down, and I will read to you."),
        Voice("y2eiKxtQo2B67deU", "Sir Bramwell", 0.93f, "English knight, booming and grand, a little nervous", "Sir Bramwell, at your service! No book is too fearsome for me."),
        Voice("NIWoEurJHMJjyUTe", "The Snow Queen", 1.32f, "Queen of ice, cool and elegant, unhurried", "I am the Snow Queen. Be still, and I shall read to you."),
        Voice("GXaSqMEmOg12OIYb", "The Thing Under the Stairs", 1.4f, "Quiet monster, low and growling, mocking", "I am the thing under the stairs. Shall I read to you?"),
        Voice("xO8xQo3BrB8FuI6J", "Vyrmathrax the Ancient", 1.36f, "Dragon thousands of years old, very low, slow and dry", "I am Vyrmathrax. I have heard every story. I will read you yours."),
    )

    /** The voices added to the ones that come with the app (see [VoiceShelf], which keeps this up to date). */
    @Volatile var added: List<Voice> = emptyList()
        internal set

    /** One from the maker's list that's being tried out, before it's added. */
    @Volatile internal var tried: Voice? = null

    fun byId(id: String): Voice? = all.firstOrNull { it.id == id } ?: added.firstOrNull { it.id == id } ?: tried?.takeIf { it.id == id }

    /** The saved choice, or Maeve when it's a voice the app no longer has (a Kokoro one, say). */
    fun known(id: String?): String = id?.takeIf { i -> all.any { it.id == i } || added.any { it.id == i } } ?: DEFAULT

    fun gain(id: String): Float = byId(id)?.gain ?: 1f

    /**
     * Who gives the answers while [id] reads, so an answer never sounds like the piece itself: someone with
     * the same accent, a woman for a man and a man for a woman. Characters get Maeve.
     */
    fun other(id: String): String {
        val v = byId(id)
        val group = when (v?.group) { WOMEN -> MEN; MEN -> WOMEN; else -> return DEFAULT }
        return all.first { it.group == group && it.accent == v.accent && it.pitch == Pitch.MIDDLE }.id
    }
}
