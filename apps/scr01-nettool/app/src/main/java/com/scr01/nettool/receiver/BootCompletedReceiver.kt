package com.scr01.nettool.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import com.scr01.nettool.service.TtlCoordinator
import com.scr01.nettool.ttl.RootShell
import com.scr01.nettool.ttl.TtlPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val appCtx = context.applicationContext
        val config = TtlPreferences(appCtx).loadConfig()
        if (!config.enabled || !config.applyOnBoot) return

        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            appCtx,
            POST_BOOT_REQ_CODE,
            Intent(appCtx, PostBootTtlReceiver::class.java),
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
        private const val POST_BOOT_REQ_CODE = 5101
        private const val POST_BOOT_DELAY_MS = 120_000L

        fun syncComponentEnabled(context: Context) {
            val appCtx = context.applicationContext
            val cfg = TtlPreferences(appCtx).loadConfig()
            val shouldEnable = cfg.enabled && cfg.applyOnBoot
            runCatching {
                appCtx.packageManager.setComponentEnabledSetting(
                    ComponentName(appCtx, BootCompletedReceiver::class.java),
                    if (shouldEnable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}

class PostBootTtlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val cfg = TtlPreferences(appCtx).loadConfig()
                if (!cfg.enabled || !cfg.applyOnBoot) return@launch

                var waited = 0
                while (!RootShell.hasRoot() && waited < 30) {
                    delay(3_000L)
                    waited += 3
                }
                if (RootShell.hasRoot()) {
                    TtlCoordinator.applySavedConfig(appCtx)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
