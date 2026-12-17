package com.cid0980.workspacechat

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * The tile in the phone's pull-down panel. It shows whether the bridge is on. A tap starts a stopped
 * bridge; a tap on a running one opens the app. It never stops the bridge: that stays in the app, which asks first.
 */
class BridgeTile : TileService() {
    /** What the tile shows: lit or not, and one or two words under its name. */
    data class Look(val on: Boolean, val subtitle: String)

    override fun onStartListening() { listening = this; show() }

    override fun onStopListening() { if (listening === this) listening = null }

    override fun onClick() {
        if (ChatService.state == "Stopped") {
            val start = Runnable {
                try {
                    startForegroundService(Intent(this, ChatService::class.java))
                    qsTile?.apply { state = Tile.STATE_ACTIVE; subtitle = "Connecting"; updateTile() }
                } catch (_: Exception) {
                    // Android did not allow the start from here; the app starts the bridge when it opens.
                    openApp()
                }
            }
            // A locked phone is unlocked first, so nobody else can switch the bridge on.
            if (isLocked) unlockAndRun(start) else start.run()
        } else {
            openApp()
        }
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 11, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                startActivityAndCollapse(intent)
            }
        } catch (_: Exception) {
            // The panel refused; the launcher icon still opens the app.
        }
    }

    private fun show() {
        val tile = qsTile ?: return
        val look = look(ChatService.state, ChatService.url, ChatService.addressPending, ChatService.secondUrl)
        tile.state = if (look.on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Blossom Bridge"
        tile.subtitle = look.subtitle
        tile.contentDescription = "Blossom Bridge, ${look.subtitle}"
        tile.updateTile()
    }

    companion object {
        fun look(state: String, url: String?, pending: Boolean, second: String?): Look {
            if (state == "Stopped") return Look(false, "Off")
            return Look(true, when (ChatUi.addressState(url, pending, second)) {
                ChatUi.AddressState.LIVE -> "Live"
                ChatUi.AddressState.STAND_IN -> "Stand-in live"
                ChatUi.AddressState.PENDING -> "Not live yet"
                ChatUi.AddressState.NONE -> "Connecting"
            })
        }

        /** The tile while the panel shows it; Android keeps the service bound for that long. */
        @Volatile private var listening: BridgeTile? = null

        /** Redraws the tile when the bridge changed while the panel is open. Otherwise it draws itself when shown. */
        fun refresh() {
            try { listening?.show() } catch (_: Exception) {
                // The panel closed in the meantime.
            }
        }
    }
}
