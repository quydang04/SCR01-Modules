package com.scr01.utilities.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.SystemClock
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.telegram.TelegramSecurePrefs
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.DohAdblockController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext

        if (action == Intent.ACTION_SHUTDOWN || action == ACTION_QUICKBOOT_POWEROFF) {
            if (!TelegramSecurePrefs.isEnabledFast(appCtx)) return
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    TelegramBotService.notifyPowerActionSync(appCtx, isReboot = false, timeoutMs = 2_500L)
                } finally {
                    pending.finish()
                }
            }
            return
        }

        if (action != Intent.ACTION_BOOT_COMPLETED) return

        val needGuard = GuardForegroundService.shouldRun(appCtx)
        val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
        if (!needGuard && !tgEnabled) {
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
        private const val ACTION_QUICKBOOT_POWEROFF = "android.intent.action.QUICKBOOT_POWEROFF"

        fun syncComponentEnabled(context: Context) {
            val appCtx = context.applicationContext
            val shouldEnable = ChargingThermalEngine(appCtx).loadConfig().anyGuardActive ||
                DohAdblockController.isEnabledFast(appCtx) ||
                TelegramSecurePrefs.isEnabledFast(appCtx)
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

                if (GuardForegroundService.shouldRun(appCtx)) {
                    GuardForegroundService.start(appCtx)
                }
                val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
                if (tgEnabled) {
                    val tgPrefs = TelegramSecurePrefs.getInstance(appCtx)
                    if (tgPrefs.isEnabled()) {
                        TelegramBotService.start(appCtx)
                        val bm = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        val soc = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }
                            ?: if (RootBridge.isConnected()) RootBridge.readSysNode("/sys/class/power_supply/battery/capacity").toIntOrNull() else null
                        val dohOn = DohAdblockController.isEnabledFast(appCtx)
                        val modeLabel = if (tgPrefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) "2 chiều" else "Chỉ thông báo"
                        TelegramBotService.notifyBootStatus(appCtx, RootBridge.isConnected(), soc, dohOn, modeLabel)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
