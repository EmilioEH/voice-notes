package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.ai.SpeakerTidy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Voices of people the user named, kept only on the phone (filesDir/voiceprints.json). A voiceprint
 * is a list of numbers that describes how someone sounds; it can't be turned back into audio.
 * When a new recording has a voice close to one of these, that speaker gets the person's name.
 * Only names the user gave or confirmed teach it a voice, never names it guessed itself.
 */
class Voiceprints(private val file: File) {

    data class Person(val name: String, val voice: FloatArray, val recordings: Int)

    @Volatile private var cache: List<Person>? = null

    @Synchronized
    fun all(): List<Person> {
        cache?.let { return it }
        val list = runCatching {
            val arr = JSONArray(file.readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val v = o.getJSONArray("v")
                Person(o.getString("name"), FloatArray(v.length()) { v.getDouble(it).toFloat() }, o.optInt("n", 1))
            }
        }.getOrDefault(emptyList())
        cache = list
        return list
    }

    /** Reads the voices again after they were brought back from a saved copy. */
    @Synchronized
    fun reload() { cache = null }

    /** Teaches the voice of [name]: the first time it's stored, later ones are blended in. */
    @Synchronized
    fun learn(name: String, voice: FloatArray) {
        val n = name.trim()
        if (n.isEmpty()) return
        val people = all().toMutableList()
        val i = people.indexOfFirst { it.name.equals(n, ignoreCase = true) }
        if (i < 0) {
            people += Person(n, SpeakerTidy.normalized(voice), 1)
        } else {
            val p = people[i]
            // Older recordings count more, but never so much that a voice can't adjust.
            val w = p.recordings.coerceAtMost(9).toLong()
            people[i] = Person(p.name, SpeakerTidy.mix(p.voice, w, voice, 1), p.recordings + 1)
        }
        write(people)
    }

    @Synchronized
    fun forget(name: String) = write(all().filterNot { it.name.equals(name, ignoreCase = true) })

    /** The name whose voice is clearly closest to [voice], or null. */
    fun match(voice: FloatArray): String? = Match.best(all(), voice)

    private fun write(people: List<Person>) {
        val arr = JSONArray()
        people.forEach { p ->
            val v = JSONArray()
            p.voice.forEach { v.put(it.toDouble()) }
            arr.put(JSONObject().put("name", p.name).put("n", p.recordings).put("v", v))
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
        cache = people
    }

    object Match {
        /**
         * Same person across recordings: closer than this. Another room, another phone position or
         * a call moves the same voice a fair way, so this is looser than [SpeakerTidy.SAME_VOICE].
         */
        const val SAME_PERSON = 0.55f
        /** Close enough to ask "Is Speaker 1 Emilio?" instead of naming them outright. */
        const val MAYBE_PERSON = 0.72f
        /** And this much closer than anyone else, so two similar voices aren't mixed up. */
        const val MARGIN = 0.08f

        fun best(people: List<Person>, voice: FloatArray, within: Float = SAME_PERSON): String? {
            val ranked = people.map { it to SpeakerTidy.distance(it.voice, voice) }.sortedBy { it.second }
            val first = ranked.firstOrNull() ?: return null
            if (first.second >= within) return null
            val second = ranked.getOrNull(1)?.second ?: Float.MAX_VALUE
            return if (second - first.second >= MARGIN) first.first.name else null
        }

        /**
         * Speakers whose voice is close to a remembered person, but not close enough to name them
         * outright: the user gets asked. One name per speaker, names already used are skipped.
         */
        fun maybe(people: List<Person>, voices: Map<Int, FloatArray>, named: Map<Int, String>): Map<Int, String> =
            pick(people, voices, named, MAYBE_PERSON)

        /**
         * Names for the unnamed speakers of one recording. Each name goes to at most one speaker,
         * the closest, and names already used in the recording aren't given again.
         */
        fun names(people: List<Person>, voices: Map<Int, FloatArray>, named: Map<Int, String>): Map<Int, String> =
            pick(people, voices, named, SAME_PERSON)

        private fun pick(people: List<Person>, voices: Map<Int, FloatArray>, named: Map<Int, String>, within: Float): Map<Int, String> {
            val taken = named.values.map { it.lowercase() }.toMutableSet()
            val candidates = voices.filterKeys { it !in named }.mapNotNull { (k, v) ->
                val name = best(people, v, within) ?: return@mapNotNull null
                val d = SpeakerTidy.distance(people.first { it.name == name }.voice, v)
                Triple(k, name, d)
            }.sortedBy { it.third }
            val out = LinkedHashMap<Int, String>()
            for ((k, name, _) in candidates) {
                if (name.lowercase() in taken) continue
                taken += name.lowercase()
                out[k] = name
            }
            return out
        }
    }

    companion object {
        /**
         * Voiceprints by the speaker numbers of the saved transcript. The diarizer's numbers change
         * on the way (they're renumbered, and a re-run keeps the user's edits), so each saved
         * speaker takes the voice of the diarizer speaker it shares the most time with.
         */
        fun byFinalSpeaker(
            final: List<Segment>,
            turns: List<Triple<Long, Long, Int>>,
            voices: Map<Int, FloatArray>,
        ): Map<Int, FloatArray> {
            val shared = HashMap<Int, HashMap<Int, Long>>()
            for (s in final) {
                if (s.speaker < 0) continue
                for ((a, b, k) in turns) {
                    val o = minOf(b, s.endMs) - maxOf(a, s.startMs)
                    if (o > 0) shared.getOrPut(s.speaker) { HashMap() }.merge(k, o, Long::plus)
                }
            }
            return shared.mapNotNull { (fk, m) ->
                val raw = m.maxByOrNull { it.value }?.key ?: return@mapNotNull null
                voices[raw]?.let { fk to it }
            }.toMap()
        }
    }
}
