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
import android.os.LocaleList
import android.os.SystemClock
import android.provider.Settings
import java.util.Locale
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.RootConnectionState
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.telegram.TelegramSecurePrefs
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.DohAdblockController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext

        if (action == Intent.ACTION_LOCALE_CHANGED) {
            handleLocaleChanged(appCtx, goAsync())
            return
        }

        if (action == Intent.ACTION_SHUTDOWN || action == ACTION_QUICKBOOT_POWEROFF) {
            handleShutdown(appCtx, goAsync())
            return
        }

        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (!shouldAutoStart(appCtx)) return
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    RootBridge.init(appCtx)
                    GuardForegroundService.ensureRunning(appCtx)
                    TelegramBotService.ensureRunning(appCtx)
                } finally {
                    pending.finish()
                }
            }
            return
        }

        if (action != Intent.ACTION_BOOT_COMPLETED) return

        val needGuard = GuardForegroundService.shouldRun(appCtx)
        val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
        if (!needGuard && !tgEnabled) return

        // If KernelSU service.d hook already ran and completed for this boot, skip fallback alarm
        if (PostBootStartReceiver.alreadyStartedForCurrentBoot(appCtx)) return

        scheduleFallbackCheck(appCtx, INITIAL_FALLBACK_DELAY_MS, attempt = 0)
    }

    companion object {
        internal const val POST_BOOT_REQ_CODE = 4201
        internal const val INITIAL_FALLBACK_DELAY_MS = 15_000L
        internal const val RETRY_FALLBACK_DELAY_MS = 10_000L
        internal const val MAX_FALLBACK_ATTEMPTS = 12
        internal const val EXTRA_ATTEMPT = "attempt"
        internal const val ACTION_ROOT_READY = "com.scr01.utilities.ACTION_ROOT_READY"
        internal const val ACTION_ENSURE_SERVICES = "com.scr01.utilities.ACTION_ENSURE_SERVICES"
        internal const val ACTION_RESTORE_LOCALE = "com.scr01.utilities.ACTION_RESTORE_LOCALE"
        internal const val ACTION_APPLY_EPHEMERAL_LOCALE = "com.scr01.utilities.ACTION_APPLY_EPHEMERAL_LOCALE"
        internal const val VI_ACTIVE_MARK = "/dev/.scr01_vi_active"
        internal const val KSU_GLUE_SYSFS = "/sys/module/ksu_glue"
        private const val ACTION_QUICKBOOT_POWEROFF = "android.intent.action.QUICKBOOT_POWEROFF"
        private val shutdownHandled = AtomicBoolean(false)

        internal fun handleShutdown(appCtx: Context, pending: PendingResult?) {
            if (!shutdownHandled.compareAndSet(false, true)) {
                pending?.finish()
                return
            }
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    if (File(KSU_GLUE_SYSFS).isDirectory) {
                        RootBridge.init(appCtx)
                        val connected = if (RootBridge.isConnected()) {
                            true
                        } else {
                            withTimeoutOrNull(1_200L) {
                                RootBridge.state.first { it == RootConnectionState.CONNECTED }
                                true
                            } ?: false
                        }
                        if (connected) {
                            RootBridge.exec(StructuredCommands.CMD_PREPARE_LOCALE_SHUTDOWN, timeoutMs = 1_500)
                        }
                    }
                    if (TelegramSecurePrefs.isEnabledFast(appCtx)) {
                        TelegramBotService.notifyPowerActionSync(appCtx, isReboot = false, timeoutMs = 2_000L)
                    }
                } finally {
                    pending?.finish()
                }
            }
        }

        internal fun handleLocaleChanged(appCtx: Context, pending: PendingResult?) {
            // Strict early-boot safety guard: zero su fork, zero coroutine before root & Vietnamese pack are live
            if (!File(KSU_GLUE_SYSFS).isDirectory || !File(VI_ACTIVE_MARK).isFile) {
                pending?.finish()
                return
            }
            val liveTag = (LocaleList.getDefault().get(0)?.toLanguageTag()
                ?: Locale.getDefault().toLanguageTag()).trim()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    RootBridge.init(appCtx)
                    val connected = if (RootBridge.isConnected()) {
                        true
                    } else {
                        withTimeoutOrNull(3_000L) {
                            RootBridge.state.first { it == RootConnectionState.CONNECTED }
                            true
                        } ?: false
                    }
                    if (connected) {
                        if (liveTag.startsWith("vi", ignoreCase = true)) {
                            RootBridge.exec(
                                StructuredCommands.CMD_PIN_SAFE_BOOT_LOCALE,
                                arrayOf("pin", liveTag),
                                timeoutMs = 3_000
                            )
                        } else {
                            RootBridge.exec(
                                StructuredCommands.CMD_PIN_SAFE_BOOT_LOCALE,
                                arrayOf("clear"),
                                timeoutMs = 3_000
                            )
                        }
                    }
                } finally {
                    pending?.finish()
                }
            }
        }

        internal fun shouldAutoStart(context: Context): Boolean {
            val appCtx = context.applicationContext
            return ChargingThermalEngine(appCtx).loadConfig().anyGuardActive ||
                DohAdblockController.isEnabledFast(appCtx) ||
                TelegramSecurePrefs.isEnabledFast(appCtx)
        }

        internal fun buildFallbackPendingIntent(context: Context, attempt: Int): PendingIntent {
            val i = Intent(context, PostBootStartReceiver::class.java).putExtra(EXTRA_ATTEMPT, attempt)
            return PendingIntent.getBroadcast(
                context,
                POST_BOOT_REQ_CODE,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        internal fun scheduleFallbackCheck(context: Context, delayMs: Long, attempt: Int) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = buildFallbackPendingIntent(context, attempt)
            val triggerAt = SystemClock.elapsedRealtime() + delayMs
            runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }.onFailure {
                am.set(AlarmManager.ELAPSED_REALTIME, triggerAt, pi)
            }
        }

        internal fun cancelFallbackCheck(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = PendingIntent.getBroadcast(
                context,
                POST_BOOT_REQ_CODE,
                Intent(context, PostBootStartReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return
            am.cancel(pi)
            pi.cancel()
        }

        fun syncComponentEnabled(context: Context) {
            val appCtx = context.applicationContext
            // Keep BootCompletedReceiver enabled so ACTION_SHUTDOWN always prepares locale handoff
            appCtx.packageManager.setComponentEnabledSetting(
                ComponentName(appCtx, BootCompletedReceiver::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            if (RootBridge.isConnected()) {
                CoroutineScope(Dispatchers.IO).launch {
                    syncBootHookIfConnected(appCtx)
                }
            }
        }

        fun syncBootHookIfConnected(context: Context) {
            if (!RootBridge.isConnected()) return
            val op = if (shouldAutoStart(context)) "enable" else "disable"
            RootBridge.exec(StructuredCommands.CMD_SYNC_BOOT_HOOK, arrayOf(op), timeoutMs = 4_000)
        }
    }
}

class PostBootStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        if (intent.action == BootCompletedReceiver.ACTION_APPLY_EPHEMERAL_LOCALE) {
            val locale = intent.getStringExtra("locale")?.trim().orEmpty().ifBlank { "vi-VN" }
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    RootBridge.init(appCtx)
                    val connected = if (RootBridge.isConnected()) {
                        true
                    } else {
                        withTimeoutOrNull(8_000L) {
                            RootBridge.state.first { it == RootConnectionState.CONNECTED }
                            true
                        } ?: false
                    }
                    if (connected) {
                        RootBridge.exec(
                            StructuredCommands.CMD_APPLY_EPHEMERAL_LOCALE,
                            arrayOf(locale),
                            timeoutMs = 6_000
                        )
                    }
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (intent.action == BootCompletedReceiver.ACTION_RESTORE_LOCALE) {
            val locale = intent.getStringExtra("locale")?.trim().orEmpty().ifBlank { "vi-VN" }
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    RootBridge.init(appCtx)
                    val connected = if (RootBridge.isConnected()) {
                        true
                    } else {
                        withTimeoutOrNull(8_000L) {
                            RootBridge.state.first { it == RootConnectionState.CONNECTED }
                            true
                        } ?: false
                    }
                    if (connected) {
                        RootBridge.exec(
                            StructuredCommands.CMD_APPLY_LOCALE,
                            arrayOf(locale),
                            timeoutMs = 5_000
                        )
                    }
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (!BootCompletedReceiver.shouldAutoStart(appCtx)) return

        val fromRootHook = intent.action == BootCompletedReceiver.ACTION_ROOT_READY
        val ensureOnly = intent.action == BootCompletedReceiver.ACTION_ENSURE_SERVICES
        if (fromRootHook) {
            BootCompletedReceiver.cancelFallbackCheck(appCtx)
        } else if (!ensureOnly) {
            // Read-only kernel module check — zero `su` fork, zero interference with SCRoot Mali exploit
            val ksuLoaded = File(KSU_GLUE_SYSFS).isDirectory
            if (!ksuLoaded) {
                val attempt = intent.getIntExtra(BootCompletedReceiver.EXTRA_ATTEMPT, 0)
                if (attempt < BootCompletedReceiver.MAX_FALLBACK_ATTEMPTS) {
                    BootCompletedReceiver.scheduleFallbackCheck(
                        appCtx,
                        BootCompletedReceiver.RETRY_FALLBACK_DELAY_MS,
                        attempt + 1
                    )
                    return
                }
            }
        }

        if (!ensureOnly && alreadyStartedForCurrentBoot(appCtx)) return
        if (!inFlight.compareAndSet(false, true)) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                RootBridge.init(appCtx)
                // Event-driven wake-up as soon as RootService binds (no 3s polling sleep)
                val waitMs = if (ensureOnly) 10_000L else 15_000L
                val connected = if (RootBridge.isConnected()) {
                    true
                } else {
                    withTimeoutOrNull(waitMs) {
                        RootBridge.state.first { it == RootConnectionState.CONNECTED }
                        true
                    } ?: false
                }

                val shouldNotifyBoot = !alreadyStartedForCurrentBoot(appCtx)
                markStartedForCurrentBoot(appCtx)

                GuardForegroundService.ensureRunning(appCtx)
                val tgEnabled = TelegramSecurePrefs.isEnabledFast(appCtx)
                if (tgEnabled) {
                    val tgPrefs = TelegramSecurePrefs.getInstance(appCtx)
                    if (tgPrefs.isEnabled() && tgPrefs.isConfigured()) {
                        TelegramBotService.ensureRunning(appCtx)
                        if (shouldNotifyBoot) {
                            val bm = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                            val soc = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }
                                ?: if (connected) RootBridge.readSysNode("/sys/class/power_supply/battery/capacity").toIntOrNull() else null
                            val dohOn = DohAdblockController.isEnabledFast(appCtx)
                            val modeLabel = if (tgPrefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) "2 chiều" else "Chỉ thông báo"
                            TelegramBotService.notifyBootStatus(appCtx, connected, soc, dohOn, modeLabel)
                        }
                    }
                }
            } finally {
                inFlight.set(false)
                pending.finish()
            }
        }
    }

    companion object {
        private const val KSU_GLUE_SYSFS = "/sys/module/ksu_glue"
        private const val BOOT_STATE_PREFS = "scr01_boot_state"
        private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
        private val inFlight = AtomicBoolean(false)

        private fun currentBootCount(context: Context): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)

        fun alreadyStartedForCurrentBoot(context: Context): Boolean {
            val bootCount = currentBootCount(context)
            if (bootCount < 0) return false
            val last = context.getSharedPreferences(BOOT_STATE_PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_LAST_BOOT_COUNT, -2)
            return last == bootCount
        }

        private fun markStartedForCurrentBoot(context: Context) {
            val bootCount = currentBootCount(context)
            if (bootCount < 0) return
            context.getSharedPreferences(BOOT_STATE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_LAST_BOOT_COUNT, bootCount)
                .apply()
        }
    }
}
