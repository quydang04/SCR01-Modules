package com.scr01.nettool.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import com.scr01.nettool.ttl.TtlConfig
import com.scr01.nettool.ttl.TtlEngine
import com.scr01.nettool.ttl.TtlPreferences
import com.scr01.nettool.ttl.TtlResult
import com.scr01.nettool.ttl.TtlStatus
import com.scr01.nettool.widget.TtlWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class TtlUiState(
    val config: TtlConfig = TtlConfig(),
    val status: TtlStatus = TtlStatus(),
    val busy: Boolean = false,
    val lastError: String? = null
)

object TtlCoordinator {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(TtlUiState())
    val state: StateFlow<TtlUiState> = _state.asStateFlow()

    fun loadInitialConfig(context: Context): TtlConfig {
        val cfg = TtlPreferences(context).loadConfig()
        com.scr01.nettool.receiver.BootCompletedReceiver.syncComponentEnabled(context)
        _state.value = _state.value.copy(config = cfg)
        return cfg
    }

    suspend fun refreshStatus(context: Context): TtlStatus = mutex.withLock {
        val appCtx = context.applicationContext
        val cfg = TtlPreferences(appCtx).loadConfig()
        val status = TtlEngine.readStatus(appCtx)
        _state.value = _state.value.copy(
            config = cfg,
            status = status,
            busy = false,
            lastError = status.lastError
        )
        syncExternalSurfaces(appCtx, cfg, status)
        if (status.rootAvailable) {
            syncBootHookIfChanged(cfg.enabled && cfg.applyOnBoot)
        }
        status
    }

    suspend fun applyConfig(context: Context, config: TtlConfig): TtlResult = mutex.withLock {
        val appCtx = context.applicationContext
        val prefs = TtlPreferences(appCtx)
        val safeConfig = config.copy(ttlValue = config.ttlValue.coerceIn(1, 255))
        prefs.saveConfig(safeConfig)
        _state.value = _state.value.copy(config = safeConfig, busy = true, lastError = null)

        val result = if (safeConfig.enabled) {
            TtlEngine.apply(appCtx, safeConfig)
        } else {
            TtlEngine.disable(appCtx)
        }

        val status = when (result) {
            is TtlResult.Success -> result.status
            is TtlResult.Failure -> result.status ?: _state.value.status.copy(lastError = result.message)
        }
        val err = (result as? TtlResult.Failure)?.message

        _state.value = _state.value.copy(
            config = safeConfig,
            status = status,
            busy = false,
            lastError = err
        )

        updateKeepAliveService(appCtx, safeConfig)
        syncExternalSurfaces(appCtx, safeConfig, status)
        if (status.rootAvailable) {
            syncBootHookIfChanged(safeConfig.enabled && safeConfig.applyOnBoot)
        }
        result
    }

    suspend fun toggleMaster(context: Context): TtlResult {
        val appCtx = context.applicationContext
        val current = TtlPreferences(appCtx).loadConfig()
        val next = current.copy(enabled = !current.enabled)
        return applyConfig(appCtx, next)
    }

    suspend fun applySavedConfig(context: Context): TtlResult {
        val appCtx = context.applicationContext
        val current = TtlPreferences(appCtx).loadConfig()
        return applyConfig(appCtx, current)
    }

    suspend fun verifyAndRepair(context: Context): TtlStatus? {
        val appCtx = context.applicationContext
        val cfg = TtlPreferences(appCtx).loadConfig()
        if (!cfg.enabled || !cfg.keepAlive) return null

        val needsRepair = mutex.withLock {
            val status = TtlEngine.readStatus(appCtx)
            _state.value = _state.value.copy(config = cfg, status = status, lastError = status.lastError)
            val needsSysctl = cfg.mode == com.scr01.nettool.ttl.TtlMode.AUTO || cfg.mode == com.scr01.nettool.ttl.TtlMode.SYSCTL_ONLY
            val needsHotspot = cfg.mode == com.scr01.nettool.ttl.TtlMode.AUTO || cfg.mode == com.scr01.nettool.ttl.TtlMode.HOTSPOT_ONLY
            val sysctlOk = !needsSysctl || status.activeIpv4Sysctl == cfg.ttlValue
            val hotspotV4Ok = !needsHotspot || when (status.hotspotBackendV4) {
                com.scr01.nettool.ttl.HotspotBackend.IPTABLES_NATIVE -> true
                com.scr01.nettool.ttl.HotspotBackend.NFQUEUE_DAEMON -> status.nfqRunning
                com.scr01.nettool.ttl.HotspotBackend.NONE -> false
            }
            val needsIpv6Hotspot = needsHotspot &&
                cfg.applyIpv6 &&
                status.capabilities.hasIp6tables &&
                (status.capabilities.hasXtHl || status.capabilities.hasNfqueueV6)
            val hotspotV6Ok = !needsIpv6Hotspot || when (status.hotspotBackendV6) {
                com.scr01.nettool.ttl.HotspotBackend.IPTABLES_NATIVE -> true
                com.scr01.nettool.ttl.HotspotBackend.NFQUEUE_DAEMON -> status.nfqRunning
                com.scr01.nettool.ttl.HotspotBackend.NONE -> false
            }
            if (sysctlOk && hotspotV4Ok && hotspotV6Ok) {
                return status
            }
            true
        }

        if (needsRepair) {
            applyConfig(appCtx, cfg)
        }
        return _state.value.status
    }

    @Volatile
    private var lastSyncedBootHook: Boolean? = null

    private suspend fun syncBootHookIfChanged(enabled: Boolean) {
        if (lastSyncedBootHook == enabled) return
        com.scr01.nettool.receiver.BootCompletedReceiver.syncBootHook(enabled)
        lastSyncedBootHook = enabled
    }

    private fun updateKeepAliveService(context: Context, config: TtlConfig) {
        val intent = Intent(context, TtlKeepAliveService::class.java)
        if (config.enabled && config.keepAlive) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        } else {
            runCatching { context.stopService(intent) }
        }
    }

    private fun syncExternalSurfaces(context: Context, config: TtlConfig, status: TtlStatus) {
        runCatching {
            TtlWidgetProvider.updateAll(context, config, status)
        }
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, TtlQuickTileService::class.java)
            )
        }
    }
}
