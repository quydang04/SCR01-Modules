package com.scr01.utilities.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.scr01.utilities.MainActivity
import com.scr01.utilities.R
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.tweaks.ChargingDecision
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.DohAdblockController
import com.scr01.utilities.tweaks.DohProxyServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single consolidated lightweight foreground service for SCR01:
 * - Event-driven Charging Cutoff & Thermal Guard (listens to ACTION_BATTERY_CHANGED + slow fallback timer)
 * - Local RFC 8484 DoH AdBlock Forwarder (0.0.0.0:5353, RAM LRU cache, fail-open)
 *
 * Automatically stops itself when neither Charging/Thermal Guard nor DoH AdBlock is enabled.
 */
class GuardForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dohServer = DohProxyServer()
    private val evalInFlight = AtomicBoolean(false)

    private var batteryReceiverRegistered = false
    private var networkCallbackRegistered = false
    private var softApReceiverRegistered = false
    private var systemEventReceiverRegistered = false
    private var safetyTimerJob: Job? = null
    private var dohWatchdogJob: Job? = null
    private var softApReapplyJob: Job? = null
    private var lastVpnTransport: Boolean? = null
    private var lastEvalMs = 0L
    private var lastAcOnline = false
    private var lowBattAlerted = false

    private val softApReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_WIFI_AP_STATE_CHANGED) return
            val state = intent.getIntExtra(EXTRA_WIFI_AP_STATE, -1)
            if (state == WIFI_AP_STATE_ENABLED) {
                // Hotspot restarted or switched 2.4GHz <-> 5GHz: verify & re-apply DoH rules promptly
                softApReapplyJob?.cancel()
                softApReapplyJob = scope.launch {
                    delay(1_500L)
                    if (!DohAdblockController.isEnabledFast(this@GuardForegroundService)) return@launch
                    if (!RootBridge.isConnected()) return@launch
                    if (dohServer.isHealthy()) {
                        val verify = RootBridge.exec(
                            StructuredCommands.CMD_DOH_IPTABLES,
                            arrayOf("verify"),
                            4_000
                        )
                        if (verify?.isSuccess != true) {
                            dohServer.ensureIptablesApplied()
                        }
                    }
                }
            }
        }
    }

    private val systemEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val appCtx = context.applicationContext
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> BootCompletedReceiver.handleShutdown(appCtx, goAsync())
                Intent.ACTION_LOCALE_CHANGED -> BootCompletedReceiver.handleLocaleChanged(appCtx, goAsync())
            }
        }
    }

    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            dohServer.onNetworkChanged()
        }

        override fun onLost(network: Network) {
            dohServer.onNetworkChanged()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            dohServer.onNetworkChanged()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val hasVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val prev = lastVpnTransport
            lastVpnTransport = hasVpn
            if (prev != null && prev != hasVpn) {
                dohServer.onNetworkChanged()
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = SystemClock.elapsedRealtime()
            val force = intent.action == Intent.ACTION_POWER_CONNECTED ||
                intent.action == Intent.ACTION_POWER_DISCONNECTED
            if (!force && now - lastEvalMs < MIN_EVAL_GAP_MS) return
            scope.launch { evaluateChargingOnce() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        shuttingDown.set(false)
        running.set(true)
        RootBridge.init(applicationContext)
        DohAdblockController.attachServer(dohServer)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SCR01 Guard", NotificationManager.IMPORTANCE_LOW)
            )
        }
        startForeground(NOTIF_ID, buildNotification(getString(R.string.guard_notif_starting)))
        registerSystemEventReceiverIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val chargeCfg = ChargingThermalEngine(this).loadConfig()
        val dohCfg = DohAdblockController.loadConfig(this)

        val needCharge = chargeCfg.anyGuardActive
        val needDoh = dohCfg.enabled

        if (!needCharge && !needDoh) {
            scope.launch {
                dohServer.stopAndClearRules(clearOnlyIfApplied = true)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        // Update notification text to reflect active modules accurately
        updateNotification(needCharge, needDoh, dohCfg.shortLabel())

        // 1. Sync event-driven Charging/Thermal Guard
        if (needCharge) {
            registerBatteryReceiverIfNeeded()
            startSafetyTimerIfNeeded()
            scope.launch { evaluateChargingOnce() }
        } else {
            unregisterBatteryReceiverIfNeeded()
            safetyTimerJob?.cancel()
            safetyTimerJob = null
        }

        // 2. Sync Local DoH AdBlock Forwarder
        if (needDoh) {
            registerNetworkCallbackIfNeeded()
            registerSoftApReceiverIfNeeded()
            startDohWatchdogIfNeeded()
        } else {
            unregisterNetworkCallbackIfNeeded()
            unregisterSoftApReceiverIfNeeded()
            softApReapplyJob?.cancel()
            softApReapplyJob = null
            stopDohWatchdog()
        }
        scope.launch {
            waitForRootBriefly()
            if (needDoh) {
                DohAdblockController.cleanupLegacyHostsIfPresent(this@GuardForegroundService)
                val ok = dohServer.startOrUpdate(dohCfg)
                if (!ok) {
                    val err = dohServer.snapshotStats().lastError ?: "start failed"
                    dohServer.stopAndClearRules()
                    updateNotification(needCharge, true, "Error: $err")
                }
            } else {
                dohServer.stopAndClearRules(clearOnlyIfApplied = true)
            }
        }

        return START_STICKY
    }

    private suspend fun waitForRootBriefly() {
        var waited = 0
        while (!RootBridge.isConnected() && waited < 15) {
            delay(1_000L)
            waited++
        }
    }

    private suspend fun evaluateChargingOnce() {
        if (!RootBridge.isConnected()) return
        if (!evalInFlight.compareAndSet(false, true)) return
        try {
            lastEvalMs = SystemClock.elapsedRealtime()
            val engine = ChargingThermalEngine(this)
            val result = engine.evaluateAndApply()
            lastAcOnline = result.snapshot.acOnline

            if (result.decision != ChargingDecision.NO_CHANGE) {
                TelegramBotService.notifyBatteryThermal(this, result.reason)
            }

            val soc = result.snapshot.soc
            if (soc != null && soc < ChargingThermalEngine.FAILSAFE_MIN_SOC && !lowBattAlerted) {
                lowBattAlerted = true
                TelegramBotService.notifyBatteryThermal(this, "Low battery warning: $soc%")
            } else if (soc != null && soc >= 25) {
                lowBattAlerted = false
            }
        } finally {
            evalInFlight.set(false)
        }
    }

    private fun startDohWatchdogIfNeeded() {
        if (dohWatchdogJob?.isActive == true) return
        dohWatchdogJob = scope.launch {
            var consecutiveTimeouts = 0
            while (isActive) {
                val sleepMs = DOH_WATCHDOG_INTERVAL_MS * (1L shl consecutiveTimeouts)
                delay(sleepMs)
                val cfg = DohAdblockController.loadConfig(this@GuardForegroundService)
                if (!cfg.enabled) {
                    break
                }
                if (!dohServer.isHealthy()) {
                    if (RootBridge.isConnected()) {
                        val ok = dohServer.startOrUpdate(cfg)
                        if (!ok) {
                            dohServer.stopAndClearRules()
                        }
                    }
                } else if (RootBridge.isConnected()) {
                    val verify = RootBridge.exec(
                        StructuredCommands.CMD_DOH_IPTABLES,
                        arrayOf("verify"),
                        4_000
                    )
                    if (verify?.timedOut == true) {
                        // Back off instead of re-applying iptables when netlink/rtnl_lock stalls
                        consecutiveTimeouts = (consecutiveTimeouts + 1).coerceAtMost(4)
                    } else {
                        consecutiveTimeouts = 0
                        if (verify?.isSuccess != true) {
                            dohServer.ensureIptablesApplied()
                        }
                    }
                }
            }
        }
    }

    private fun stopDohWatchdog() {
        dohWatchdogJob?.cancel()
        dohWatchdogJob = null
    }

    private fun startSafetyTimerIfNeeded() {
        if (safetyTimerJob?.isActive == true) return
        safetyTimerJob = scope.launch {
            while (isActive) {
                // Slow safety net for MT6360 chg_temp changes while charging; relaxed when unplugged
                val intervalMs = if (lastAcOnline) CHARGING_TIMER_MS else IDLE_TIMER_MS
                delay(intervalMs)
                evaluateChargingOnce()
            }
        }
    }

    private fun registerBatteryReceiverIfNeeded() {
        if (batteryReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching {
            registerReceiver(batteryReceiver, filter)
            batteryReceiverRegistered = true
        }
    }

    private fun unregisterBatteryReceiverIfNeeded() {
        if (!batteryReceiverRegistered) return
        runCatching { unregisterReceiver(batteryReceiver) }
        batteryReceiverRegistered = false
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(defaultNetworkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        if (!networkCallbackRegistered) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(defaultNetworkCallback)
        }
        networkCallbackRegistered = false
    }

    private fun registerSoftApReceiverIfNeeded() {
        if (softApReceiverRegistered) return
        runCatching {
            registerReceiver(softApReceiver, IntentFilter(ACTION_WIFI_AP_STATE_CHANGED))
            softApReceiverRegistered = true
        }
    }

    private fun unregisterSoftApReceiverIfNeeded() {
        if (!softApReceiverRegistered) return
        runCatching { unregisterReceiver(softApReceiver) }
        softApReceiverRegistered = false
    }

    private fun registerSystemEventReceiverIfNeeded() {
        if (systemEventReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SHUTDOWN)
            addAction(Intent.ACTION_LOCALE_CHANGED)
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY
        }
        runCatching {
            registerReceiver(systemEventReceiver, filter)
            systemEventReceiverRegistered = true
        }
    }

    private fun unregisterSystemEventReceiverIfNeeded() {
        if (!systemEventReceiverRegistered) return
        runCatching { unregisterReceiver(systemEventReceiver) }
        systemEventReceiverRegistered = false
    }

    override fun onDestroy() {
        running.set(false)
        unregisterSystemEventReceiverIfNeeded()
        unregisterBatteryReceiverIfNeeded()
        unregisterNetworkCallbackIfNeeded()
        unregisterSoftApReceiverIfNeeded()
        softApReapplyJob?.cancel()
        softApReapplyJob = null
        stopDohWatchdog()
        safetyTimerJob?.cancel()
        // During device shutdown skip slow iptables shell-out; kernel tears down RAM netfilter tables.
        if (shuttingDown.get()) {
            dohServer.stopSocketsOnly()
        } else {
            dohServer.stopAndClearRules(clearOnlyIfApplied = true)
        }
        DohAdblockController.attachServer(null)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification(needCharge: Boolean, needDoh: Boolean, dohLabel: String) {
        val text = when {
            needCharge && needDoh -> getString(R.string.guard_notif_both, dohLabel)
            needDoh -> getString(R.string.guard_notif_doh, dohLabel)
            else -> getString(R.string.guard_notif_charge)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_TAB, "tweaks"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tab_tweaks)
            .setContentTitle("SCR01 Guard")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "scr01_guard"
        private const val NOTIF_ID = 3001
        private const val ACTION_RELOAD_STATE = "com.scr01.utilities.ACTION_GUARD_RELOAD"
        private const val MIN_EVAL_GAP_MS = 5_000L
        private const val CHARGING_TIMER_MS = 60_000L
        private const val IDLE_TIMER_MS = 5 * 60_000L
        private const val DOH_WATCHDOG_INTERVAL_MS = 15_000L
        private const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        private const val EXTRA_WIFI_AP_STATE = "wifi_state"
        private const val WIFI_AP_STATE_ENABLED = 13
        private val running = AtomicBoolean(false)
        private val shuttingDown = AtomicBoolean(false)

        fun markShuttingDown() {
            shuttingDown.set(true)
        }

        fun isRunning(): Boolean = running.get()

        fun ensureRunning(context: Context) {
            val appCtx = context.applicationContext
            if (shouldRun(appCtx) && !isRunning()) {
                start(appCtx)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, GuardForegroundService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun reloadState(context: Context) {
            val appCtx = context.applicationContext
            if (!shouldRun(appCtx)) {
                stop(appCtx)
                return
            }
            val intent = Intent(appCtx, GuardForegroundService::class.java).setAction(ACTION_RELOAD_STATE)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appCtx.startForegroundService(intent)
                else appCtx.startService(intent)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, GuardForegroundService::class.java))
            }
        }

        fun shouldRun(context: Context): Boolean {
            val appCtx = context.applicationContext
            val chargeCfg = ChargingThermalEngine(appCtx).loadConfig()
            val dohEnabled = DohAdblockController.isEnabledFast(appCtx)
            return chargeCfg.anyGuardActive || dohEnabled
        }

        fun syncRunning(context: Context) {
            val appCtx = context.applicationContext
            if (shouldRun(appCtx)) start(appCtx)
            else stop(appCtx)
        }
    }
}
