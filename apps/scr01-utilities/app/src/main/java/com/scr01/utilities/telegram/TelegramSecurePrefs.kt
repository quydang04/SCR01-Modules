package com.scr01.utilities.telegram

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.scr01.utilities.service.BootCompletedReceiver

class TelegramSecurePrefs(context: Context) {

    private val appContext: Context = context.applicationContext

    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            ENC_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.getOrElse {
        appContext.getSharedPreferences(ENC_PREFS_NAME + "_fallback", Context.MODE_PRIVATE)
    }

    fun isEnabled(): Boolean = prefs.getBoolean("enabled", false)
    fun setEnabled(v: Boolean) {
        prefs.edit().putBoolean("enabled", v).apply()
        appContext.getSharedPreferences(BOOT_FLAG_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(BOOT_FLAG_KEY, v)
            .apply()
        BootCompletedReceiver.syncComponentEnabled(appContext)
    }

    fun getMode(): String = prefs.getString("mode", MODE_PUSH_ONLY) ?: MODE_PUSH_ONLY
    fun setMode(mode: String) = prefs.edit().putString("mode", mode).apply()

    fun getBotToken(): String = prefs.getString("bot_token", "").orEmpty().trim()
    fun setBotToken(token: String) = prefs.edit().putString("bot_token", token.trim()).apply()

    fun getAllowedChatId(): String = prefs.getString("allowed_chat_id", "").orEmpty().trim()
    fun setAllowedChatId(id: String) = prefs.edit().putString("allowed_chat_id", id.trim()).apply()

    fun getLastUpdateId(): Long = prefs.getLong("last_update_id", 0L)
    fun setLastUpdateId(id: Long) = prefs.edit().putLong("last_update_id", id).apply()

    fun isAlertEnabled(key: String, default: Boolean = true): Boolean = prefs.getBoolean(key, default)
    fun setAlertEnabled(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    fun isConfigured(): Boolean = getBotToken().isNotEmpty() && getAllowedChatId().isNotEmpty()

    companion object {
        private const val ENC_PREFS_NAME = "scr01_tg_secure"
        private const val BOOT_FLAG_PREFS = "scr01_tg_boot_flag"
        private const val BOOT_FLAG_KEY = "enabled"
        const val MODE_PUSH_ONLY = "PUSH_ONLY"
        const val MODE_TWO_WAY = "TWO_WAY"

        const val ALERT_SMS = "alert_sms"
        const val ALERT_BATTERY = "alert_battery"
        const val ALERT_DATA = "alert_data"
        const val ALERT_MAC = "alert_mac"
        const val ALERT_BOOT = "alert_boot"

        fun isEnabledFast(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(BOOT_FLAG_PREFS, Context.MODE_PRIVATE)
                .getBoolean(BOOT_FLAG_KEY, false)
    }
}
