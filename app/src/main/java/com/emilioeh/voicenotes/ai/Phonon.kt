package com.emilioeh.voicenotes.ai

import android.system.Os
import com.emilioeh.voicenotes.listen.Voices
import java.io.File

/** Takes in speech as it's made. False stops it. Called on the thread that asked for the sentence. */
fun interface PhononListener {
    fun onAudio(samples: FloatArray): Boolean
}

/** Phonon's engine, built from app/src/main/rust/phonon. */
object PhononNative {
    init { System.loadLibrary("vox_phonon") }

    external fun nativeOpen(dir: String): Long
    external fun nativeAddVoice(handle: Long, name: String, path: String): Boolean
    external fun nativeSampleRate(handle: Long): Int
    /** 1 when the sentence is whole, 0 when it was stopped, -1 when it failed. */
    external fun nativeSpeak(handle: Long, text: String, voice: String, pace: Float, temperature: Float, seed: Long, listener: PhononListener): Int
    external fun nativeStop(handle: Long)
    /** Why the last call on this thread failed; empty when it didn't. */
    external fun nativeWhy(): String
    external fun nativeFree(handle: Long)
}

/**
 * Phonon, the voice that reads aloud: a small model (31M) that makes speech on the phone's processor.
 * One sentence at a time, from one thread; [stop] may come from any.
 */
class Phonon private constructor(private val handle: Long, private val dir: File) {
    val sampleRate: Int = PhononNative.nativeSampleRate(handle)

    /**
     * Speaks [text] with [voice] (an id from [com.emilioeh.voicenotes.listen.Voices]). [pace] runs from -0.4
     * (quick) to 0.5 (slow), and [freely] is how much it varies its delivery. Returns false when it was stopped before the sentence was whole.
     */
    fun speak(text: String, voice: String, pace: Float = 0f, freely: Float = TEMPERATURE, listener: PhononListener): Boolean {
        if (!PhononNative.nativeAddVoice(handle, voice, (Voices.byId(voice)?.file ?: File(dir, voiceFile(voice))).path)) error(PhononNative.nativeWhy())
        val whole = PhononNative.nativeSpeak(handle, text, voice, pace, freely, SEED, listener)
        if (whole < 0) error(PhononNative.nativeWhy())
        return whole > 0
    }

    fun stop() = PhononNative.nativeStop(handle)

    fun free() = PhononNative.nativeFree(handle)

    companion object {
        /** How much it varies its delivery; the maker's own setting. */
        const val TEMPERATURE = 0.3f
        /** The same sentence always sounds the same. */
        private const val SEED = 7L

        fun voiceFile(voice: String) = "voices/$voice.safetensors"

        /** Loads the model in [dir], to work on [threads] cores. Throws with the reason when it can't. */
        fun open(dir: File, threads: Int): Phonon {
            // The engine reads this once, the first time it's used.
            Os.setenv("RAYON_NUM_THREADS", threads.toString(), true)
            val h = PhononNative.nativeOpen(dir.path)
            if (h == 0L) error(PhononNative.nativeWhy())
            return Phonon(h, dir)
        }
    }
}
