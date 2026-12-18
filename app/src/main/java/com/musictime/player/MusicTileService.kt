package com.musictime.player

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class MusicTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = getString(R.string.tile_label)
            state = Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, LyricOverlayService::class.java).apply {
            action = LyricOverlayService.ACTION_TOGGLE
        }
        startService(intent)
    }
}
