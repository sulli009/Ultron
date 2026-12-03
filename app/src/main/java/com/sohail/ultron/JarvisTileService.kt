package com.sohail.ultron

import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * The "Jarvis" button in Quick Settings (swipe down twice). Tap it to call Jarvis: it listens for
 * one command, answers, and turns itself off automatically. Tap it again any time to call it once more.
 */
class JarvisTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (!JarvisService.running) {
            val intent = Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_CALL)
            startForegroundService(intent)
        }
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        tile.label = "Jarvis"
        tile.icon = Icon.createWithResource(this, android.R.drawable.ic_btn_speak_now)
        tile.state = if (JarvisService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
