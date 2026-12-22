package com.lite.screenrecorder

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Ubin Pengaturan Cepat: tarik panel notifikasi lalu ketuk untuk mulai/stop merekam. */
class RecordTileService : TileService() {

    override fun onStartListening() {
        refresh()
    }

    override fun onClick() {
        if (RecorderService.active) {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
        } else {
            val i = Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_QUICK_START)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this, 10, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(i)
            }
        }
    }

    private fun refresh() {
        val t = qsTile ?: return
        val on = RecorderService.active
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = getString(R.string.tile_label)
        t.subtitle = if (on) "Ketuk untuk berhenti" else "Ketuk untuk mulai"
        t.updateTile()
    }
}
