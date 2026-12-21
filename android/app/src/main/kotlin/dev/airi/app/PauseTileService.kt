package dev.airi.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings kill switch: pauses every agent tool call while active. */
class PauseTileService : TileService() {

    override fun onStartListening() = render()

    override fun onClick() {
        val settings = AiriSettings(this)
        settings.paused = !settings.paused
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val paused = AiriSettings(this).paused
        tile.state = if (paused) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (paused) "airi paused" else "airi active"
        tile.updateTile()
    }
}
