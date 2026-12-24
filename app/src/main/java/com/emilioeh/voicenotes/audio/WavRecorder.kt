package com.emilioeh.voicenotes.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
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
 *
 * With Bluetooth earbuds connected, it records from the earbuds' mic (see [EarbudsMic]), which is
 * next to the mouth and out of the wind and the pocket. If the earbuds disconnect or Android won't
 * route their mic, it goes on with the phone's mic without a gap. [mic] says which one is in use.
 */
class WavRecorder(private val file: File, context: Context? = null) {

    @Volatile var paused = false
    @Volatile var level = 0f          // 0..1, for the level meter
        private set
    @Volatile var recordedSamples = 0L
        private set
    @Volatile var error: String? = null
        private set
    /** The mic being recorded from, for the recorder screen: the earbuds' name or "Phone mic". */
    @Volatile var mic: String = EarbudsMic.PHONE
        private set
    /** Gets each stretch of audio as it's written to the file (on the recording thread; keep it quick). */
    @Volatile var onAudio: ((ShortArray, Int) -> Unit)? = null

    /** A switch asked for from the recorder screen: true for the earbuds, false for the phone's mic. */
    @Volatile private var wantEarbuds: Boolean? = null

    /** Moves the recording to the earbuds' mic ([earbuds] true) or the phone's, without stopping it. */
    fun useEarbuds(earbuds: Boolean) { wantEarbuds = earbuds }

    @Volatile private var running = false
    private var worker: Thread? = null
    private val audio: AudioManager? = context?.getSystemService(AudioManager::class.java)
    private var earbuds: AudioDeviceInfo? = null

    private val bufSize: Int by lazy {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        maxOf(minBuf, SAMPLE_RATE / 5 * 2) // at least 200 ms
    }

    @SuppressLint("MissingPermission") // checked by the caller before starting
    private fun open(source: Int, device: AudioDeviceInfo?): AudioRecord? {
        val record = runCatching {
            AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize * 2)
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        if (device != null) record.setPreferredDevice(device)
        return record
    }

    /** Opens the earbuds' mic when there are earbuds, else the phone's. */
    private fun openBest(): AudioRecord? {
        val am = audio
        val buds = am?.let { EarbudsMic.connect(it) }
        if (buds != null) {
            val r = open(MediaRecorder.AudioSource.MIC, buds)
            if (r != null) {
                earbuds = buds
                mic = EarbudsMic.label(buds)
                return r
            }
            EarbudsMic.release(am)
        }
        earbuds = null
        mic = EarbudsMic.PHONE
        return open(MediaRecorder.AudioSource.MIC, null)
    }

    /** Back to the phone's mic, after the earbuds went away. */
    private fun openPhone(): AudioRecord? {
        audio?.let { EarbudsMic.release(it) }
        earbuds = null
        mic = EarbudsMic.PHONE
        return open(MediaRecorder.AudioSource.MIC, null)
    }

    /** What the recording really hears from, once Android has routed it. */
    private fun routedLabel(r: AudioRecord): String? = runCatching { r.routedDevice }.getOrNull()?.let { EarbudsMic.label(it) }

    fun start() {
        val first = openBest() ?: run {
            audio?.let { EarbudsMic.release(it) }
            throw IllegalStateException("The microphone could not be opened")
        }

        running = true
        worker = thread(name = "wav-recorder") {
            var record: AudioRecord = first
            val raf = RandomAccessFile(file, "rw")
            try {
                raf.setLength(0)
                raf.write(wavHeader(0))
                // Read a tenth of a second at a time (the mic's own buffer stays bigger), so live text
                // hears each word sooner.
                val shorts = ShortArray(minOf(bufSize / 2, READ_SAMPLES))
                val bytes = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                record.startRecording()
                var startedAt = System.currentTimeMillis()
                var checkedRoute = earbuds == null
                var failures = 0
                while (running) {
                    wantEarbuds?.let { want ->
                        wantEarbuds = null
                        if (want != (earbuds != null)) {
                            // Asked for the other mic: close this one and open that, a moment's gap at most.
                            runCatching { record.stop() }
                            record.release()
                            record = (if (want) openBest() else openPhone()) ?: openPhone()
                                ?: throw IllegalStateException("The microphone stopped working")
                            record.startRecording()
                            startedAt = System.currentTimeMillis()
                            checkedRoute = earbuds == null
                            failures = 0
                        }
                    }
                    val n = record.read(shorts, 0, shorts.size)
                    if (n < 0) {
                        // The mic went away (earbuds out of range or switched off): carry on with the phone's.
                        if (++failures >= 2) {
                            runCatching { record.stop() }
                            record.release()
                            record = openPhone() ?: throw IllegalStateException("The microphone stopped working")
                            record.startRecording()
                            failures = 0
                            checkedRoute = true
                        } else Thread.sleep(20)
                        continue
                    }
                    failures = 0
                    if (n == 0) continue
                    if (!checkedRoute && System.currentTimeMillis() - startedAt > ROUTE_CHECK_MS) {
                        // Some phones keep recording from their own mic even when asked for the earbuds.
                        // Say so instead of claiming the earbuds, and give the earbuds back to music.
                        checkedRoute = true
                        if (routedLabel(record) == EarbudsMic.PHONE) {
                            audio?.let { EarbudsMic.release(it) }
                            earbuds = null
                            mic = EarbudsMic.PHONE
                        }
                    }
                    if (earbuds != null && routedLabel(record) == EarbudsMic.PHONE && checkedRoute) {
                        // Earbuds disconnected and Android moved the recording to the phone by itself.
                        audio?.let { EarbudsMic.release(it) }
                        earbuds = null
                        mic = EarbudsMic.PHONE
                    }
                    var sum = 0.0
                    for (i in 0 until n) sum += shorts[i].toDouble() * shorts[i]
                    level = (sqrt(sum / n) / 6000.0).toFloat().coerceIn(0f, 1f)
                    if (paused) continue
                    bytes.clear()
                    for (i in 0 until n) bytes.putShort(shorts[i])
                    raf.write(bytes.array(), 0, n * 2)
                    recordedSamples += n
                    onAudio?.let { cb -> runCatching { cb(shorts, n) } }
                }
            } catch (t: Throwable) {
                error = t.message ?: t.toString()
            } finally {
                runCatching { record.stop() }
                record.release()
                audio?.let { EarbudsMic.release(it) }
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
        /** 100 ms: how much sound each read hands on. */
        const val READ_SAMPLES = SAMPLE_RATE / 10
        /** How long Android gets to move the recording to the earbuds before we check. */
        private const val ROUTE_CHECK_MS = 1500L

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
