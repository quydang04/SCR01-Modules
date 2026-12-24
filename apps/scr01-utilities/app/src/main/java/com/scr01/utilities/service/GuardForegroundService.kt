package com.scr01.utilities.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.scr01.utilities.MainActivity
import com.scr01.utilities.R
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.telegram.TelegramSecurePrefs
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.ClientRegistryStore
import com.scr01.utilities.tweaks.DataUsageEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single lightweight guardian service for SCR01's 2.31 GiB RAM:
 * - Charging Cutoff & Thermal Guard (30s tick, fail-safe <20%)
 * - Data Usage 80%/95% alerts
 * - Unknown non-Trusted MAC hotspot alerts
 */
class GuardForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tickJob: Job? = null
    private val seenUnknownMacs = mutableSetOf<String>()
    private var lowBattAlerted = false

    override fun onCreate() {
        super.onCreate()
        RootBridge.init(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SCR01 Guard", NotificationManager.IMPORTANCE_LOW)
            )
        }
        startForeground(NOTIF_ID, buildNotification("Monitoring battery, thermal & hotspot"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (tickJob?.isActive != true) {
            tickJob = scope.launch {
                val chargeEngine = ChargingThermalEngine(this@GuardForegroundService)
                val dataEngine = DataUsageEngine(this@GuardForegroundService)
                val registry = ClientRegistryStore(this@GuardForegroundService)
                var counter = 0

                while (isActive) {
                    if (RootBridge.isConnected()) {
                        // 1. Charging Cutoff + Thermal Guard every 30s
                        val (decision, reason) = chargeEngine.evaluateAndApply()
                        if (decision.name != "NO_CHANGE") {
                            TelegramBotService.notifyBatteryThermal(this@GuardForegroundService, "Battery/Thermal: $reason")
                        }

                        // Low battery alert (<20%)
                        val soc = chargeEngine.readSnapshot().soc
                        if (soc != null && soc < 20 && !lowBattAlerted) {
                            lowBattAlerted = true
                            TelegramBotService.notifyBatteryThermal(this@GuardForegroundService, "Low battery warning: $soc%")
                        } else if (soc != null && soc >= 25) {
                            lowBattAlerted = false
                        }

                        // 2. Unknown non-Trusted MAC check every 30s
                        registry.reload()
                        val staOut = RootBridge.exec(StructuredCommands.CMD_HOSTAPD_ALL_STA, timeoutMs = 4000)?.stdout.orEmpty()
                        val activeMacs = HardwareParsers.parseHostapdAllSta(staOut).mapNotNull { it["mac"] }.toSet()
                        seenUnknownMacs.retainAll(activeMacs)
                        for (mac in activeMacs) {
                            if (!registry.isTrusted(mac) && seenUnknownMacs.add(mac)) {
                                TelegramBotService.notifyUnknownMac(this@GuardForegroundService, mac, registry.displayName(mac))
                            }
                        }

                        // 3. Data Usage alert check every 5 minutes (10 * 30s)
                        if (counter % 10 == 0) {
                            val dSnap = dataEngine.readSnapshot()
                            val crossed = dataEngine.consumeAlertIfNeeded(dSnap)
                            if (crossed != null) {
                                TelegramBotService.notifyDataAlert(
                                    this@GuardForegroundService,
                                    "Data usage alert: $crossed% (${HardwareParsers.formatBytes(dSnap.cycleBytes)} / ${HardwareParsers.formatBytes(dSnap.limitBytes)})"
                                )
                            }
                        }
                        counter++
                    }
                    delay(30_000L)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        tickJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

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

        fun start(context: Context) {
            val intent = Intent(context, GuardForegroundService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, GuardForegroundService::class.java))
            }
        }

        fun syncRunning(context: Context) {
            val appCtx = context.applicationContext
            val chargeCfg = ChargingThermalEngine(appCtx).loadConfig()
            val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
            if (chargeCfg.cutoffEnabled || chargeCfg.thermalGuardEnabled || tgEnabled) {
                start(appCtx)
            } else {
                stop(appCtx)
            }
        }
    }
}
