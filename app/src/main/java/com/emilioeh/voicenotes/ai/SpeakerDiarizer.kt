package com.emilioeh.voicenotes.ai

import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Works out who spoke when. NVIDIA's Nemotron 3 Diarization finds the speakers, then a voice model
 * (CAM++, trained on English voices) checks its work: labels that sound like the same person are
 * joined, and labels with only a few seconds of talk fold into the closest voice (see [SpeakerTidy]).
 * The voice model also gives each person a voiceprint, so named people can be recognized later.
 */
class SpeakerDiarizer {

    class TooLong(msg: String) : Exception(msg)

    /** (start ms, end ms, speaker) turns, and a voiceprint for each speaker that had enough clear audio. */
    data class Output(val turns: List<Triple<Long, Long, Int>>, val voices: Map<Int, FloatArray>)

    /**
     * Runs on a 16 kHz mono float32 little-endian PCM file. [speakers] is the number of people,
     * or 0 to let the model decide.
     */
    fun run(
        dir: File,
        pcmPath: String,
        speakers: Int,
        threads: Int,
        onProgress: (Float) -> Unit,
    ): Output {
        val samples = load(pcmPath)
        AudioLevel.even(samples)
        val (probs, frames) = NemotronDiarizer(dir, threads).use { it.probabilities(samples) { f -> onProgress(f * 0.85f) } }
        val raw = Nemotron.turns(probs, frames)
        if (raw.isEmpty()) return Output(emptyList(), emptyMap())
        val talk = HashMap<Int, Long>()
        raw.forEach { (a, b, k) -> talk[k] = (talk[k] ?: 0L) + (b - a) }
        val voices = voicesFor(dir, { from, count -> samples.copyOfRange(from, from + count) }, samples.size, raw, threads)
        onProgress(0.97f)
        return tidied(raw, talk, voices, speakers).also { onProgress(1f) }
    }

    /**
     * The end of the pass that ran while recording: the model's probabilities are already worked
     * out, so only the voice check is left. Reads just the audio the voiceprints need from [pcmPath]
     * (the recording as float32, before evening out), boosted by [gain] as the live pass heard it,
     * so a long recording never has to fit in memory.
     */
    fun finishLive(dir: File, pcmPath: String, gain: Float, probs: FloatArray, frames: Int, speakers: Int, threads: Int): Output {
        val raw = Nemotron.turns(probs, frames)
        if (raw.isEmpty()) return Output(emptyList(), emptyMap())
        val talk = HashMap<Int, Long>()
        raw.forEach { (a, b, k) -> talk[k] = (talk[k] ?: 0L) + (b - a) }
        val total = (File(pcmPath).length() / 4).toInt()
        val voices = RandomAccessFile(pcmPath, "r").use { raf ->
            voicesFor(dir, { from, count -> readFloats(raf, from, count, gain) }, total, raw, threads)
        }
        return tidied(raw, talk, voices, speakers)
    }

    private fun tidied(raw: List<Triple<Long, Long, Int>>, talk: Map<Int, Long>, voices: Map<Int, FloatArray>, speakers: Int): Output {
        val tidy = SpeakerTidy.tidy(talk, voices, speakers)
        val turns = raw.map { (a, b, k) -> Triple(a, b, tidy.mapping[k] ?: k) }
        return Output(joinTouching(turns), tidy.voices)
    }

