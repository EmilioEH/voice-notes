package com.emilioeh.voicenotes.work

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.emilioeh.voicenotes.R

/** A Record button in the swipe-down quick settings panel. */
class RecordTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val s = RecordingService.state.value
        tile.state = if (s.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (s.active) "Stop and save" else "Record"
        tile.subtitle = when {
            !s.active -> "Voice Notes"
            s.paused -> "Paused"
            else -> "Recording"
        }
        tile.icon = Icon.createWithResource(this, if (s.active) R.drawable.ic_stop else R.drawable.ic_mic)
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (RecordingService.state.value.active) {
            RecordingService.send(this, RecordingService.ACTION_STOP)
            refresh()
            return
        }
        val launch = Runnable { openQuick() }
        if (isLocked) unlockAndRun(launch) else launch.run()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openQuick() {
        val i = Intent(this, QuickActionActivity::class.java)
            .setAction(QuickActionActivity.ACTION_START)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            startActivityAndCollapse(i)
        }
    }

    companion object {
        fun requestUpdate(ctx: Context) {
            runCatching { requestListeningState(ctx, ComponentName(ctx, RecordTileService::class.java)) }
        }
    }
}
