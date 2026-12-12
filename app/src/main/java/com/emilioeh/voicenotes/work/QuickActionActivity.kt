package com.emilioeh.voicenotes.work

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.emilioeh.voicenotes.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An invisible screen behind the record tile, the widget and the Share button on notifications.
 * Android only lets an app start using the microphone while one of its screens is showing, so the
 * tile and widget open this for a moment, start recording, and close it again.
 */
class QuickActionActivity : ComponentActivity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean("handled") ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("handled", handled)
    }

    override fun onResume() {
        super.onResume()
        if (handled) { finish(); return }
        handled = true
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_STOP -> {
                RecordingService.send(this, RecordingService.ACTION_STOP)
                finish()
            }
            ACTION_TOGGLE -> if (RecordingService.state.value.active) {
                RecordingService.send(this, RecordingService.ACTION_STOP)
                finish()
            } else start()
            ACTION_SHARE -> share()
            else -> finish()
        }
    }

    private fun start() {
        if (RecordingService.state.value.active) { finish(); return }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // First time: the app asks for the microphone, then records.
            startActivity(
                Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_RECORD)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            finish()
            return
        }
        RecordingService.send(this, RecordingService.ACTION_START)
        // Stay (invisibly) until recording has started, so Android counts the app as on screen.
        lifecycleScope.launch {
            val s = withTimeoutOrNull(3000) { RecordingService.state.first { it.active || it.error != null } }
            when {
                s?.active == true -> Toast.makeText(this@QuickActionActivity, "Recording", Toast.LENGTH_SHORT).show()
                s?.error != null -> Toast.makeText(this@QuickActionActivity, s.error, Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }

    private fun share() {
        val id = intent.getStringExtra(MainActivity.EXTRA_RECORDING_ID)
        val kind = intent.getStringExtra(Notifier.EXTRA_KIND) ?: Notifier.KIND_TRANSCRIPT
        val text = id?.let { Notifier.textFor(it, kind) }
        if (id != null && text != null) {
            val title = com.emilioeh.voicenotes.VoiceNotesApp.instance.store.get(id)?.title ?: "Voice Notes"
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, title)
                .putExtra(Intent.EXTRA_TEXT, text)
            runCatching { startActivity(Intent.createChooser(send, "Share")) }
        }
        finish()
    }

    companion object {
        const val ACTION_START = "com.emilioeh.voicenotes.action.QUICK_START"
        const val ACTION_STOP = "com.emilioeh.voicenotes.action.QUICK_STOP"
        const val ACTION_TOGGLE = "com.emilioeh.voicenotes.action.QUICK_TOGGLE"
        const val ACTION_SHARE = "com.emilioeh.voicenotes.action.QUICK_SHARE"
    }
}