    companion object {
        const val VOICE_MODEL = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
        /** The most audio used for one person's voiceprint. */
        private const val VOICE_MS = 60_000L

        /** The whole recording has to sit in memory at once, so the limit follows the app's memory. */
        fun maxSamples(): Long {
            val rt = Runtime.getRuntime()
            val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
            return minOf(16000L * 60 * 180, (free * 0.5 / 4).toLong())
        }

        fun load(pcmPath: String): FloatArray {
            val pcm = File(pcmPath)
            val count = pcm.length() / 4
            val limit = maxSamples()
            if (count > limit) {
                throw TooLong("This recording is too long for speaker labels on this phone (up to ${limit / 16000 / 60} minutes)")
            }
            val samples = try { FloatArray(count.toInt()) } catch (e: OutOfMemoryError) {
                throw TooLong("Not enough memory to find speakers in a recording this long")
            }
            RandomAccessFile(pcm, "r").use { raf ->
                val chunk = 1 shl 20
                val bytes = ByteArray(chunk * 4)
                var done = 0
                while (done < samples.size) {
                    val n = minOf(chunk, samples.size - done)
                    raf.readFully(bytes, 0, n * 4)
                    ByteBuffer.wrap(bytes, 0, n * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(samples, done, n)
                    done += n
                }
            }
            return samples
        }

        /**
         * One voiceprint per speaker, from up to a minute of the times only they were talking
         * (longest stretches first). Speakers with under a second of such audio get none.
         */
        fun voicesFor(dir: File, read: (Int, Int) -> FloatArray, size: Int, turns: List<Triple<Long, Long, Int>>, threads: Int): Map<Int, FloatArray> {
            val model = File(dir, VOICE_MODEL)
            if (!model.exists()) return emptyMap()
            val ex = SpeakerEmbeddingExtractor(null, SpeakerEmbeddingExtractorConfig(model = model.absolutePath, numThreads = threads))
            try {
                val out = HashMap<Int, FloatArray>()
                for (k in turns.map { it.third }.distinct()) {
                    val clear = clearStretches(turns, k).sortedByDescending { it.second - it.first }
                    var total = 0L
                    val pieces = ArrayList<FloatArray>()
                    for ((a, b) in clear) {
                        if (total >= VOICE_MS) break
                        val len = minOf(b - a, VOICE_MS - total)
                        val from = (a * 16).toInt().coerceIn(0, size)
                        val to = ((a + len) * 16).toInt().coerceIn(from, size)
                        if (to - from < 16 * 300) continue
                        pieces += read(from, to - from)
                        total += len
                    }
                    if (total < 1_000L) continue
                    val stream = ex.createStream()
                    try {
                        pieces.forEach { stream.acceptWaveform(it, 16000) }
                        stream.inputFinished()
                        if (ex.isReady(stream)) out[k] = ex.compute(stream)
                    } finally {
                        stream.release()
                    }
                }
                return out
            } finally {
                ex.release()
            }
        }

        /** [count] float32 samples from sample [from] of a PCM file, times [gain]. */
        fun readFloats(raf: RandomAccessFile, from: Int, count: Int, gain: Float = 1f): FloatArray {
            val bytes = ByteArray(count * 4)
            raf.seek(from.toLong() * 4)
            raf.readFully(bytes)
            val out = FloatArray(count)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
            if (gain > 1.01f) for (i in out.indices) out[i] *= gain
            return out
        }

        /** Stretches of [k]'s turns when no one else is talking. */
        fun clearStretches(turns: List<Triple<Long, Long, Int>>, k: Int): List<Pair<Long, Long>> {
            val others = turns.filter { it.third != k }.map { it.first to it.second }.sortedBy { it.first }
            val out = ArrayList<Pair<Long, Long>>()
            for ((a0, b0, kk) in turns) {
                if (kk != k) continue
                var a = a0
                for ((oa, ob) in others) {
                    if (ob <= a) continue
                    if (oa >= b0) break
                    if (oa > a) out += a to oa
                    a = maxOf(a, ob)
                    if (a >= b0) break
                }
                if (a < b0) out += a to b0
            }
            return out
        }

        /** Joins a speaker's turns that touch or overlap, after labels were merged. */
        fun joinTouching(turns: List<Triple<Long, Long, Int>>): List<Triple<Long, Long, Int>> {
            val out = ArrayList<Triple<Long, Long, Int>>()
            for ((k, ts) in turns.groupBy { it.third }) {
                var cur: Triple<Long, Long, Int>? = null
                for (t in ts.sortedBy { it.first }) {
                    val c = cur
                    cur = if (c != null && t.first <= c.second) Triple(c.first, maxOf(c.second, t.second), k) else {
                        if (c != null) out += c
                        t
                    }
                }
                cur?.let { out += it }
            }
            return out.sortedWith(compareBy({ it.first }, { it.third }))
        }
    }
}
