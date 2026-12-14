package com.emilioeh.voicenotes.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.data.OutputType

/** Notifications for finished work, with Copy and Share buttons, and for the Notra being plugged in. */
object Notifier {

    const val CHANNEL_READY = "ready"
    const val CHANNEL_NOTRA = "notra"
    private const val NOTRA_ID = 1003

    const val KIND_TRANSCRIPT = "transcript"
    /** Notes made automatically: the summary and to-dos together. */
    const val KIND_NOTES = "notes"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_READY, "Transcripts and summaries ready", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_NOTRA, "BOYA Notra plugged in", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Plain text for a recording's transcript or an AI output. */
    fun textFor(recordingId: String, kind: String): String? {
        val store = VoiceNotesApp.instance.store
        return if (kind == KIND_TRANSCRIPT) {
            store.transcript(recordingId)?.joinToString(" ") { it.text.trim() }
        } else if (kind == KIND_NOTES) {
            listOf(OutputType.SUMMARY, OutputType.DECISIONS, OutputType.AGREEMENTS, OutputType.TODOS).mapNotNull { store.output(recordingId, it)?.let(::stripMadeWith) }
                .joinToString("\n\n").ifBlank { null }
        } else {
            OutputType.entries.firstOrNull { it.key == kind }?.let { store.output(recordingId, it) }
        }
    }

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    /** "Transcript ready" or "Summary ready", posted when the app isn't on screen. */
    fun ready(ctx: Context, recordingId: String, kind: String) {
        val app = VoiceNotesApp.instance
        if (app.isForeground || !canPost(ctx)) return
        val rec = app.store.get(recordingId) ?: return
        val what = when (kind) {
            KIND_TRANSCRIPT -> "Transcript"
            KIND_NOTES -> "Notes"
            OutputType.SUMMARY.key -> "Summary"
            OutputType.TODOS.key -> "To-dos"
            OutputType.AGREEMENTS.key -> "Agreements"
            OutputType.DECISIONS.key -> "Decisions"
            OutputType.CLEAN.key -> "Clean transcript"
            else -> return
        }
        val text = textFor(recordingId, kind) ?: return
        val req = recordingId.hashCode()
        val open = PendingIntent.getActivity(
            ctx, req,
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_RECORDING)
                .putExtra(MainActivity.EXTRA_RECORDING_ID, recordingId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val copy = PendingIntent.getBroadcast(
            ctx, req + 1,
            Intent(ctx, ReadyActionReceiver::class.java).setAction(ReadyActionReceiver.ACTION_COPY)
                .putExtra(MainActivity.EXTRA_RECORDING_ID, recordingId).putExtra(EXTRA_KIND, kind),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val share = PendingIntent.getActivity(
            ctx, req + 2,
            Intent(ctx, QuickActionActivity::class.java).setAction(QuickActionActivity.ACTION_SHARE)
                .putExtra(MainActivity.EXTRA_RECORDING_ID, recordingId).putExtra(EXTRA_KIND, kind),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val preview = stripMadeWith(text).replace(Regex("[#*_`>]"), "").replace(Regex("\\s+"), " ").trim()
        val n = NotificationCompat.Builder(ctx, CHANNEL_READY)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("$what ready: ${rec.title}")
            .setContentText(preview.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview.take(600)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(R.drawable.ic_copy, "Copy", copy)
            .addAction(R.drawable.ic_upload, "Share", share)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(notificationId(recordingId), n) }
    }

    /** Drops the "_Made with <model>_" line saved at the top of each output. */
    fun stripMadeWith(text: String): String = text.replace(Regex("^_Made with [^\n]*_\\s*"), "")

    fun notificationId(recordingId: String) = 5000 + (recordingId.hashCode() and 0xFFFF)

    /** The Notra was plugged in while the app was closed and has new recordings. */
    fun notraConnected(ctx: Context, count: Int) {
        if (!canPost(ctx)) return
        val open = PendingIntent.getActivity(
            ctx, NOTRA_ID,
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_NOTRA_IMPORT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val auto = VoiceNotesApp.instance.settings.current.notraAutoTranscribe
        val n = NotificationCompat.Builder(ctx, CHANNEL_NOTRA)
            .setSmallIcon(R.drawable.ic_upload)
            .setContentTitle("BOYA Notra has $count new recording${if (count == 1) "" else "s"}")
            .setContentText(if (auto) "Tap to bring them in and transcribe them" else "Tap to bring them in")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(NOTRA_ID, n) }
    }

    fun cancelNotra(ctx: Context) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(NOTRA_ID) }
    }

    const val EXTRA_KIND = "kind"
}

/** Copy button on a "ready" notification. */
class ReadyActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_COPY) return
        val id = intent.getStringExtra(MainActivity.EXTRA_RECORDING_ID) ?: return
        val kind = intent.getStringExtra(Notifier.EXTRA_KIND) ?: Notifier.KIND_TRANSCRIPT
        val text = Notifier.textFor(id, kind) ?: return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Voice Notes", text))
        // Android 13 and later show their own "copied" message.
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val ACTION_COPY = "com.emilioeh.voicenotes.action.COPY"
    }
}
