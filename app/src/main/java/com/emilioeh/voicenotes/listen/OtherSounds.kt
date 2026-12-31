package com.emilioeh.voicenotes.listen

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Gives way to other sounds: reading aloud pauses while the phone rings and for the whole call, and while a map
 * speaks or a message chimes, then goes on by itself. When another app starts to play for good (music, a video),
 * it stays paused; and music that was on pauses when reading starts, so two things never talk at once.
 */
class OtherSounds(private val app: VoiceNotesApp, private val listener: Listener) {
    private val audio = app.getSystemService(AudioManager::class.java)
    private var ours = false
    /** Paused by another sound that ends by itself, since [since]. */
    private var waiting = false
    private var since = 0L

    private val change = AudioManager.OnAudioFocusChangeListener { heard(it) }
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(change)
        .build()

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            listener.state.map { it.playing }.distinctUntilChanged().collect { playing ->
                runCatching { follow(playing) }.onFailure { android.util.Log.w("VoiceNotesListen", "other sounds: $it") }
            }
        }
    }

    private fun follow(playing: Boolean) {
        if (playing) {
            // Pressed play, or it's going on after a call: either way the wait is over.
            waiting = false
            if (!ours) ours = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else if (ours && !waiting) letGo()
    }

    private fun letGo() { ours = false; audio.abandonAudioFocusRequest(request) }

    /** What the phone says about other sounds. */
    internal fun heard(what: Int) {
        when (what) {
            AudioManager.AUDIOFOCUS_LOSS -> { waiting = false; if (listener.state.value.playing) listener.pause() else letGo() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (listener.state.value.playing) {
                waiting = true
                since = SystemClock.elapsedRealtime()
                listener.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (waiting) {
                waiting = false
                val away = SystemClock.elapsedRealtime() - since
                val s = listener.state.value
                // After a long call they've moved on; and nothing starts talking into a recording or over an answer.
                if (s.readId == null || s.playing || away > LONG_MS || RecordingService.state.value.active || app.asker.state.value.open) { letGo(); return }
                // From the start of the sentence, to pick up the thread.
                if (away > AGAIN_MS) listener.seek(s.sentence)
                listener.play()
            }
        }
    }

    private companion object {
        /** As long as the notification stays after a pause (see ListenService). */
        const val LONG_MS = 10 * 60 * 1000L
        const val AGAIN_MS = 5_000L
    }
}
