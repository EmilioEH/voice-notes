package com.emilioeh.voicenotes.work

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.emilioeh.voicenotes.MainActivity

/**
 * An invisible screen behind the Share button on "notes ready" notifications. Recording from the
 * widget, tile and shortcut goes through [QuickRecordActivity], which may show over the lock screen;
 * this one never does, because it hands out transcript text.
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
            ACTION_SHARE -> share()
            else -> finish()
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
        const val ACTION_SHARE = "com.emilioeh.voicenotes.action.QUICK_SHARE"
    }
}
