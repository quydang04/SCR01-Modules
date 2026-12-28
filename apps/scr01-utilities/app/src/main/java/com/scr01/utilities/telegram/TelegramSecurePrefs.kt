package com.scr01.utilities.telegram

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.scr01.utilities.service.BootCompletedReceiver

class TelegramSecurePrefs private constructor(context: Context) {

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

    // Separate lightweight unencrypted prefs for non-sensitive runtime cursor (protects eMMC from EncryptedSharedPreferences rewrites)
    private val runtimePrefs: SharedPreferences =
        appContext.getSharedPreferences(RUNTIME_PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedEnabled: Boolean = prefs.getBoolean("enabled", false)
    @Volatile
    private var cachedMode: String = prefs.getString("mode", MODE_PUSH_ONLY) ?: MODE_PUSH_ONLY
    @Volatile
    private var cachedUpdateId: Long = runtimePrefs.getLong(KEY_UPDATE_ID, prefs.getLong(KEY_UPDATE_ID, 0L))
    @Volatile
    private var lastFlushedUpdateId: Long = cachedUpdateId
    private var updatesSinceFlush = 0
    private var lastFlushMs = SystemClock.elapsedRealtime()

    fun isEnabled(): Boolean = cachedEnabled
    fun setEnabled(v: Boolean) {
        cachedEnabled = v
        prefs.edit().putBoolean("enabled", v).apply()
        appContext.getSharedPreferences(BOOT_FLAG_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(BOOT_FLAG_KEY, v)
            .apply()
        BootCompletedReceiver.syncComponentEnabled(appContext)
    }

    fun getMode(): String = cachedMode
    fun setMode(mode: String) {
        cachedMode = mode
        prefs.edit().putString("mode", mode).apply()
    }

    fun getBotToken(): String = prefs.getString("bot_token", "").orEmpty().trim()
    fun setBotToken(token: String) = prefs.edit().putString("bot_token", token.trim()).apply()

    fun getAllowedChatId(): String = prefs.getString("allowed_chat_id", "").orEmpty().trim()
    fun setAllowedChatId(id: String) = prefs.edit().putString("allowed_chat_id", id.trim()).apply()

    fun getLastUpdateId(): Long = cachedUpdateId

    fun setLastUpdateIdInRam(id: Long) {
        if (id <= cachedUpdateId) return
        cachedUpdateId = id
        updatesSinceFlush++
        val now = SystemClock.elapsedRealtime()
        if (updatesSinceFlush >= FLUSH_EVERY_UPDATES || (now - lastFlushMs) >= FLUSH_INTERVAL_MS) {
            flushUpdateIdNow()
        }
    }

    @Synchronized
    fun flushUpdateIdNow() {
        if (cachedUpdateId == lastFlushedUpdateId) {
            updatesSinceFlush = 0
            lastFlushMs = SystemClock.elapsedRealtime()
            return
        }
        runtimePrefs.edit().putLong(KEY_UPDATE_ID, cachedUpdateId).apply()
        lastFlushedUpdateId = cachedUpdateId
        updatesSinceFlush = 0
        lastFlushMs = SystemClock.elapsedRealtime()
    }

    fun isAlertEnabled(key: String, default: Boolean = true): Boolean = prefs.getBoolean(key, default)
    fun setAlertEnabled(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    fun isConfigured(): Boolean = getBotToken().isNotEmpty() && getAllowedChatId().isNotEmpty()

    companion object {
        private const val ENC_PREFS_NAME = "scr01_tg_secure"
        private const val RUNTIME_PREFS_NAME = "scr01_tg_runtime"
        private const val BOOT_FLAG_PREFS = "scr01_tg_boot_flag"
        private const val BOOT_FLAG_KEY = "enabled"
        private const val KEY_UPDATE_ID = "last_update_id"
        private const val FLUSH_EVERY_UPDATES = 50
        private const val FLUSH_INTERVAL_MS = 300_000L

        const val MODE_PUSH_ONLY = "PUSH_ONLY"
        const val MODE_TWO_WAY = "TWO_WAY"

        const val ALERT_SMS = "alert_sms"
        const val ALERT_BATTERY = "alert_battery"
        const val ALERT_BOOT = "alert_boot"

        @Volatile
        private var instance: TelegramSecurePrefs? = null

        fun getInstance(context: Context): TelegramSecurePrefs {
            return instance ?: synchronized(this) {
                instance ?: TelegramSecurePrefs(context.applicationContext).also { instance = it }
            }
        }

        fun isEnabledFast(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(BOOT_FLAG_PREFS, Context.MODE_PRIVATE)
                .getBoolean(BOOT_FLAG_KEY, false)
    }
}
