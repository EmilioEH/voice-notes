package com.emilioeh.voicenotes.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns any audio (or video) file Android can play into raw 16 kHz mono float32 PCM,
 * the input format whisper.cpp expects. The PCM goes to a file so long recordings
 * never sit in the Java heap.
 */
object AudioDecoder {

    class DecodeCancelled : Exception("cancelled")

    /** Returns the decoded duration in milliseconds. */
    fun decodeToPcm(
        input: File,
        output: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): Long {
        output.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(output), 1 shl 16).use { out ->
            val writer = FloatWriter(out)
            if (!tryDecodeWav(input, writer, isCancelled, onProgress)) {
                decodeWithMediaCodec(input, writer, isCancelled, onProgress)
            }
            writer.flush()
            return writer.samples * 1000 / TARGET_RATE
        }
    }

    const val TARGET_RATE = 16000

    // ---------- fast path: plain PCM WAV (what this app records) ----------

    private fun tryDecodeWav(input: File, writer: FloatWriter, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): Boolean {
        RandomAccessFile(input, "r").use { raf ->
            if (raf.length() < 44) return false
            val head = ByteArray(12)
            raf.readFully(head)
            if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return false

            var format = -1; var channels = 0; var rate = 0; var bits = 0
            var dataStart = -1L; var dataLen = 0L
            val chunk = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(chunk)
                val bb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                val id = String(chunk, 0, 4)
                val size = bb.getInt(4).toLong() and 0xFFFFFFFFL
                if (id == "fmt ") {
                    val fmt = ByteArray(minOf(size, 40L).toInt())
                    raf.readFully(fmt)
                    val fb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    format = fb.getShort(0).toInt() and 0xFFFF
                    channels = fb.getShort(2).toInt()
                    rate = fb.getInt(4)
                    bits = fb.getShort(14).toInt()
                    if (format == 0xFFFE && fmt.size >= 26) format = fb.getShort(24).toInt() and 0xFFFF
                    raf.seek(raf.filePointer + (size - fmt.size) + (size and 1))
                } else if (id == "data") {
                    dataStart = raf.filePointer
                    // Recorders that were interrupted may leave size 0; use the rest of the file.
                    dataLen = if (size == 0L || dataStart + size > raf.length()) raf.length() - dataStart else size
                    break
                } else {
                    raf.seek(raf.filePointer + size + (size and 1))
                }
            }
            val pcm16 = format == 1 && bits == 16
            val float32 = format == 3 && bits == 32
            if (dataStart < 0 || channels <= 0 || rate <= 0 || !(pcm16 || float32)) return false

            raf.seek(dataStart)
            val resampler = Resampler(rate, TARGET_RATE) { writer.write(it) }
            val frameBytes = channels * bits / 8
            val buf = ByteArray(frameBytes * 8192)
            var remaining = dataLen - (dataLen % frameBytes)
            var done = 0L
            while (remaining > 0) {
                if (isCancelled()) throw DecodeCancelled()
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n <= 0) break
                val bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                val frames = n / frameBytes
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += if (pcm16) bb.getShort().toFloat() / 32768f else bb.getFloat()
                    }
                    resampler.push(sum / channels)
                }
                remaining -= n
                done += n
                onProgress(done.toFloat() / dataLen)
            }
            resampler.finish()
            return true
        }
    }

    // ---------- general path: MediaExtractor + MediaCodec (MP3, M4A, AAC, OGG, FLAC, video...) ----------

    private fun decodeWithMediaCodec(input: File, writer: FloatWriter, isCancelled: () -> Boolean, onProgress: (Float) -> Unit) {
        val extractor = MediaExtractor()
        extractor.setDataSource(input.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: run {
            extractor.release()
            throw IllegalArgumentException("This file has no audio track")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        var channels = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
        var rate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44100)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var resampler = Resampler(rate, TARGET_RATE) { writer.write(it) }

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (isCancelled()) throw DecodeCancelled()
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        channels = of.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                        val newRate = of.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, rate)
                        encoding = of.getIntegerOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        if (newRate != rate) {
                            resampler.finish()
                            rate = newRate
                            resampler = Resampler(rate, TARGET_RATE) { writer.write(it) }
                        }
                    }
                    outIndex >= 0 -> {
                        val buf = codec.getOutputBuffer(outIndex)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val bb = buf.slice().order(ByteOrder.nativeOrder())
                        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val frames = bb.remaining() / 4 / channels
                            for (f in 0 until frames) {
                                var sum = 0f
                                for (c in 0 until channels) sum += bb.getFloat()
                                resampler.push(sum / channels)
                            }
                        } else {
                            val frames = bb.remaining() / 2 / channels
                            for (f in 0 until frames) {
                                var sum = 0f
                                for (c in 0 until channels) sum += bb.getShort() / 32768f
                                resampler.push(sum / channels)
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (durationUs > 0) onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            resampler.finish()
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default

    private class FloatWriter(private val out: OutputStream) {
        private val buf = ByteBuffer.allocate(4 * 8192).order(ByteOrder.LITTLE_ENDIAN)
        var samples = 0L
            private set

        fun write(v: Float) {
            if (!buf.hasRemaining()) flushBuf()
            buf.putFloat(v)
            samples++
        }

        private fun flushBuf() {
            out.write(buf.array(), 0, buf.position())
            buf.clear()
        }

        fun flush() {
            flushBuf()
            out.flush()
        }
    }
}

/**
 * Streaming resampler. Downsampling averages the input samples that fall into each
 * output sample (a box filter, which removes most aliasing for speech); upsampling
 * interpolates linearly.
 */
class Resampler(inRate: Int, private val outRate: Int, private val emit: (Float) -> Unit) {
    private val step = inRate.toDouble() / outRate
    private val passthrough = inRate == outRate

    // downsampling state
    private var sum = 0.0
    private var count = 0
    private var inCount = 0L
    private var nextBoundary = step

    // upsampling state
    private var prev = 0f
    private var havePrev = false
    private var outPos = 0.0   // position of next output sample, in input-sample units

    fun push(x: Float) {
        when {
            passthrough -> emit(x)
            step > 1.0 -> {
                sum += x
                count++
                inCount++
                if (inCount >= nextBoundary) {
                    emit((sum / count).toFloat())
                    sum = 0.0
                    count = 0
                    nextBoundary += step
                }
            }
            else -> {
                if (!havePrev) {
                    prev = x
                    havePrev = true
                    emit(x)
                    outPos = step
                    return
                }
                // input samples prev (at index 0) and x (at index 1)
                while (outPos <= 1.0) {
                    emit((prev + (x - prev) * outPos).toFloat())
                    outPos += step
                }
                outPos -= 1.0
                prev = x
            }
        }
    }

    fun finish() {
        if (!passthrough && step > 1.0 && count > 0) {
            emit((sum / count).toFloat())
            sum = 0.0
            count = 0
        }
    }
}
