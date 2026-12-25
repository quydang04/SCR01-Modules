package com.scr01.nettool.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.scr01.nettool.MainActivity
import com.scr01.nettool.R
import com.scr01.nettool.ttl.HotspotBackend
import com.scr01.nettool.ttl.TtlConfig
import com.scr01.nettool.ttl.TtlEngine
import com.scr01.nettool.ttl.TtlMode
import com.scr01.nettool.ttl.TtlPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TtlKeepAliveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectivityManager: ConnectivityManager? = null
    private var callbackRegistered = false
    private var debounceJob: Job? = null
    private var watchdogJob: Job? = null
    private var lastNotifState: Pair<Int, HotspotBackend?>? = null

    private val cellularCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scheduleVerifyAndReapply()
        }

        override fun onLost(network: Network) {
            scheduleVerifyAndReapply()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            scheduleVerifyAndReapply()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                val cfg = TtlPreferences(this@TtlKeepAliveService).loadConfig()
                TtlCoordinator.applyConfig(this@TtlKeepAliveService, cfg.copy(enabled = false))
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val cfg = TtlPreferences(this).loadConfig()
        if (!cfg.enabled || !cfg.keepAlive) {
            stopSelf()
            return START_NOT_STICKY
        }

        lastNotifState = cfg.ttlValue to null
        startForeground(NOTIFICATION_ID, buildNotification(cfg, null))
        scope.launch {
            delay(3_000L)
            if (isActive) registerCellularCallback()
        }
        startWatchdog()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterCellularCallback()
        debounceJob?.cancel()
        watchdogJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerCellularCallback() {
        if (callbackRegistered) return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .build()
        runCatching {
            connectivityManager?.registerNetworkCallback(req, cellularCallback)
            callbackRegistered = true
        }
    }

    private fun unregisterCellularCallback() {
        if (!callbackRegistered) return
        runCatching {
            connectivityManager?.unregisterNetworkCallback(cellularCallback)
        }
        callbackRegistered = false
    }

    private fun scheduleVerifyAndReapply() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(3_000L)
            verifyOrReapply()
        }
    }

    private fun startWatchdog() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = scope.launch {
            while (isActive) {
                // NetworkCallback handles immediate changes; slow 15m safety net avoids waking CPU every minute
                delay(15 * 60_000L)
                verifyOrReapply()
            }
        }
    }

    private suspend fun verifyOrReapply() {
        val cfg = TtlPreferences(this).loadConfig()
        if (!cfg.enabled || !cfg.keepAlive) {
            stopSelf()
            return
        }
        val latest = TtlCoordinator.verifyAndRepair(this) ?: return
        val newState = cfg.ttlValue to latest.hotspotBackendV4
        if (newState != lastNotifState) {
            lastNotifState = newState
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(cfg, latest.hotspotBackendV4))
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(config: TtlConfig, backend: HotspotBackend?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TtlKeepAliveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val backendLabel = when (backend) {
            HotspotBackend.IPTABLES_NATIVE -> "iptables"
            HotspotBackend.NFQUEUE_DAEMON -> "NFQUEUE"
            else -> if (config.mode == TtlMode.SYSCTL_ONLY) "Sysctl" else "Auto"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_ttl)
            .setContentTitle(getString(R.string.notif_ttl_active_title, config.ttlValue))
            .setContentText(getString(R.string.notif_ttl_active_body, backendLabel))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_disable), stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "ttl_keepalive"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.scr01.nettool.ACTION_STOP_KEEPALIVE"
    }
}
