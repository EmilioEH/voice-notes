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
        val frames = Nemotron.frames(audio.size)
        val nEmb = (frames + Nemotron.SUB - 1) / Nemotron.SUB
        val cache = Nemotron.SpeakerCache(silence)
        val out = FloatArray(nEmb * Nemotron.SUB * Nemotron.N_SPK)
        var written = 0
        var start = 0
        while (start < nEmb) {
            val end = minOf(start + Nemotron.CHUNK_LEN, nEmb)
            val nChunk = end - start
            val chunk = embedRange(audio, start, minOf(end + Nemotron.RIGHT_CTX, nEmb), frames)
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
            for (i in a until b) out[written++] = Nemotron.sigmoid(logits[i])
            start = end
            onProgress(end.toFloat() / nEmb)
        }
        return out to frames
    }

    /** Network input frames [e0, e1), one for every 8 feature frames. */
    private fun embedRange(audio: FloatArray, e0: Int, e1: Int, frames: Int): List<FloatArray> {
        val f0 = e0 * Nemotron.SUB
        val f1 = minOf(e1 * Nemotron.SUB, frames)
        val feats = mel.features(audio, f0, f1)
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), longArrayOf(1, (f1 - f0).toLong(), Nemotron.N_MELS.toLong())).use { x ->
            embed.run(mapOf("features" to x)).use { r ->
                val fb = (r.get(0) as OnnxTensor).floatBuffer
                val n = fb.remaining() / Nemotron.HIDDEN
                List(n) { FloatArray(Nemotron.HIDDEN).also { e -> fb.get(e) } }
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
