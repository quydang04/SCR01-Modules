package com.scr01.utilities.telegram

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
import com.scr01.utilities.root.RootBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TelegramBotService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        RootBridge.init(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SCR01 Telegram Bot", NotificationManager.IMPORTANCE_LOW)
            )
        }
        startForeground(NOTIF_ID, buildNotification("Telegram Bot active"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = TelegramSecurePrefs(this)
        if (!prefs.isEnabled() || !prefs.isConfigured()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (prefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) {
            startPolling(prefs)
        } else {
            pollJob?.cancel()
            pollJob = null
        }
        return START_STICKY
    }

    private fun startPolling(prefs: TelegramSecurePrefs) {
        if (pollJob?.isActive == true) return
        val audit = TelegramAuditLogger(this)
        val api = TelegramApiClient { prefs.getBotToken() }
        val router = TelegramCommandRouter(this, api, prefs, audit)

        pollJob = scope.launch {
            var backoffIdx = 0
            val backoffs = longArrayOf(5_000L, 10_000L, 30_000L, 60_000L, 300_000L)
            while (isActive && prefs.isEnabled() && prefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) {
                val offset = prefs.getLastUpdateId() + 1L
                val res = api.getUpdates(offset, 30)
                res.onSuccess { updates ->
                    backoffIdx = 0
                    for (i in 0 until updates.length()) {
                        val upd = updates.optJSONObject(i) ?: continue
                        val updId = upd.optLong("update_id", 0L)
                        if (updId > prefs.getLastUpdateId()) {
                            prefs.setLastUpdateId(updId)
                        }
                        runCatching { router.handleUpdate(upd) }
                    }
                }.onFailure {
                    val waitMs = backoffs[backoffIdx.coerceAtMost(backoffs.lastIndex)]
                    backoffIdx++
                    delay(waitMs)
                }
            }
        }
    }

    override fun onDestroy() {
        pollJob?.cancel()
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
            .setContentTitle("SCR01 Telegram Bot")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "scr01_tg_bot"
        private const val NOTIF_ID = 3002
        private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun start(context: Context) {
            val intent = Intent(context, TelegramBotService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TelegramBotService::class.java)) }
        }

        fun pushAlert(context: Context, alertKey: String?, message: String) {
            val appCtx = context.applicationContext
            val prefs = TelegramSecurePrefs(appCtx)
            if (!prefs.isEnabled() || !prefs.isConfigured()) return
            if (alertKey != null && !prefs.isAlertEnabled(alertKey, true)) return
            pushScope.launch {
                val api = TelegramApiClient { prefs.getBotToken() }
                api.sendMessage(prefs.getAllowedChatId(), message)
            }
        }

        fun notifyIncomingSms(context: Context, sender: String, body: String) =
            pushAlert(context, TelegramSecurePrefs.ALERT_SMS, "📩 SMS from $sender:\n$body")

        fun notifyBatteryThermal(context: Context, text: String) =
            pushAlert(context, TelegramSecurePrefs.ALERT_BATTERY, "🔋 $text")

        fun notifyDataAlert(context: Context, text: String) =
            pushAlert(context, TelegramSecurePrefs.ALERT_DATA, "📊 $text")

        fun notifyUnknownMac(context: Context, mac: String, name: String) =
            pushAlert(context, TelegramSecurePrefs.ALERT_MAC, "⚠️ Unknown client on swlan0:\n$name ($mac)")

        fun notifyBootRootReady(context: Context) =
            pushAlert(context, TelegramSecurePrefs.ALERT_BOOT, "✅ SCR01 rebooted & RootService is ready.")
    }
}
