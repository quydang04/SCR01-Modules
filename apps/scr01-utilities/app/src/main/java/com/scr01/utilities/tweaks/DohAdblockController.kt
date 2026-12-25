package com.scr01.utilities.tweaks

import android.content.Context
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.service.BootCompletedReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Persists DoH AdBlock settings in lightweight unencrypted SharedPreferences
 * and tracks runtime proxy statistics from GuardForegroundService.
 */
object DohAdblockController {
    private const val PREFS = "scr01_doh_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PRESET = "preset"
    private const val KEY_NEXTDNS_ID = "nextdns_id"
    private const val KEY_CUSTOM_URL = "custom_url"
    private const val KEY_BLOCK_DOT = "block_dot_853"
    private const val KEY_LEGACY_CLEANED = "legacy_hosts_cleaned"

    @Volatile
    private var activeServerRef: DohProxyServer? = null

    fun attachServer(server: DohProxyServer?) {
        activeServerRef = server
    }

    fun getStats(): DohRuntimeStats = activeServerRef?.snapshotStats() ?: DohRuntimeStats(
        running = false,
        activeUrl = "",
        blockDot853 = true,
        totalQueries = 0,
        cacheHits = 0,
        blockedCount = 0,
        fallbackCount = 0,
        lastError = null
    )

    fun isEnabledFast(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun loadConfig(context: Context): DohConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return DohConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            preset = DohPreset.fromKey(prefs.getString(KEY_PRESET, DohPreset.ADGUARD.key)),
            nextDnsId = prefs.getString(KEY_NEXTDNS_ID, "").orEmpty(),
            customUrl = prefs.getString(KEY_CUSTOM_URL, "").orEmpty(),
            blockDot853 = prefs.getBoolean(KEY_BLOCK_DOT, true)
        )
    }

    fun saveConfig(context: Context, config: DohConfig) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_PRESET, config.preset.key)
            .putString(KEY_NEXTDNS_ID, config.nextDnsId.trim())
            .putString(KEY_CUSTOM_URL, config.customUrl.trim())
            .putBoolean(KEY_BLOCK_DOT, config.blockDot853)
            .apply()
        BootCompletedReceiver.syncComponentEnabled(appCtx)
    }

    suspend fun readSystemPrivateDns(context: Context? = null): String? = withContext(Dispatchers.IO) {
        if (context != null) {
            val direct = runCatching {
                val cr = context.applicationContext.contentResolver
                val mode = android.provider.Settings.Global.getString(cr, "private_dns_mode").orEmpty().trim()
                val host = android.provider.Settings.Global.getString(cr, "private_dns_specifier").orEmpty().trim()
                if (mode == "hostname" && host.isNotBlank() && host != "null") host else null
            }
            if (direct.isSuccess) return@withContext direct.getOrNull()
        }
        val mode = RootBridge.exec(StructuredCommands.CMD_SETTINGS_GET, arrayOf("global", "private_dns_mode"), 3000)
            ?.stdout?.trim().orEmpty()
        val host = RootBridge.exec(StructuredCommands.CMD_SETTINGS_GET, arrayOf("global", "private_dns_specifier"), 3000)
            ?.stdout?.trim().orEmpty()
        if (mode == "hostname" && host.isNotBlank() && host != "null") host else null
    }

    suspend fun cleanupLegacyHostsIfPresent(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!force && prefs.getBoolean(KEY_LEGACY_CLEANED, false)) return@withContext
        val api = RootBridge.api ?: return@withContext
        val hasLegacy = runCatching { api.statEntry("/data/adb/modules/scr01_adblock") != null }.getOrDefault(false)
        if (hasLegacy || force) {
            RootBridge.exec(StructuredCommands.CMD_CLEANUP_LEGACY_ADBLOCK, timeoutMs = 10_000)
        }
        prefs.edit().putBoolean(KEY_LEGACY_CLEANED, true).apply()
    }
}
