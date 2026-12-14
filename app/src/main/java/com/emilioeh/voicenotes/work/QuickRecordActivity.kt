package com.emilioeh.voicenotes.work

import android.Manifest
import android.content.Context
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
 * The invisible screen behind every "record from anywhere" button: the home screen widget, the
 * Record app icon shortcut, the quick settings tile and the "Quick record" entry (which Samsung's
 * lock screen shortcuts and the side key can open).
 *
 * Android only lets an app start the microphone while one of its screens is showing, so these open
 * this screen for a moment, start (or stop) recording, and close it again. It may show over the
 * lock screen, so recording starts without unlocking. It never shows anything else: no recordings,
 * no transcripts, so nothing private appears on the lock screen.
 */
class QuickRecordActivity : ComponentActivity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        setShowWhenLocked(true)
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
        val active = RecordingService.state.value.active
        when (intent?.action) {
            ACTION_START -> if (active) finish() else start()
            ACTION_STOP -> if (active) stop() else finish()
            // The launcher entry and the app icon shortcut: one tap starts, the next stops and saves.
            ACTION_TOGGLE, Intent.ACTION_MAIN, null -> if (active) stop() else start()
            else -> finish()
        }
    }

    private fun stop() {
        RecordingService.send(this, RecordingService.ACTION_STOP)
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun start() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // First time: the app asks for the microphone, then records. On the lock screen
            // Android asks to unlock first, since the app itself never shows there.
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
                s?.active == true -> Toast.makeText(this@QuickRecordActivity, "Recording", Toast.LENGTH_SHORT).show()
                s?.error != null -> Toast.makeText(this@QuickRecordActivity, s.error, Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }

    companion object {
        const val ACTION_START = "com.emilioeh.voicenotes.action.QUICK_START"
        const val ACTION_STOP = "com.emilioeh.voicenotes.action.QUICK_STOP"
        const val ACTION_TOGGLE = "com.emilioeh.voicenotes.action.QUICK_TOGGLE"

        fun intent(ctx: Context, action: String): Intent =
            Intent(ctx, QuickRecordActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
