package com.emilioeh.voicenotes.ai

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The parts of NVIDIA's Nemotron 3 Diarization that sit around the network: the log-mel front end
 * and the streaming speaker cache. A port of transformers' Nemotron3DiarizationForAudioFrameClassification
 * (offline mode), by way of the reference JavaScript that came with the ONNX export
 * (NealCaren/Nemotron-3-Diarization-ONNX, diar.js). No Android parts, so it runs in plain unit tests.
 */
object Nemotron {
    const val SR = 16000
    const val N_FFT = 512
    const val WIN = 400
    const val HOP = 160
    const val N_MELS = 128
    const val PREEMPH = 0.97f
    const val SUB = 8
    const val HIDDEN = 512
    const val N_SPK = 8
    const val CHUNK_LEN = 340
    const val RIGHT_CTX = 40
    const val FIFO_LEN = 40
    const val UPDATE_PERIOD = 300
    const val CACHE_LEN = 264
    const val SILENCE_FRAMES = 1
    const val PRED_THRESH = 0.25
    const val LATEST_BOOST = 0.05
    const val MIN_POS_RATE = 0.5
    const val STRONG_RATE = 0.75
    const val WEAK_RATE = 1.5
    private val LOG_HALF = ln(0.5)

    /** Number of 10 ms feature frames in a recording [samples] long. */
    fun frames(samples: Int) = samples / HOP

    /** Log-mel features from the audio. [filters] is the [128 x 257] mel filter bank, row by row. */
    class Mel(private val filters: FloatArray) {
        private val nBins = N_FFT / 2 + 1
        private val window = DoubleArray(N_FFT).also { w ->
            val off = (N_FFT - WIN) / 2
            for (i in 0 until WIN) w[off + i] = 0.5 - 0.5 * cos(2 * PI * i / (WIN - 1))
        }
        private val lo = IntArray(N_MELS)
        private val hi = IntArray(N_MELS)
        private val rev = IntArray(N_FFT)
        private val cosT = DoubleArray(N_FFT / 2) { cos(2 * PI * it / N_FFT) }
        private val sinT = DoubleArray(N_FFT / 2) { sin(2 * PI * it / N_FFT) }
        private val re = DoubleArray(N_FFT)
        private val im = DoubleArray(N_FFT)
        private val pow = DoubleArray(nBins)

        init {
            require(filters.size == N_MELS * nBins) { "Mel filter bank has ${filters.size} values" }
            for (m in 0 until N_MELS) {
                lo[m] = nBins; hi[m] = 0
                for (k in 0 until nBins) if (filters[m * nBins + k] != 0f) { lo[m] = min(lo[m], k); hi[m] = k + 1 }
            }
            val levels = Integer.numberOfTrailingZeros(N_FFT)
            for (i in 0 until N_FFT) {
                var r = 0
                for (b in 0 until levels) r = r or (((i shr b) and 1) shl (levels - 1 - b))
                rev[i] = r
            }
        }

        private fun fft() {
            for (i in 0 until N_FFT) {
                val j = rev[i]
                if (j > i) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var size = 2
            while (size <= N_FFT) {
                val half = size / 2
                val step = N_FFT / size
                var i = 0
                while (i < N_FFT) {
                    var k = 0
                    for (j in 0 until half) {
                        val a = i + j
                        val b = a + half
                        val tr = re[b] * cosT[k] + im[b] * sinT[k]
                        val ti = -re[b] * sinT[k] + im[b] * cosT[k]
                        re[b] = re[a] - tr; im[b] = im[a] - ti
                        re[a] += tr; im[a] += ti
                        k += step
                    }
                    i += size
                }
                size *= 2
            }
        }

        /** Features for frames [f0, f1) of [audio], as [(f1 - f0) x 128]. */
        fun features(audio: FloatArray, f0: Int, f1: Int): FloatArray = features(audio, f0, f1, 0, audio.size)

        /**
         * The same, when [audio] holds only part of the recording: its first value is sample [offset],
         * and the recording is [n] samples long so far. It must hold every sample frames [f0, f1) look at.
         */
        fun features(audio: FloatArray, f0: Int, f1: Int, offset: Int, n: Int): FloatArray {
            fun x(j: Int): Double = when {
                j < 0 -> 0.0
                j == 0 -> audio[0 - offset].toDouble()
                j < n -> (audio[j - offset] - PREEMPH * audio[j - 1 - offset]).toDouble()
                else -> 0.0
            }
            val out = FloatArray((f1 - f0) * N_MELS)
            val pad = N_FFT / 2
            val guard = Math.pow(2.0, -24.0)
            for (f in f0 until f1) {
                val s = f * HOP - pad
                for (i in 0 until N_FFT) { re[i] = x(s + i) * window[i]; im[i] = 0.0 }
                fft()
                for (k in 0 until nBins) pow[k] = re[k] * re[k] + im[k] * im[k]
                val o = (f - f0) * N_MELS
                for (m in 0 until N_MELS) {
                    var acc = 0.0
                    val row = m * nBins
                    for (k in lo[m] until hi[m]) acc += filters[row + k] * pow[k]
                    out[o + m] = ln(acc + guard).toFloat()
                }
            }
            return out
        }
    }

    /** The speaker cache that lets the model keep track of who is who across the whole recording. */
    class SpeakerCache(private val silence: FloatArray) {
        var embeds: List<FloatArray> = emptyList(); private set
        private var probs: List<FloatArray> = emptyList()
        var fifo: List<FloatArray> = emptyList(); private set
        private var compressed = false
        private val budget = CACHE_LEN / N_SPK - SILENCE_FRAMES
        private val minPos = (budget * MIN_POS_RATE).toInt()
        private val nStrong = (budget * STRONG_RATE).toInt()
        private val nWeak = (budget * WEAK_RATE).toInt()

