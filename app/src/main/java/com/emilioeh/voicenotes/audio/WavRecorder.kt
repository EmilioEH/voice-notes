package com.emilioeh.voicenotes.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Records 16 kHz mono 16-bit PCM straight into a WAV file. 16 kHz is exactly what
 * Whisper uses, so recordings need no conversion before transcription.
 */
class WavRecorder(private val file: File) {

    @Volatile var paused = false
    @Volatile var level = 0f          // 0..1, for the level meter
        private set
    @Volatile var recordedSamples = 0L
        private set
    @Volatile var error: String? = null
        private set

    @Volatile private var running = false
    private var worker: Thread? = null

    @SuppressLint("MissingPermission") // checked by the caller before starting
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, SAMPLE_RATE / 5 * 2) // at least 200 ms
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufSize * 2,
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("The microphone could not be opened")
        }

        running = true
        worker = thread(name = "wav-recorder") {
            val raf = RandomAccessFile(file, "rw")
            try {
                raf.setLength(0)
                raf.write(wavHeader(0))
                val shorts = ShortArray(bufSize / 2)
                val bytes = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                record.startRecording()
                while (running) {
                    val n = record.read(shorts, 0, shorts.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) sum += shorts[i].toDouble() * shorts[i]
                    level = (sqrt(sum / n) / 6000.0).toFloat().coerceIn(0f, 1f)
                    if (paused) continue
                    bytes.clear()
                    for (i in 0 until n) bytes.putShort(shorts[i])
                    raf.write(bytes.array(), 0, n * 2)
                    recordedSamples += n
                }
            } catch (t: Throwable) {
                error = t.message ?: t.toString()
            } finally {
                runCatching { record.stop() }
                record.release()
                runCatching {
                    raf.seek(0)
                    raf.write(wavHeader(recordedSamples * 2))
                }
                raf.close()
            }
        }
    }

    /** Stops recording and finalizes the WAV header. Blocks until the file is complete. */
    fun stop() {
        running = false
        worker?.join(5000)
        worker = null
    }

    val durationMs: Long get() = recordedSamples * 1000 / SAMPLE_RATE

    companion object {
        const val SAMPLE_RATE = 16000

        fun wavHeader(dataBytes: Long): ByteArray {
            val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            val dataSize = dataBytes.coerceAtMost(0xFFFFFFFFL - 36).toInt()
            b.put("RIFF".toByteArray()); b.putInt(36 + dataSize)
            b.put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()); b.putInt(16)
            b.putShort(1)                 // PCM
            b.putShort(1)                 // mono
            b.putInt(SAMPLE_RATE)
            b.putInt(SAMPLE_RATE * 2)     // byte rate
            b.putShort(2)                 // block align
            b.putShort(16)                // bits per sample
            b.put("data".toByteArray()); b.putInt(dataSize)
            return b.array()
        }
    }
}
