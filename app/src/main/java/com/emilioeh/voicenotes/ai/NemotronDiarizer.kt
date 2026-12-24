package com.emilioeh.voicenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Runs NVIDIA's Nemotron 3 Diarization (ONNX, int8) on the phone with ONNX Runtime: who speaks
 * when, for up to 8 people, every 10 ms. See [Nemotron] for the front end and speaker cache.
 */
class NemotronDiarizer(dir: File, threads: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads.coerceIn(1, 8))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val embed = env.createSession(File(dir, EMBED).absolutePath, opts)
    private val step = env.createSession(File(dir, STEP).absolutePath, opts)
    private val mel = Nemotron.Mel(readFloats(File(dir, MEL_FILTERS)))
    private val silence = readFloats(File(dir, SILENCE))

    /** Speaker probabilities, [frames x 8], and the number of 10 ms frames. */
    fun probabilities(audio: FloatArray, onProgress: (Float) -> Unit): Pair<FloatArray, Int> {
        val step = Stepper()
        step.advance(audio.size.toLong(), last = true, read = { from, count -> audio.copyOfRange(from, from + count) }, onProgress = onProgress)
        return step.probabilities() to Nemotron.frames(audio.size)
    }

    /**
     * Runs the model a chunk at a time, as far as the audio allows: the whole-file pass hands it
     * everything at once, and the pass that runs while recording hands it more as it comes in.
     * Both see the same chunks with the same audio around them, so they come to the same answer.
     */
    inner class Stepper {
        private val cache = Nemotron.SpeakerCache(silence)
        private var start = 0
        private val parts = ArrayList<FloatArray>()
        /** How many 10 ms frames have their speaker probabilities. */
        var framesDone = 0; private set

        /**
         * Runs every chunk that [samples] of audio is enough for; with [last], runs to the end.
         * [read] gives [count] samples from sample [from].
         */
        fun advance(samples: Long, last: Boolean, read: (Int, Int) -> FloatArray, onProgress: (Float) -> Unit = {}) {
            val n = samples.toInt()
            val frames = Nemotron.frames(n)
            val nEmbAll = (frames + Nemotron.SUB - 1) / Nemotron.SUB
            while (true) {
                val nEmb = if (last) nEmbAll else Int.MAX_VALUE
                if (start >= nEmbAll && last) break
                val end = minOf(start + Nemotron.CHUNK_LEN, nEmb)
                val right = minOf(end + Nemotron.RIGHT_CTX, nEmb)
                if (!last && right.toLong() * Nemotron.SUB * Nemotron.HOP + Nemotron.N_FFT / 2 > samples) break
                val nChunk = end - start
                val chunk = embedRange(read, n, start, right, frames)
                val cached = cache.all()
                val input = cached + chunk
                val t = input.size
                val buf = FloatBuffer.allocate(t * Nemotron.HIDDEN)
                input.forEach { buf.put(it) }
                buf.rewind()
                val logits = OnnxTensor.createTensor(env, buf, longArrayOf(1, t.toLong(), Nemotron.HIDDEN.toLong())).use { x ->
                    step.run(mapOf("embeds" to x)).use { r ->
                        val fb = (r.get(0) as OnnxTensor).floatBuffer
                        FloatArray(fb.remaining()).also { fb.get(it) }
                    }
                }
                // Average the 10 ms probabilities back to the network's 80 ms frames, for the cache.
                val pooled = ArrayList<FloatArray>(t)
                for (i in 0 until t) {
                    val p = FloatArray(Nemotron.N_SPK)
                    for (k in 0 until Nemotron.SUB) for (s in 0 until Nemotron.N_SPK) {
                        p[s] += Nemotron.sigmoid(logits[(i * Nemotron.SUB + k) * Nemotron.N_SPK + s])
                    }
                    for (s in 0 until Nemotron.N_SPK) p[s] /= Nemotron.SUB
                    pooled += p
                }
                cache.update(input, pooled, nChunk)
                val a = cached.size * Nemotron.SUB * Nemotron.N_SPK
                val b = (cached.size + nChunk) * Nemotron.SUB * Nemotron.N_SPK
                parts += FloatArray(b - a) { Nemotron.sigmoid(logits[a + it]) }
                framesDone += nChunk * Nemotron.SUB
                start = end
                if (last) onProgress(end.toFloat() / nEmbAll)
            }
        }

        /** Every probability so far, [framesDone x 8]. */
        fun probabilities(): FloatArray {
            val out = FloatArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) { p.copyInto(out, at); at += p.size }
            return out
        }
    }

    /** Network input frames [e0, e1), one for every 8 feature frames; reads only the audio they need. */
    private fun embedRange(read: (Int, Int) -> FloatArray, n: Int, e0: Int, e1: Int, frames: Int): List<FloatArray> {
        val f0 = e0 * Nemotron.SUB
        val f1 = minOf(e1 * Nemotron.SUB, frames)
        // Frame f looks at samples f * HOP - N_FFT / 2 up to N_FFT later, and one before for the pre-emphasis.
        val w0 = (f0 * Nemotron.HOP - Nemotron.N_FFT / 2 - 1).coerceIn(0, n)
        val w1 = ((f1 - 1) * Nemotron.HOP + Nemotron.N_FFT / 2).coerceIn(w0, n)
        val window = read(w0, w1 - w0)
        val feats = mel.features(window, f0, f1, w0, n)
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), longArrayOf(1, (f1 - f0).toLong(), Nemotron.N_MELS.toLong())).use { x ->
            embed.run(mapOf("features" to x)).use { r ->
                val fb = (r.get(0) as OnnxTensor).floatBuffer
                val count = fb.remaining() / Nemotron.HIDDEN
                List(count) { FloatArray(Nemotron.HIDDEN).also { e -> fb.get(e) } }
            }
        }
    }

    override fun close() {
        runCatching { embed.close() }
        runCatching { step.close() }
        runCatching { opts.close() }
    }

    companion object {
        const val STEP = "step_int8.onnx"
        const val EMBED = "embed.onnx"
        const val MEL_FILTERS = "mel_filters.bin"
        const val SILENCE = "silence_embeds.bin"

        private fun readFloats(f: File): FloatArray {
            val bytes = f.readBytes()
            val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(fb.remaining()).also { fb.get(it) }
        }
    }
}
