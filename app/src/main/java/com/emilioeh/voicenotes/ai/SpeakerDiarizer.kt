package com.emilioeh.voicenotes.ai

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Works out who spoke when, with sherpa-onnx (pyannote segmentation plus a speaker embedding model). */
class SpeakerDiarizer {

    class TooLong(msg: String) : Exception(msg)

    /**
     * Runs on a 16 kHz mono float32 little-endian PCM file. [speakers] is the number of people,
     * or 0 to let the model decide. Returns (start ms, end ms, speaker) turns.
     */
    fun run(
        dir: File,
        segmentationFile: String,
        embeddingFile: String,
        pcmPath: String,
        speakers: Int,
        threads: Int,
        onProgress: (Float) -> Unit,
    ): List<Triple<Long, Long, Int>> {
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
        AudioLevel.even(samples)
        val config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(File(dir, segmentationFile).absolutePath),
                numThreads = threads,
            ),
            embedding = SpeakerEmbeddingExtractorConfig(
                model = File(dir, embeddingFile).absolutePath,
                numThreads = threads,
            ),
            clustering = FastClusteringConfig(
                numClusters = if (speakers > 0) speakers else -1,
                threshold = THRESHOLD,
            ),
            minDurationOn = 0.3f,
            minDurationOff = 0.5f,
        )
        val sd = OfflineSpeakerDiarization(null, config)
        try {
            val result = sd.processWithCallback(samples, { done, total, _ ->
                if (total > 0) onProgress(done.toFloat() / total)
                0
            })
            return result.map { Triple((it.start * 1000).toLong(), (it.end * 1000).toLong(), it.speaker) }
                .sortedBy { it.first }
        } finally {
            sd.release()
        }
    }

    companion object {
        /** The whole recording has to sit in memory at once, so the limit follows the app's memory. */
        fun maxSamples(): Long {
            val rt = Runtime.getRuntime()
            val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
            return minOf(16000L * 60 * 180, (free * 0.5 / 4).toLong())
        }
        /**
         * Higher means fewer speakers when the count is left to the model. 1.1 was best for the
         * English CAM++ model on AMI meetings recorded by one distant microphone (.github/bench):
         * about 17 to 20% of talk time wrong, against 73% at the old 0.5, which split 4 people into ~100.
         */
        const val THRESHOLD = 1.1f
    }
}
