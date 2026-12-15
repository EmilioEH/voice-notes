package com.emilioeh.voicenotes.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * Turns passages and questions into meaning vectors with Snowflake's Arctic Embed M v1.5 (ONNX, int8),
 * on the phone with ONNX Runtime. Passages and questions that mean the same thing get vectors
 * that point the same way, so a search compares directions instead of words.
 */
class Embedder(dir: File, threads: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads.coerceIn(1, 8))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val session = env.createSession(File(dir, MODEL).absolutePath, opts)
    private val tokenizer = File(dir, VOCAB).bufferedReader().useLines { WordPiece.load(it) }
    private val inputs = session.inputNames

    /** One unit-length vector per passage. */
    fun passages(texts: List<String>, maxTokens: Int = PASSAGE_TOKENS): List<FloatArray> = run(texts, maxTokens)

    /** The vector for a search question (the model wants its question prefix). */
    fun query(text: String): FloatArray = run(listOf(QUERY_PREFIX + text), QUERY_TOKENS).first()

    /** Token count of [text] as the model sees it, without the two markers around it. */
    fun tokenCount(text: String): Int = tokenizer.encode(text, Int.MAX_VALUE).size - 2

    private fun run(texts: List<String>, maxTokens: Int): List<FloatArray> {
        val encoded = texts.map { tokenizer.encode(it, maxTokens) }
        val out = arrayOfNulls<FloatArray>(texts.size)
        // Similar lengths go together, so little of each batch is padding.
        val order = encoded.indices.sortedBy { encoded[it].size }
        for (batch in order.chunked(BATCH)) {
            val len = batch.maxOf { encoded[it].size }
            val n = batch.size
            val ids = LongBuffer.allocate(n * len)
            val mask = LongBuffer.allocate(n * len)
            for (i in batch) {
                val e = encoded[i]
                for (t in 0 until len) {
                    ids.put(if (t < e.size) e[t].toLong() else 0L)
                    mask.put(if (t < e.size) 1L else 0L)
                }
            }
            ids.rewind(); mask.rewind()
            val shape = longArrayOf(n.toLong(), len.toLong())
            val tensors = LinkedHashMap<String, OnnxTensor>()
            try {
                tensors["input_ids"] = OnnxTensor.createTensor(env, ids, shape)
                tensors["attention_mask"] = OnnxTensor.createTensor(env, mask, shape)
                if ("token_type_ids" in inputs) tensors["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.allocate(n * len), shape)
                session.run(tensors.filterKeys { it in inputs }).use { r ->
                    val t = r.get(0) as OnnxTensor
                    val dims = t.info.shape
                    val fb = t.floatBuffer
                    val hidden = dims.last().toInt()
                    batch.forEachIndexed { b, i ->
                        // Last hidden states [n, len, hidden]: the [CLS] position stands for the whole passage.
                        val at = if (dims.size == 3) b * len * hidden else b * hidden
                        val v = FloatArray(hidden)
                        fb.position(at)
                        fb.get(v)
                        out[i] = normalize(v)
                    }
                }
            } finally {
                tensors.values.forEach { it.close() }
            }
        }
        return out.map { it!! }
    }

    override fun close() {
        runCatching { session.close() }
        runCatching { opts.close() }
    }

    companion object {
        const val MODEL = "onnx/model_int8.onnx"
        const val VOCAB = "vocab.txt"
        const val QUERY_PREFIX = "Represent this sentence for searching relevant passages: "
        const val PASSAGE_TOKENS = 512
        const val QUERY_TOKENS = 128
        private const val BATCH = 8

        fun normalize(v: FloatArray): FloatArray {
            var s = 0.0
            for (x in v) s += x * x
            val n = sqrt(s).toFloat()
            if (n > 0f) for (i in v.indices) v[i] /= n
            return v
        }
    }
}
