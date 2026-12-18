package com.emilioeh.voicenotes.ai

import java.io.Closeable

/**
 * EmbeddingGemma 2 through llama.cpp. Vectors are cut to [DIMS] values and made length 1, so a dot
 * product is the cosine similarity. Used for connections: matching the ideas behind key points.
 */
class GemmaEmbedder(path: String, threads: Int = 4) : Closeable {
    private var handle: Long = EmbedNative.nativeEmbedLoad(path, threads)

    init {
        check(handle != 0L) { "The connections model could not be loaded. It may be damaged or not fully downloaded." }
    }

    /**
     * Vectors for short labels and phrases compared with each other (both sides the same kind). The
     * connections bench ranked linked ideas best with the sentence similarity prompt.
     */
    fun similarity(texts: List<String>): List<FloatArray> = embed(texts.map { similarityPrompt(it) })

    @Synchronized
    fun embed(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        val h = handle
        check(h != 0L) { "The connections model is closed" }
        val out = ArrayList<FloatArray>(texts.size)
        for (chunk in texts.chunked(BATCH)) {
            val flat = EmbedNative.nativeEmbed(h, chunk.map { it.toByteArray(Charsets.UTF_8) }.toTypedArray(), DIMS)
                ?: error(EmbedNative.nativeEmbedLastError(h))
            for (i in chunk.indices) out += flat.copyOfRange(i * DIMS, (i + 1) * DIMS)
        }
        return out
    }

    fun abort() {
        val h = handle
        if (h != 0L) EmbedNative.nativeEmbedAbort(h)
    }

    @Synchronized
    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) EmbedNative.nativeEmbedFree(h)
    }

    companion object {
        /** EmbeddingGemma is trained so its first 256 values work on their own. */
        const val DIMS = 256
        private const val BATCH = 64

        fun similarityPrompt(text: String) = "task: sentence similarity | query: ${text.trim()}"
    }
}
