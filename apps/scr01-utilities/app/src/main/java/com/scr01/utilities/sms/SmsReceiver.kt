package com.scr01.utilities.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.scr01.utilities.telegram.TelegramBotService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Telephony.Sms.Intents.SMS_DELIVER_ACTION &&
            action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION
        ) return

        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (msgs.isNullOrEmpty()) return

        val sender = msgs.first().displayOriginatingAddress ?: "Unknown"
        val body = msgs.joinToString(separator = "") { it.displayMessageBody.orEmpty() }
        val sentTs = msgs.first().timestampMillis
        val appCtx = context.applicationContext
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = SmsRepository(appCtx)
                val isDefault = repo.isDefaultSmsApp()
                if (action == Telephony.Sms.Intents.SMS_DELIVER_ACTION && isDefault) {
                    val (_, threadId) = repo.insertIncoming(sender, body, sentTs)
                    if (!SmsThreadActivity.isThreadOpen(threadId, sender)) {
                        SmsNotificationHelper.showIncomingNotification(appCtx, threadId, sender, body)
                    }
                    TelegramBotService.notifyIncomingSms(appCtx, sender, body)
                } else if (action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION && !isDefault) {
                    TelegramBotService.notifyIncomingSms(appCtx, sender, body)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_COPY_OTP = SmsNotificationHelper.ACTION_COPY_OTP
        const val EXTRA_OTP = SmsNotificationHelper.EXTRA_OTP
    }
}
