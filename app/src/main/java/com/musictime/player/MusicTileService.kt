package com.musictime.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class MusicTileService : TileService() {

    companion object {
        @Volatile
        private var listeningInstance: MusicTileService? = null

        fun requestSync(context: Context) {
            listeningInstance?.refreshTile()
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, MusicTileService::class.java)
                )
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        listeningInstance = this
        refreshTile()
    }

    override fun onStopListening() {
        if (listeningInstance === this) {
            listeningInstance = null
        }
        super.onStopListening()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (MusicPlaybackService.isPlayingNow) {
            qsTile?.apply {
                label = getString(R.string.app_name)
                state = Tile.STATE_INACTIVE
                updateTile()
            }
            MusicPlaybackService.stopAndExitFromTile(this)
            return
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            putExtra(MainActivity.EXTRA_LAUNCH_FROM_TILE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                1001,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launchIntent)
        }
    }

    private fun refreshTile() {
        qsTile?.apply {
            label = getString(R.string.app_name)
            state = if (MusicPlaybackService.isPlayingNow) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
