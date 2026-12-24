package com.scr01.utilities.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.telegram.TelegramSecurePrefs
import com.scr01.utilities.tweaks.ChargingThermalEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val appCtx = context.applicationContext

        val chargeCfg = ChargingThermalEngine(appCtx).loadConfig()
        val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
        if (!chargeCfg.cutoffEnabled && !chargeCfg.thermalGuardEnabled && !tgEnabled) {
            return
        }

        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            appCtx,
            POST_BOOT_REQ_CODE,
            Intent(appCtx, PostBootStartReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Delay 120s so we never compete with SCRoot's early-boot Mali exploit window
        alarmManager.set(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + POST_BOOT_DELAY_MS,
            pi
        )
    }

    companion object {
        private const val POST_BOOT_REQ_CODE = 4201
        private const val POST_BOOT_DELAY_MS = 120_000L

        fun syncComponentEnabled(context: Context) {
            val appCtx = context.applicationContext
            val shouldEnable = ChargingThermalEngine(appCtx).loadConfig().let {
                it.cutoffEnabled || it.thermalGuardEnabled
            } || TelegramSecurePrefs.isEnabledFast(appCtx)
            appCtx.packageManager.setComponentEnabledSetting(
                ComponentName(appCtx, BootCompletedReceiver::class.java),
                if (shouldEnable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }
}

class PostBootStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                RootBridge.init(appCtx)
                var waited = 0
                while (!RootBridge.isConnected() && waited < 30) {
                    delay(3_000L)
                    waited += 3
                }

                val chargeCfg = ChargingThermalEngine(appCtx).loadConfig()
                val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
                if (chargeCfg.cutoffEnabled || chargeCfg.thermalGuardEnabled || tgEnabled) {
                    GuardForegroundService.start(appCtx)
                }
                if (tgEnabled && TelegramSecurePrefs(appCtx).isEnabled()) {
                    TelegramBotService.start(appCtx)
                    if (RootBridge.isConnected()) {
                        TelegramBotService.notifyBootRootReady(appCtx)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
