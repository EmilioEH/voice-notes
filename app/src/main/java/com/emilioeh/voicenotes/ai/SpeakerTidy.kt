package com.emilioeh.voicenotes.ai

import kotlin.math.sqrt

/**
 * Cleans up the speaker model's labels with a second opinion from a voice model (CAM++): two labels
 * whose voices sound the same become one person, and labels with only a few seconds of talk fold
 * into the closest voice. Pure logic, so it can be tested without the models.
 */
object SpeakerTidy {
    /** Voices closer than this are the same person (cosine distance between voiceprints). */
    const val SAME_VOICE = 0.3f
    /** Labels with less talk than this are checked for folding into another voice. */
    const val SMALL_MS = 10_000L
    /** A small label folds into the closest voice when it's at least this close. */
    const val FOLD_DISTANCE = 0.6f
    /** Labels with less talk than this always fold: too little to be a real extra person. */
    const val TINY_MS = 3_000L

    fun distance(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na <= 0 || nb <= 0) return 2f
        return (1 - dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    fun normalized(v: FloatArray): FloatArray {
        var n = 0.0
        for (x in v) n += x * x
        n = sqrt(n)
        return if (n <= 0) v.copyOf() else FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    /** Talk-weighted mix of two voiceprints. */
    fun mix(a: FloatArray, wa: Long, b: FloatArray, wb: Long): FloatArray {
        val na = normalized(a); val nb = normalized(b)
        val ta = wa.coerceAtLeast(1).toDouble(); val tb = wb.coerceAtLeast(1).toDouble()
        return normalized(FloatArray(na.size) { ((na[it] * ta + nb[it] * tb) / (ta + tb)).toFloat() })
    }

    data class Result(val mapping: Map<Int, Int>, val voices: Map<Int, FloatArray>, val talkMs: Map<Int, Long>)

    /**
     * [talkMs] is each label's talk time, [voices] its voiceprint (missing when there was too little
     * clear audio). [wanted] is how many people the user said there are, or 0. Returns where each
     * label goes, and the voiceprint and talk time of each label that's left.
     */
    fun tidy(talkMs: Map<Int, Long>, voices: Map<Int, FloatArray>, wanted: Int = 0): Result {
        val parent = talkMs.keys.associateWith { it }.toMutableMap()
        val talk = talkMs.toMutableMap()
        val voice = voices.mapValues { normalized(it.value) }.toMutableMap()
        fun alive() = talk.keys.toList()

        fun merge(from: Int, into: Int) {
            val vf = voice[from]; val vi = voice[into]
            if (vf != null && vi != null) voice[into] = mix(vi, talk[into] ?: 0, vf, talk[from] ?: 0)
            else if (vi == null && vf != null) voice[into] = vf
            talk[into] = (talk[into] ?: 0) + (talk[from] ?: 0)
            talk.remove(from); voice.remove(from)
            parent.keys.filter { parent[it] == from }.forEach { parent[it] = into }
        }

        /** The closest pair of labels by voice, or null when fewer than two have one. */
        fun closest(): Triple<Int, Int, Float>? {
            var best: Triple<Int, Int, Float>? = null
            val ks = alive().filter { it in voice }.sorted()
            for (i in ks.indices) for (j in i + 1 until ks.size) {
                val d = distance(voice.getValue(ks[i]), voice.getValue(ks[j]))
                if (best == null || d < best.third) best = Triple(ks[i], ks[j], d)
            }
            return best
        }

        fun bigger(a: Int, b: Int) = if ((talk[a] ?: 0) >= (talk[b] ?: 0)) a to b else b to a

        // 1. Same voice under two labels.
        while (true) {
            val (a, b, d) = closest() ?: break
            if (d >= SAME_VOICE) break
            val (keep, drop) = bigger(a, b)
            merge(drop, keep)
        }

        // 2. Labels with only a few seconds of talk.
        for (k in alive().sortedBy { talk[it] ?: 0 }) {
            if (talk.size <= 1) break
            val t = talk[k] ?: continue
            if (t >= SMALL_MS) continue
            val others = alive().filter { it != k }
            val v = voice[k]
            val near = if (v != null) others.filter { it in voice }.minByOrNull { distance(v, voice.getValue(it)) } else null
            val d = if (v != null && near != null) distance(v, voice.getValue(near)) else Float.MAX_VALUE
            val target = near ?: others.maxBy { talk[it] ?: 0 }
            if (t < TINY_MS || d < FOLD_DISTANCE) merge(k, target)
        }

        // 3. The user said how many people there are.
        if (wanted > 0) {
            while (talk.size > wanted) {
                val c = closest()
                if (c != null) {
                    val (keep, drop) = bigger(c.first, c.second)
                    merge(drop, keep)
                } else {
                    val small = alive().minBy { talk[it] ?: 0 }
                    val big = alive().filter { it != small }.maxBy { talk[it] ?: 0 }
                    merge(small, big)
                }
            }
        }
        return Result(parent.toMap(), voice.toMap(), talk.toMap())
    }
}
