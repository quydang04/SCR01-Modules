package com.scr01.utilities.sms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.TaskStackBuilder
import com.scr01.utilities.MainActivity
import com.scr01.utilities.R

object SmsNotificationHelper {

    const val CHANNEL_ID = "scr01_sms_inbox_v2"
    private const val LEGACY_CHANNEL_ID = "scr01_sms_inbox"
    const val KEY_QUICK_REPLY = "key_quick_reply"
    const val ACTION_COPY_OTP = "com.scr01.utilities.ACTION_COPY_OTP"
    const val ACTION_MARK_READ = "com.scr01.utilities.ACTION_MARK_READ"
    const val ACTION_QUICK_REPLY = "com.scr01.utilities.ACTION_QUICK_REPLY"
    const val EXTRA_OTP = "otp"
    const val EXTRA_THREAD_ID = "thread_id"
    const val EXTRA_ADDRESS = "address"

    fun notificationIdFor(threadId: Long, sender: String): Int {
        val seed = if (threadId > 0L) threadId.toInt() else sender.hashCode()
        return 2000 + (seed and 0x7FFF)
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.sms_notif_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0L, 180L, 100L, 180L)
                enableLights(true)
                setShowBadge(true)
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), audioAttrs)
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun cancelForThread(context: Context, threadId: Long, sender: String = "") {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(notificationIdFor(threadId, sender))
        if (sender.isNotBlank() && threadId > 0L) {
            nm.cancel(notificationIdFor(-1L, sender))
        }
    }

    fun cancelAllSms(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                nm.activeNotifications
                    .filter { it.notification.channelId == CHANNEL_ID }
                    .forEach { nm.cancel(it.id) }
            }
        }
    }

    fun showIncomingNotification(context: Context, threadId: Long, sender: String, body: String) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = notificationIdFor(threadId, sender)

        val inboxIntent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_TAB, "sms")
        val threadIntent = Intent(context, SmsThreadActivity::class.java)
            .putExtra(SmsThreadActivity.EXTRA_THREAD_ID, threadId)
            .putExtra(SmsThreadActivity.EXTRA_ADDRESS, sender)

        val openPending = TaskStackBuilder.create(context)
            .addNextIntent(inboxIntent)
            .addNextIntent(threadIntent)
            .getPendingIntent(
                notifId,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tab_sms)
            .setContentTitle(sender)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(openPending)

        // 1. Inline Quick Reply (RemoteInput REQUIRES mutable PendingIntent on Android 12+)
        val replyFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val replyPending = PendingIntent.getBroadcast(
            context,
            notifId + 20_000,
            Intent(context, SmsStatusReceiver::class.java)
                .setAction(ACTION_QUICK_REPLY)
                .putExtra(EXTRA_THREAD_ID, threadId)
                .putExtra(EXTRA_ADDRESS, sender),
            replyFlags
        )
        val remoteInput = RemoteInput.Builder(KEY_QUICK_REPLY)
            .setLabel(context.getString(R.string.sms_hint_message))
            .build()
        val replyAction = NotificationCompat.Action.Builder(
            0,
            context.getString(R.string.sms_notif_reply),
            replyPending
        ).addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()
        builder.addAction(replyAction)

        // 2. Mark as read
        val markReadPending = PendingIntent.getBroadcast(
            context,
            notifId + 40_000,
            Intent(context, SmsStatusReceiver::class.java)
                .setAction(ACTION_MARK_READ)
                .putExtra(EXTRA_THREAD_ID, threadId)
                .putExtra(EXTRA_ADDRESS, sender),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(0, context.getString(R.string.sms_notif_mark_read), markReadPending)

        // 3. Copy OTP if detected
        val otp = SmsRepository.extractOtp(body)
        if (!otp.isNullOrEmpty()) {
            val copyPending = PendingIntent.getBroadcast(
                context,
                notifId + 60_000 + (otp.hashCode() and 0x0FFF),
                Intent(context, SmsStatusReceiver::class.java)
                    .setAction(ACTION_COPY_OTP)
                    .putExtra(EXTRA_OTP, otp)
                    .putExtra(EXTRA_THREAD_ID, threadId)
                    .putExtra(EXTRA_ADDRESS, sender),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, context.getString(R.string.sms_copy_otp, otp), copyPending)
        }

        nm.notify(notifId, builder.build())
    }
}
