package com.scr01.nettool.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import com.scr01.nettool.service.TtlCoordinator
import com.scr01.nettool.ttl.RootShell
import com.scr01.nettool.ttl.TtlPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val appCtx = context.applicationContext
        val config = TtlPreferences(appCtx).loadConfig()
        if (!config.enabled || !config.applyOnBoot) return
        if (PostBootTtlReceiver.alreadyStartedForCurrentBoot(appCtx)) return

        scheduleFallbackCheck(appCtx, INITIAL_FALLBACK_DELAY_MS, attempt = 0)
    }

    companion object {
        private const val POST_BOOT_REQ_CODE = 5101
        internal const val INITIAL_FALLBACK_DELAY_MS = 15_000L
        internal const val RETRY_FALLBACK_DELAY_MS = 10_000L
        internal const val MAX_FALLBACK_ATTEMPTS = 12
        internal const val EXTRA_ATTEMPT = "attempt"
        internal const val ACTION_ROOT_READY = "com.scr01.nettool.ACTION_ROOT_READY"
        private const val BOOT_HOOK_PATH = "/data/adb/service.d/99-scr01-nettool-boot.sh"
        private const val BOOT_HOOK_CONTENT = "#!/system/bin/sh\n" +
            "(\n" +
            "  i=0\n" +
            "  while [ \"$(getprop sys.boot_completed 2>/dev/null)\" != \"1\" ] && [ \"${'$'}i\" -lt 40 ]; do\n" +
            "    sleep 1\n" +
            "    i=${'$'}((i + 1))\n" +
            "  done\n" +
            "  am broadcast -n com.scr01.nettool/.receiver.PostBootTtlReceiver -a com.scr01.nettool.ACTION_ROOT_READY --receiver-include-background >/dev/null 2>&1\n" +
            ") &\n"

        internal fun scheduleFallbackCheck(context: Context, delayMs: Long, attempt: Int) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = PendingIntent.getBroadcast(
                context,
                POST_BOOT_REQ_CODE,
                Intent(context, PostBootTtlReceiver::class.java).putExtra(EXTRA_ATTEMPT, attempt),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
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
                Intent(context, PostBootTtlReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return
            am.cancel(pi)
            pi.cancel()
        }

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

        /**
         * Installs or removes `/data/adb/service.d/99-scr01-nettool-boot.sh` only when state differs
         * (protects SCR01 eMMC from redundant writes).
         */
        suspend fun syncBootHook(enabled: Boolean) {
            val script = if (enabled) {
                """
                HOOK="$BOOT_HOOK_PATH"
                DIR="/data/adb/service.d"
                mkdir -p "${'$'}DIR" && chmod 0755 "${'$'}DIR"
                NEW_CONTENT='${BOOT_HOOK_CONTENT.replace("'", "'\\''")}x'
                CUR_CONTENT=""
                [ -f "${'$'}HOOK" ] && CUR_CONTENT="${'$'}(cat "${'$'}HOOK" 2>/dev/null; printf x)"
                if [ "${'$'}CUR_CONTENT" != "${'$'}NEW_CONTENT" ]; then
                  printf '%s' '${BOOT_HOOK_CONTENT.replace("'", "'\\''")}' > "${'$'}HOOK.tmp" && chmod 0755 "${'$'}HOOK.tmp" && mv "${'$'}HOOK.tmp" "${'$'}HOOK"
                fi
                """.trimIndent()
            } else {
                "rm -f \"$BOOT_HOOK_PATH\""
            }
            RootShell.exec(script, timeoutMs = 4_000L)
        }
    }
}

class PostBootTtlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val cfg = TtlPreferences(appCtx).loadConfig()
        if (!cfg.enabled || !cfg.applyOnBoot) return

        val fromRootHook = intent.action == BootCompletedReceiver.ACTION_ROOT_READY
        if (fromRootHook) {
            BootCompletedReceiver.cancelFallbackCheck(appCtx)
        } else {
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

        if (alreadyStartedForCurrentBoot(appCtx)) return
        if (!inFlight.compareAndSet(false, true)) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                var hasRoot = RootShell.hasRoot()
                var tries = 0
                while (!hasRoot && tries < 10) {
                    delay(1_000L)
                    tries++
                    hasRoot = RootShell.hasRoot()
                }
                if (hasRoot) {
                    markStartedForCurrentBoot(appCtx)
                    TtlCoordinator.applySavedConfig(appCtx)
                }
            } finally {
                inFlight.set(false)
                pending.finish()
            }
        }
    }

    companion object {
        private const val KSU_GLUE_SYSFS = "/sys/module/ksu_glue"
        private const val BOOT_STATE_PREFS = "scr01_nettool_boot_state"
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
