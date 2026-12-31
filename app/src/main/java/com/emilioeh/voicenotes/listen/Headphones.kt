package com.emilioeh.voicenotes.listen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Taps on headphones, while a piece is open for listening: one pauses or plays, two highlight the line just
 * heard (a soft tick says it's kept), three go back 15 seconds. Wireless earbuds mostly count the taps
 * themselves and send play, next or previous; a wired button only says it was pressed, so those are counted
 * here. Listening also pauses when the headphones come off the phone, rather than going on out loud.
 */
class Headphones(private val app: VoiceNotesApp, private val listener: Listener) {
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var presses = 0
    private val counted = Runnable { val n = presses; presses = 0; tapped(n) }

    private var listening = false
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) listener.pause() }
    }

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            listener.state.map { Triple(it.readId, it.title, it.playing) }.distinctUntilChanged().collect { (id, title, playing) ->
                runCatching { follow(id, title, playing) }.onFailure { android.util.Log.w("VoiceNotesListen", "headphones: $it") }
            }
        }
    }

    /** Tells the phone what's open here, so taps come to this app while it's the one last heard. */
    private fun follow(id: String?, title: String, playing: Boolean) {
        if (id != null || session != null) {
            val s = session ?: MediaSession(app, "Vox Motif").also { it.setCallback(callback, main); session = it }
            s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
            s.setPlaybackState(
                PlaybackState.Builder().setActions(ACTIONS)
                    .setState(if (id == null) PlaybackState.STATE_NONE else if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build(),
            )
            s.isActive = id != null
        }
        if (playing != listening) {
            listening = playing
            if (playing) ContextCompat.registerReceiver(app, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            else app.unregisterReceiver(unplugged)
        }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(intent: Intent): Boolean {
            val e = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            return e != null && key(e) || super.onMediaButtonEvent(intent)
        }
        // From a watch, a car or the assistant, which ask by name.
        override fun onPlay() = playOnly()
        override fun onPause() = listener.pause()
        override fun onStop() = listener.pause()
        override fun onSkipToNext() = tapped(2)
        override fun onSkipToPrevious() = tapped(3)
        override fun onRewind() = tapped(3)
    }

    /** One press or tap, as the headphones sent it. Returns whether it means anything here. */
    internal fun key(e: KeyEvent): Boolean {
        val pressed = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        when (e.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (pressed) {
                presses++
                main.removeCallbacks(counted)
                main.postDelayed(counted, BETWEEN_MS)
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (pressed) playOnly()
            // Also what earbuds send when they're taken out.
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> if (pressed) listener.pause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (pressed) tapped(2)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> if (pressed) tapped(3)
            else -> return false
        }
        return true
    }

    private fun playOnly() { if (!listener.state.value.playing) tapped(1) }

    /** [n] taps in a row. */
    private fun tapped(n: Int) {
        val s = listener.state.value
        val id = s.readId ?: return
        // The mic is on: nothing should start talking, or tick, into a recording.
        if (RecordingService.state.value.active) return
        if (s.trying != null) { listener.stopTrying(); return }
        val ask = app.asker.state.value
        if (ask.open && ask.shown) {
            // One tap ends a spoken question, and otherwise goes back to listening.
            if (n == 1 && ask.line == null) if (ask.phase == Asker.Phase.LISTENING) app.asker.doneSpeaking() else app.asker.keepListening()
            return
        }
        when (n) {
            1 -> listener.toggle()
            2 -> {
                val before = app.reads.get(id)?.moments.orEmpty()
                val (_, new) = listener.markLine(LATE_SEC) ?: return
                tick()
                if (new) _highlighted.tryEmit(id to before)
            }
            else -> listener.skip(-15f)
        }
    }

    /** A soft tick over the voice: the line is kept. */
    private fun tick() {
        thread(name = "tick") {
            runCatching {
                val pcm = ShortArray(TICK_RATE / 10) { i ->
                    val t = i / TICK_RATE.toDouble()
                    (Short.MAX_VALUE * 0.22 * exp(-t * 55) * (sin(2 * PI * 1568 * t) + 0.5 * sin(2 * PI * 2349 * t)) * minOf(1.0, t * 1000)).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(TICK_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(600) // wireless earbuds are a little behind
                track.release()
            }
        }
    }

    companion object {
        private val _highlighted = MutableSharedFlow<Pair<String, List<Moment>>>(extraBufferCapacity = 4)
        /** Lines highlighted by a tap: the piece, and its highlights as they were before. */
        val highlighted: SharedFlow<Pair<String, List<Moment>>> = _highlighted.asSharedFlow()

        /** Presses closer together than this belong together. */
        internal const val BETWEEN_MS = 400L
        /** Two taps reach the app this long after the words that were meant. */
        private const val LATE_SEC = 1.8f
        private const val TICK_RATE = 44_100
        private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_REWIND
    }
}
