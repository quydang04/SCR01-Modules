package com.scr01.nettool.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.scr01.nettool.R
import com.scr01.nettool.ttl.HotspotBackend
import com.scr01.nettool.ttl.TtlPreferences
import com.scr01.nettool.ttl.TtlResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class TtlQuickTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        updateTileFromPrefs()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val result = TtlCoordinator.toggleMaster(this@TtlQuickTileService)
            val backend = (result as? TtlResult.Success)?.status?.hotspotBackendV4
            launch(Dispatchers.Main) {
                updateTileFromPrefs(backend)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun updateTileFromPrefs(backendOverride: HotspotBackend? = null) {
        val tile = qsTile ?: return
        val cfg = TtlPreferences(this).loadConfig()
        val backend = backendOverride ?: TtlCoordinator.state.value.status.hotspotBackendV4
        if (cfg.enabled) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = "TTL ${cfg.ttlValue}"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = when (backend) {
                    HotspotBackend.IPTABLES_NATIVE -> "iptables"
                    HotspotBackend.NFQUEUE_DAEMON -> "NFQUEUE"
                    HotspotBackend.NONE -> "Sysctl"
                }
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = getString(R.string.tile_ttl_off)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = getString(R.string.tile_ttl_default_sub)
            }
        }
        tile.updateTile()
    }
}