        fun all(): List<FloatArray> = embeds + fifo

        /** [input] are the frames the network saw, [pooled] their speaker probabilities. */
        fun update(input: List<FloatArray>, pooled: List<FloatArray>, chunkFrames: Int) {
            val nc = embeds.size
            val chunkStart = nc + fifo.size
            var fifoEmb = fifo + input.subList(chunkStart, chunkStart + chunkFrames)
            val lf = fifoEmb.size
            var popped = 0
            if (lf > FIFO_LEN) popped = min(max(UPDATE_PERIOD, lf - FIFO_LEN), lf)
            if (popped > 0) {
                val fifoProbs = pooled.subList(nc, nc + lf)
                val stored = if (compressed) probs else pooled.subList(0, nc)
                var cacheE = embeds + fifoEmb.subList(0, popped)
                var cacheP = stored + fifoProbs.subList(0, popped)
                fifoEmb = fifoEmb.subList(popped, lf).toList()
                if (cacheE.size > CACHE_LEN) {
                    val (e, p) = compress(cacheE, cacheP)
                    cacheE = e; cacheP = p
                    compressed = true
                }
                embeds = cacheE; probs = cacheP.toList()
            }
            fifo = fifoEmb.toList()
        }

        private fun frameScores(p: List<FloatArray>): Array<DoubleArray> {
            val n = p.size
            val scores = Array(n) { DoubleArray(N_SPK) }
            val posCount = IntArray(N_SPK)
            val lc = DoubleArray(N_SPK)
            for (t in 0 until n) {
                var sumLc = 0.0
                for (s in 0 until N_SPK) { lc[s] = ln(max(1.0 - p[t][s], PRED_THRESH)); sumLc += lc[s] }
                for (s in 0 until N_SPK) {
                    var v = ln(max(p[t][s].toDouble(), PRED_THRESH)) - lc[s] + sumLc - LOG_HALF
                    if (!(p[t][s] > 0.5f)) v = Double.NEGATIVE_INFINITY
                    scores[t][s] = v
                    if (v > 0) posCount[s]++
                }
            }
            for (t in 0 until n) for (s in 0 until N_SPK) {
                val v = scores[t][s]
                if (!(v > 0) && p[t][s] > 0.5f && posCount[s] >= minPos) scores[t][s] = Double.NEGATIVE_INFINITY
            }
            return scores
        }

        private fun boost(scores: Array<DoubleArray>, k: Int, amount: Double) {
            val n = scores.size
            for (s in 0 until N_SPK) {
                val idx = (0 until n).sortedWith { a, b ->
                    val c = scores[b][s].compareTo(scores[a][s])
                    if (c != 0) c else a.compareTo(b)
                }
                for (i in 0 until min(k, n)) scores[idx[i]][s] += amount
            }
        }

        private fun compress(e: List<FloatArray>, p: List<FloatArray>): Pair<List<FloatArray>, List<FloatArray>> {
            val n = p.size
            val scores = frameScores(p)
            for (t in CACHE_LEN until n) for (s in 0 until N_SPK) scores[t][s] += LATEST_BOOST
            boost(scores, nStrong, -2 * LOG_HALF)
            boost(scores, nWeak, -LOG_HALF)
            val nScored = n + SILENCE_FRAMES
            val idx = IntArray(N_SPK * nScored) { it }
            val value = DoubleArray(N_SPK * nScored) { i ->
                val s = i / nScored; val t = i % nScored
                if (t < n) scores[t][s] else Double.POSITIVE_INFINITY
            }
            val order = idx.sortedWith { a, b ->
                val c = value[b].compareTo(value[a])
                if (c != 0) c else a.compareTo(b)
            }
            val sentinel = nScored * N_SPK
            val picked = order.take(CACHE_LEN).map { if (value[it] == Double.NEGATIVE_INFINITY) sentinel else it }.sorted()
            val zero = FloatArray(N_SPK)
            val outE = ArrayList<FloatArray>(picked.size)
            val outP = ArrayList<FloatArray>(picked.size)
            for (i in picked) {
                val f = if (i == sentinel) n else min(i % nScored, n)
                outE += if (f == n) silence else e[f]
                outP += if (f == n) zero else p[f]
            }
            return outE to outP
        }
    }

    fun sigmoid(x: Float): Float = (1.0 / (1.0 + Math.exp(-x.toDouble()))).toFloat()

    /**
     * Turns from speaker probabilities (one row of [N_SPK] every 10 ms): each speaker's stretches
     * above one half, with short gaps closed and blips dropped. (start ms, end ms, speaker), by start.
     */
    fun turns(probs: FloatArray, frames: Int, gapMs: Long = 300, minMs: Long = 200): List<Triple<Long, Long, Int>> {
        val out = ArrayList<Triple<Long, Long, Int>>()
        val msPerFrame = 1000L * HOP / SR
        for (s in 0 until N_SPK) {
            val segs = ArrayList<LongArray>()
            var on = -1
            for (t in 0..frames) {
                val active = t < frames && probs[t * N_SPK + s] > 0.5f
                if (active && on < 0) on = t
                if (!active && on >= 0) {
                    val a = on * msPerFrame; val b = t * msPerFrame
                    val last = segs.lastOrNull()
                    if (last != null && a - last[1] <= gapMs) last[1] = b else segs += longArrayOf(a, b)
                    on = -1
                }
            }
            segs.filter { it[1] - it[0] >= minMs }.forEach { out += Triple(it[0], it[1], s) }
        }
        return out.sortedWith(compareBy({ it.first }, { it.third }))
    }
}
