package com.scr01.utilities.telegram

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.scr01.utilities.MainActivity
import com.scr01.utilities.R
import com.scr01.utilities.net.SharedHttpClients
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.RootConnectionState
import com.scr01.utilities.sms.SmsRepository
import com.scr01.utilities.tweaks.CarrierPlanRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class TelegramBotService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private lateinit var prefs: TelegramSecurePrefs
    private var commandsRegistered = false
    private var networkCallbackRegistered = false
    private var lastVpnTransport: Boolean? = null
    private val lastNetResetMs = AtomicLong(0L)
    private val networkWakeChannel = Channel<Unit>(Channel.CONFLATED)

    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = notifyNetworkTransition()
        override fun onLost(network: Network) = notifyNetworkTransition()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            notifyNetworkTransition()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val prev = lastVpnTransport
            lastVpnTransport = hasVpn
            if (prev != null && prev != hasVpn) notifyNetworkTransition()
        }
    }

    private fun notifyNetworkTransition() {
        val now = SystemClock.elapsedRealtime()
        val prev = lastNetResetMs.get()
        if (now - prev < 500L || !lastNetResetMs.compareAndSet(prev, now)) return
        SharedHttpClients.evictTelegramConnections()
        sharedApi?.cancelActivePoll()
        networkWakeChannel.trySend(Unit)
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(defaultNetworkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        if (!networkCallbackRegistered) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(defaultNetworkCallback)
        }
        networkCallbackRegistered = false
    }

    override fun onCreate() {
        super.onCreate()
        running.set(true)
        RootBridge.init(applicationContext)
        prefs = TelegramSecurePrefs.getInstance(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SCR01 Telegram Bot", NotificationManager.IMPORTANCE_LOW)
            )
        }
        startForeground(NOTIF_ID, buildNotification("Telegram Bot active"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!prefs.isEnabled() || !prefs.isConfigured()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (prefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) {
            updateNotification(getString(R.string.tw_tg_active, getString(R.string.tw_tg_mode_two_way)))
            registerNetworkCallbackIfNeeded()
            startPolling()
        } else {
            unregisterNetworkCallbackIfNeeded()
            stopPolling()
            updateNotification(getString(R.string.tw_tg_active, getString(R.string.tw_tg_mode_push)))
        }
        return START_STICKY
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        sharedApi?.cancelActivePoll()
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        val audit = TelegramAuditLogger(this)
        val api = getSharedApi(this)
        val router = TelegramCommandRouter(this, api, prefs, audit)

        if (!commandsRegistered) {
            commandsRegistered = true
            scope.launch { runCatching { router.registerBotCommands() } }
        }

        pollJob = scope.launch {
            var backoffIdx = 0
            val backoffs = longArrayOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L)
            while (isActive && prefs.isEnabled() && prefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) {
                val offset = prefs.getLastUpdateId() + 1L
                val res = api.getUpdates(offset, 20)
                res.onSuccess { updates ->
                    backoffIdx = 0
                    for (i in 0 until updates.length()) {
                        val upd = updates.optJSONObject(i) ?: continue
                        val updId = upd.optLong("update_id", 0L)
                        prefs.setLastUpdateIdInRam(updId)
                        // Dispatch concurrently so heavy commands never block button clicks or getUpdates
                        scope.launch {
                            runCatching { router.handleUpdate(upd) }
                        }
                    }
                }.onFailure {
                    val waitMs = backoffs[backoffIdx.coerceAtMost(backoffs.lastIndex)]
                    backoffIdx++
                    withTimeoutOrNull(waitMs) { networkWakeChannel.receive() }
                }
            }
        }
    }

    override fun onDestroy() {
        running.set(false)
        unregisterNetworkCallbackIfNeeded()
        stopPolling()
        networkWakeChannel.close()
        if (::prefs.isInitialized) prefs.flushUpdateIdNow()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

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
        private const val POWER_DEDUP_MS = 15_000L
        private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val clockFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        private val lastPowerNotifMs = AtomicLong(0L)
        private val bootRootNotified = AtomicBoolean(false)
        private val running = AtomicBoolean(false)

        fun isRunning(): Boolean = running.get()

        fun ensureRunning(context: Context) {
            val appCtx = context.applicationContext
            if (isRunning() || !TelegramSecurePrefs.isEnabledFast(appCtx)) return
            val p = TelegramSecurePrefs.getInstance(appCtx)
            if (p.isEnabled() && p.isConfigured()) {
                start(appCtx)
            }
        }

        @Volatile
        private var sharedApi: TelegramApiClient? = null

        private fun getSharedApi(context: Context): TelegramApiClient {
            val prefs = TelegramSecurePrefs.getInstance(context)
            return sharedApi ?: synchronized(this) {
                sharedApi ?: TelegramApiClient { prefs.getBotToken() }.also { sharedApi = it }
            }
        }

        private fun isVietnamese(context: Context): Boolean {
            val lang = context.applicationContext
                .getSharedPreferences("scr01_utilities_prefs", Context.MODE_PRIVATE)
                .getString("lang_code", "system")
            return when (lang) {
                "vi" -> true
                "en" -> false
                else -> Locale.getDefault().language == "vi"
            }
        }

        private fun nowStamp(): String = synchronized(clockFmt) { clockFmt.format(Date()) }

        fun markPowerNotifiedNow() {
            lastPowerNotifMs.set(SystemClock.elapsedRealtime())
        }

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

        fun pushAlert(context: Context, alertKey: String?, htmlMessage: String) {
            val appCtx = context.applicationContext
            val prefs = TelegramSecurePrefs.getInstance(appCtx)
            if (!prefs.isEnabled() || !prefs.isConfigured()) return
            if (alertKey != null && !prefs.isAlertEnabled(alertKey, true)) return
            pushScope.launch {
                getSharedApi(appCtx).sendMessage(prefs.getAllowedChatId(), htmlMessage)
            }
        }

        suspend fun pushAlertSync(
            context: Context,
            alertKey: String?,
            htmlMessage: String,
            timeoutMs: Long = 1_400L
        ): Boolean {
            val appCtx = context.applicationContext
            val prefs = TelegramSecurePrefs.getInstance(appCtx)
            if (!prefs.isEnabled() || !prefs.isConfigured()) return false
            if (alertKey != null && !prefs.isAlertEnabled(alertKey, true)) return false
            return withContext(Dispatchers.IO) {
                withTimeoutOrNull(timeoutMs) {
                    getSharedApi(appCtx).sendMessageFast(
                        prefs.getAllowedChatId(),
                        htmlMessage,
                        callTimeoutMs = timeoutMs
                    ).isSuccess
                } ?: false
            }
        }

        suspend fun notifyPowerActionSync(
            context: Context,
            isReboot: Boolean,
            timeoutMs: Long = 1_200L
        ) {
            val now = SystemClock.elapsedRealtime()
            val prev = lastPowerNotifMs.get()
            if (prev > 0L && (now - prev) < POWER_DEDUP_MS) return
            if (!lastPowerNotifMs.compareAndSet(prev, now)) return
            val vi = isVietnamese(context)
            val msg = if (isReboot) {
                if (vi) "🔄 <b>SCR01 đang khởi động lại…</b>\n<i>${nowStamp()}</i>"
                else "🔄 <b>SCR01 is rebooting…</b>\n<i>${nowStamp()}</i>"
            } else {
                if (vi) "⏻ <b>SCR01 đang tắt nguồn…</b>\n<i>${nowStamp()}</i>"
                else "⏻ <b>SCR01 is shutting down…</b>\n<i>${nowStamp()}</i>"
            }
            pushAlertSync(context, TelegramSecurePrefs.ALERT_BOOT, msg, timeoutMs)
        }

        fun notifyIncomingSms(context: Context, sender: String, body: String) {
            // Avoid duplicate raw SMS push while user tapped "Check plan" in /data
            if (CarrierPlanRepository.shouldSuppressIncomingPush(sender)) return
            val otp = SmsRepository.extractOtp(body)
            val safeSender = TelegramApiClient.escapeHtml(sender)
            val safeBody = TelegramApiClient.escapeHtml(body.take(1500))
            val otpLine = if (otp != null) "\n\n🔑 OTP: <code>${TelegramApiClient.escapeHtml(otp)}</code>" else ""
            val msg = "📩 <b>SMS mới từ $safeSender</b>\n<pre>$safeBody</pre>$otpLine"
            pushAlert(context, TelegramSecurePrefs.ALERT_SMS, msg)
        }

        fun notifyBatteryThermal(context: Context, text: String) =
            pushAlert(
                context,
                TelegramSecurePrefs.ALERT_BATTERY,
                "🔋 <b>Pin / Nhiệt độ</b>\n${TelegramApiClient.escapeHtml(text)}"
            )

        fun notifyBootStatus(
            context: Context,
            rootReady: Boolean,
            soc: Int?,
            dohOn: Boolean,
            modeLabel: String
        ) {
            val vi = isVietnamese(context)
            if (rootReady) {
                if (!bootRootNotified.compareAndSet(false, true)) return
                val msg = if (vi) {
                    "✅ <b>SCR01 đã mở máy &amp; hoàn thành Root (uid=0)</b>\n" +
                        "Pin: ${soc ?: "--"}% · DoH: ${if (dohOn) "ON" else "OFF"} · Bot: ${TelegramApiClient.escapeHtml(modeLabel)}\n" +
                        "<i>${nowStamp()}</i>"
                } else {
                    "✅ <b>SCR01 booted &amp; Root ready (uid=0)</b>\n" +
                        "Battery: ${soc ?: "--"}% · DoH: ${if (dohOn) "ON" else "OFF"} · Bot: ${TelegramApiClient.escapeHtml(modeLabel)}\n" +
                        "<i>${nowStamp()}</i>"
                }
                pushAlert(context, TelegramSecurePrefs.ALERT_BOOT, msg)
            } else {
                val msg = if (vi) {
                    "🟡 <b>SCR01 đã mở máy</b> — đang chờ hoàn thành Root…\n<i>${nowStamp()}</i>"
                } else {
                    "🟡 <b>SCR01 booted</b> — waiting for Root…\n<i>${nowStamp()}</i>"
                }
                pushAlert(context, TelegramSecurePrefs.ALERT_BOOT, msg)
                watchLateRootReady(context.applicationContext)
            }
        }

        fun notifyRootReadyLate(context: Context) {
            if (!bootRootNotified.compareAndSet(false, true)) return
            val vi = isVietnamese(context)
            val msg = if (vi) {
                "✅ <b>SCR01 đã hoàn thành Root (uid=0)</b>\n<i>${nowStamp()}</i>"
            } else {
                "✅ <b>SCR01 Root ready (uid=0)</b>\n<i>${nowStamp()}</i>"
            }
            pushAlert(context, TelegramSecurePrefs.ALERT_BOOT, msg)
        }

        private fun watchLateRootReady(appCtx: Context) {
            pushScope.launch {
                val ready = withTimeoutOrNull(3 * 60_000L) {
                    RootBridge.state.first { it == RootConnectionState.CONNECTED }
                    true
                } ?: false
                if (ready) {
                    notifyRootReadyLate(appCtx)
                }
            }
        }

        fun notifyBootRootReady(context: Context) =
            notifyBootStatus(context, rootReady = true, soc = null, dohOn = false, modeLabel = "--")
    }
}
