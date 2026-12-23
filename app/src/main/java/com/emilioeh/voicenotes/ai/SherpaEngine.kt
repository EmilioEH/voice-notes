package com.emilioeh.voicenotes.ai

import com.emilioeh.voicenotes.data.Segment
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Runs NeMo transducer models (Parakeet) with sherpa-onnx.
 *
 * Parakeet reads a whole clip at once, so long recordings are cut into pieces of about
 * 20 to 30 seconds at the quietest moment near each cut, which keeps words whole and memory low.
 * Each piece is brought up to a steady speech level first (see [AudioLevel]).
 */
class SherpaEngine {
    private var recognizer: OfflineRecognizer? = null
    private var loadedKey: String? = null
    @Volatile private var aborted = false

    @Synchronized
    fun load(dir: File, encoder: String, decoder: String, joiner: String, tokens: String, threads: Int) {
        val key = "${dir.absolutePath}|$threads"
        if (recognizer != null && loadedKey == key) return
        release()
        val config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = File(dir, encoder).absolutePath,
                    decoder = File(dir, decoder).absolutePath,
                    joiner = File(dir, joiner).absolutePath,
                ),
                tokens = File(dir, tokens).absolutePath,
                modelType = "nemo_transducer",
                numThreads = threads,
                provider = "cpu",
            ),
        )
        recognizer = try {
            OfflineRecognizer(null, config)
        } catch (t: Throwable) {
            throw IllegalStateException(
                "The speech model could not be loaded. It may be damaged; try deleting and downloading it again. (${t.message})",
            )
        }
        loadedKey = key
    }

    /**
     * Transcribes a 16 kHz mono float32 little-endian PCM file. Returns the segments,
     * or null if stopped.
     */
    fun transcribe(
        pcmPath: String,
        progressCb: (Int) -> Unit,
        segmentCb: (Segment) -> Unit,
    ): List<Segment>? {
        val rec = recognizer ?: error("No speech model loaded")
        aborted = false
        val segments = mutableListOf<Segment>()
        RandomAccessFile(pcmPath, "r").use { raf ->
            val total = raf.length() / 4
            if (total == 0L) return emptyList()
            val cuts = chunkBounds(raf, total)
            for (i in 0 until cuts.size - 1) {
                if (aborted) return null
                val from = cuts[i]
                val to = cuts[i + 1]
                val samples = readFloats(raf, from, (to - from).toInt())
                for (s in decodePiece(samples, from, to).segments) {
                    segments += s
                    segmentCb(s)
                }
                progressCb(((i + 1) * 100L / (cuts.size - 1)).toInt())
            }
        }
        return if (aborted) null else segments
    }

    /** What one piece of audio came to: its sentences, and each word with the time it starts. */
    data class Piece(val segments: List<Segment>, val words: List<Pair<Long, String>>)

    /**
     * Transcribes one piece, the audio from sample [from] to [to] of the recording ([samples] holds
     * just that stretch, untouched; it's evened out here, as the whole-file pass does).
     */
    fun decodePiece(samples: FloatArray, from: Long, to: Long): Piece {
        val rec = recognizer ?: error("No speech model loaded")
        AudioLevel.even(samples)
        val stream = rec.createStream()
        try {
            stream.acceptWaveform(samples, RATE)
            rec.decode(stream)
            val result = rec.getResult(stream)
            val offsetMs = from * 1000 / RATE
            val endMs = to * 1000 / RATE
            return Piece(toSegments(result, offsetMs, endMs), toWords(result, offsetMs))
        } finally {
            stream.release()
        }
    }

    fun abort() {
        aborted = true
    }

    @Synchronized
    fun release() {
        recognizer?.release()
        recognizer = null
        loadedKey = null
    }

    // ---------------------------------------------------------------- helpers

    /** Sample positions where the audio is cut, including 0 and the end. */
    private fun chunkBounds(raf: RandomAccessFile, total: Long): List<Long> {
        val frame = PieceCuts.FRAME
        val frames = ((total + frame - 1) / frame).toInt()
        val energy = FloatArray(frames)
        raf.seek(0)
        val bytes = ByteArray(frame * 4 * 50)
        var f = 0
        var acc = 0.0
        var inFrame = 0
        while (true) {
            val n = raf.read(bytes)
            if (n <= 0) break
            val fb = ByteBuffer.wrap(bytes, 0, n - n % 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            while (fb.hasRemaining()) {
                val v = fb.get()
                acc += v * v
                if (++inFrame == frame) {
                    if (f < frames) energy[f++] = sqrt(acc / frame).toFloat()
                    acc = 0.0; inFrame = 0
                }
            }
        }
        if (inFrame > 0 && f < frames) energy[f] = sqrt(acc / inFrame).toFloat()

        return PieceCuts.all(energy, total)
    }

    private fun readFloats(raf: RandomAccessFile, from: Long, count: Int): FloatArray {
        val bytes = ByteArray(count * 4)
        raf.seek(from * 4)
        raf.readFully(bytes)
        val out = FloatArray(count)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    /** Each word of a piece's result with the time it starts (tokens that begin with a space start a word). */
    private fun toWords(r: OfflineRecognizerResult, offsetMs: Long): List<Pair<Long, String>> {
        val tokens = r.tokens
        val times = r.timestamps
        if (tokens.isEmpty() || times.size != tokens.size) {
            return r.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { offsetMs to it }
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

    /** Splits a piece's result into sentences using the token times. */
    private fun toSegments(r: OfflineRecognizerResult, offsetMs: Long, endMs: Long): List<Segment> {
        val text = r.text.trim()
        if (text.isEmpty()) return emptyList()
        val tokens = r.tokens
        val times = r.timestamps
        if (tokens.isEmpty() || times.size != tokens.size) return listOf(Segment(offsetMs, endMs, text))

        val out = mutableListOf<Segment>()
        val sb = StringBuilder()
        var startIdx = 0
        for (i in tokens.indices) {
            if (sb.isEmpty()) startIdx = i
            sb.append(tokens[i].replace('▁', ' '))
            val t = tokens[i].trim()
            val endsSentence = t.endsWith(".") || t.endsWith("?") || t.endsWith("!")
            val words = sb.trim().split(' ').size
            if ((endsSentence && words >= 3) || words >= 40 || i == tokens.lastIndex) {
                val s = sb.toString().replace(Regex("\\s+"), " ").trim()
                if (s.isNotEmpty()) {
                    val start = offsetMs + (times[startIdx] * 1000).toLong()
                    val end = if (i + 1 < times.size) offsetMs + (times[i + 1] * 1000).toLong() else endMs
                    out += Segment(start, end.coerceAtLeast(start), s)
                }
                sb.clear()
            }
        }
        return out
    }

    private companion object {
        const val RATE = 16000
    }
}
