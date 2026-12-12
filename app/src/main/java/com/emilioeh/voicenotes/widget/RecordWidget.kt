package com.emilioeh.voicenotes.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.emilioeh.voicenotes.MainActivity
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.work.QuickActionActivity
import com.emilioeh.voicenotes.work.RecordingService

/** A small home screen widget: one tap to record, a running timer, and the latest recording. */
class RecordWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, views(context)) }
    }

    companion object {

        fun updateAll(ctx: Context) {
            runCatching {
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(ComponentName(ctx, RecordWidget::class.java))
                if (ids.isNotEmpty()) {
                    val v = views(ctx)
                    ids.forEach { manager.updateAppWidget(it, v) }
                }
            }
        }

        private fun views(ctx: Context): RemoteViews {
            val app = VoiceNotesApp.instance
            val s = RecordingService.state.value
            val v = RemoteViews(ctx.packageName, R.layout.widget_record)

            if (s.active) {
                v.setImageViewResource(R.id.widget_button, R.drawable.ic_stop_white)
                v.setContentDescription(R.id.widget_button, "Stop and save")
                v.setOnClickPendingIntent(R.id.widget_button, quick(ctx, QuickActionActivity.ACTION_STOP, 11))
                v.setTextViewText(R.id.widget_title, if (s.paused) "Paused" else "Recording")
                v.setViewVisibility(R.id.widget_timer, View.VISIBLE)
                v.setChronometer(R.id.widget_timer, SystemClock.elapsedRealtime() - s.elapsedMs, null, !s.paused)
                v.setViewVisibility(R.id.widget_subtitle, View.GONE)
                v.setOnClickPendingIntent(
                    R.id.widget_text,
                    open(ctx, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_RECORDER, true), 12),
                )
            } else {
                v.setImageViewResource(R.id.widget_button, R.drawable.ic_mic_white)
                v.setContentDescription(R.id.widget_button, "Record")
                v.setOnClickPendingIntent(R.id.widget_button, quick(ctx, QuickActionActivity.ACTION_START, 13))
                v.setTextViewText(R.id.widget_title, "Record")
                v.setViewVisibility(R.id.widget_timer, View.GONE)
                v.setChronometer(R.id.widget_timer, SystemClock.elapsedRealtime(), null, false)
                v.setViewVisibility(R.id.widget_subtitle, View.VISIBLE)

                val last = app.store.recordings.value.firstOrNull()
                val job = app.jobs.current.value
                val subtitle = when {
                    job != null -> job.phase.substringBefore(" ·")
                    last == null -> "Tap the mic to start"
                    else -> {
                        val st = app.store.status(last.id)
                        val tag = when {
                            OutputType.SUMMARY in st.outputs -> "summarized"
                            st.hasTranscript -> "transcribed"
                            else -> "no transcript yet"
                        }
                        "Latest: ${last.title} · $tag"
                    }
                }
                v.setTextViewText(R.id.widget_subtitle, subtitle)
                val target = if (last != null) {
                    Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_RECORDING)
                        .putExtra(MainActivity.EXTRA_RECORDING_ID, last.id)
                } else Intent(ctx, MainActivity::class.java)
                v.setOnClickPendingIntent(R.id.widget_text, open(ctx, target, 14))
            }
            return v
        }

        private fun quick(ctx: Context, action: String, req: Int) = PendingIntent.getActivity(
            ctx, req,
            Intent(ctx, QuickActionActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun open(ctx: Context, intent: Intent, req: Int) = PendingIntent.getActivity(
            ctx, req, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
