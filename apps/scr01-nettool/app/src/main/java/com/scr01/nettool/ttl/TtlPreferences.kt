package com.scr01.nettool.ttl

import android.content.Context
import android.content.SharedPreferences
import com.scr01.nettool.receiver.BootCompletedReceiver

class TtlPreferences(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadConfig(): TtlConfig {
        val modeName = prefs.getString(KEY_MODE, TtlMode.AUTO.name)
        val mode = runCatching { TtlMode.valueOf(modeName ?: TtlMode.AUTO.name) }
            .getOrDefault(TtlMode.AUTO)
        val ttl = prefs.getInt(KEY_TTL_VALUE, 64).coerceIn(1, 255)
        return TtlConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            ttlValue = ttl,
            applyIpv6 = prefs.getBoolean(KEY_APPLY_IPV6, true),
            mode = mode,
            applyOnBoot = prefs.getBoolean(KEY_APPLY_ON_BOOT, true),
            keepAlive = prefs.getBoolean(KEY_KEEP_ALIVE, true),
            disableTetherOffload = prefs.getBoolean(KEY_DISABLE_TETHER_OFFLOAD, true)
        )
    }

    fun saveConfig(config: TtlConfig) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putInt(KEY_TTL_VALUE, config.ttlValue.coerceIn(1, 255))
            .putBoolean(KEY_APPLY_IPV6, config.applyIpv6)
            .putString(KEY_MODE, config.mode.name)
            .putBoolean(KEY_APPLY_ON_BOOT, config.applyOnBoot)
            .putBoolean(KEY_KEEP_ALIVE, config.keepAlive)
            .putBoolean(KEY_DISABLE_TETHER_OFFLOAD, config.disableTetherOffload)
            .apply()
        BootCompletedReceiver.syncComponentEnabled(appContext)
    }

    fun getThemeMode(): String = prefs.getString(KEY_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM

    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
    }

    fun getLanguageCode(): String = prefs.getString(KEY_LANGUAGE, LANG_SYSTEM) ?: LANG_SYSTEM

    fun setLanguageCode(code: String) {
        prefs.edit().putString(KEY_LANGUAGE, code).apply()
    }

    fun saveOrigTetherOffloadIfUnset(rawValue: String) {
        if (prefs.getString(KEY_ORIG_TETHER_OFFLOAD, SENTINEL_UNSET) == SENTINEL_UNSET) {
            val normalized = when (rawValue.trim()) {
                "", "null" -> SENTINEL_NULL
                else -> rawValue.trim()
            }
            prefs.edit().putString(KEY_ORIG_TETHER_OFFLOAD, normalized).apply()
        }
    }

    fun getSavedOrigTetherOffload(): String? {
        val v = prefs.getString(KEY_ORIG_TETHER_OFFLOAD, SENTINEL_UNSET) ?: SENTINEL_UNSET
        return if (v == SENTINEL_UNSET) null else v
    }

    fun clearSavedOrigTetherOffload() {
        prefs.edit().remove(KEY_ORIG_TETHER_OFFLOAD).apply()
    }

    companion object {
        private const val PREFS_NAME = "scr01_nettool_prefs"
        private const val KEY_ENABLED = "ttl_enabled"
        private const val KEY_TTL_VALUE = "ttl_value"
        private const val KEY_APPLY_IPV6 = "apply_ipv6"
        private const val KEY_MODE = "ttl_mode"
        private const val KEY_APPLY_ON_BOOT = "apply_on_boot"
        private const val KEY_KEEP_ALIVE = "keep_alive"
        private const val KEY_DISABLE_TETHER_OFFLOAD = "disable_tether_offload"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_LANGUAGE = "language_code"
        private const val KEY_ORIG_TETHER_OFFLOAD = "orig_tether_offload"

        const val SENTINEL_UNSET = "__UNSET__"
        const val SENTINEL_NULL = "__NULL__"

        const val THEME_SYSTEM = "SYSTEM"
        const val THEME_DARK = "DARK"
        const val THEME_LIGHT = "LIGHT"

        const val LANG_SYSTEM = "system"
        const val LANG_VI = "vi"
        const val LANG_EN = "en"
    }
}
