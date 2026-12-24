package com.emilioeh.voicenotes.ai

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/**
 * The quick first draft of the words while recording, from a streaming model (Nemotron Speech
 * Streaming) that hears the audio as it comes in. Not the transcript: Parakeet still writes that,
 * a piece at a time; this only shows the words sooner.
 */
class LiveTranscriber(dir: File, threads: Int) : AutoCloseable {
    /** One stretch of talk the model heard, between pauses. Times are from the start of the recording. */
    data class Utterance(val startMs: Long, val text: String, val words: List<Pair<Long, String>>, val done: Boolean)

    private val recognizer: OnlineRecognizer = try {
        OnlineRecognizer(
            null,
            OnlineRecognizerConfig(
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(dir, "encoder.int8.onnx").absolutePath,
                        decoder = File(dir, "decoder.int8.onnx").absolutePath,
                        joiner = File(dir, "joiner.int8.onnx").absolutePath,
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = threads,
                    provider = "cpu",
                ),
                // A pause of over a second ends a line; a line never runs past 20 seconds.
                endpointConfig = EndpointConfig(
                    rule1 = EndpointRule(false, 2.4f, 0.0f),
                    rule2 = EndpointRule(true, 2.0f, 0.0f),
                    rule3 = EndpointRule(false, 0.0f, 20.0f),
                ),
                enableEndpoint = true,
            ),
        )
    } catch (t: Throwable) {
        throw IllegalStateException("The live text model could not be loaded. Try deleting and downloading it again. (${t.message})")
    }
    private var stream: OnlineStream = recognizer.createStream()
    /** Samples fed so far, and where the current line started. */
    private var fed = 0L
    private var lineStart = 0L

    /** Feeds the next stretch of audio and returns the line being heard, plus a finished line if one ended. */
    fun accept(samples: FloatArray): List<Utterance> {
        stream.acceptWaveform(samples, RATE)
        fed += samples.size
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        val out = ArrayList<Utterance>(2)
        if (recognizer.isEndpoint(stream)) {
            val u = current(done = true)
            if (u.text.isNotBlank()) out += u
            recognizer.reset(stream)
            lineStart = fed
        }
        out += current(done = false)
        return out
    }

    /** Ends the last line, for when recording stops. */
    fun finish(): Utterance? {
        stream.inputFinished()
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return current(done = true).takeIf { it.text.isNotBlank() }
    }

    private fun current(done: Boolean): Utterance {
        val r = recognizer.getResult(stream)
        val startMs = lineStart * 1000 / RATE
        // Token times count from the start of the line; if they already count from the start of
        // the recording (they run past what's been heard), don't add the line's start again.
        val fedMs = fed * 1000 / RATE
        val last = r.timestamps.lastOrNull()?.let { (it * 1000).toLong() } ?: 0L
        val offset = if (startMs > 0 && startMs + last > fedMs + 2_000) 0L else startMs
        return Utterance(startMs, r.text.trim(), words(r.tokens, r.timestamps, offset, r.text), done)
    }

    override fun close() {
        runCatching { stream.release() }
        runCatching { recognizer.release() }
    }

    companion object {
        const val RATE = 16000

        /** Words with their start times, from tokens that begin a word with a space (or "▁"). */
        fun words(tokens: Array<String>, times: FloatArray, offsetMs: Long, text: String): List<Pair<Long, String>> {
            if (tokens.isEmpty() || times.size != tokens.size) {
                return text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { offsetMs to it }
            }
            val out = ArrayList<Pair<Long, String>>()
            val sb = StringBuilder()
            var at = offsetMs
            for (i in tokens.indices) {
                val t = tokens[i]
                val starts = t.startsWith("▁") || t.startsWith(" ")
                if (starts && sb.isNotEmpty()) { out += at to sb.toString(); sb.clear() }
                if (sb.isEmpty()) at = offsetMs + (times[i] * 1000).toLong()
                sb.append(t.replace("▁", "").trim())
            }
            if (sb.isNotEmpty()) out += at to sb.toString()
            return out.filter { it.second.isNotBlank() }
        }
    }
}
