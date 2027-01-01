package com.musictime.player

import android.content.ComponentName
import android.content.Context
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
        val wasPlaying = MusicPlaybackService.isPlayingNow
        qsTile?.apply {
            label = getString(R.string.app_name)
            state = if (wasPlaying) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            updateTile()
        }
        MusicPlaybackService.toggleFromTile(this)
    }

    private fun refreshTile() {
        qsTile?.apply {
            label = getString(R.string.app_name)
            state = if (MusicPlaybackService.isPlayingNow) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
