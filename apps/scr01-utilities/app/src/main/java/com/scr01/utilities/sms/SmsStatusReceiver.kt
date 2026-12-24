package com.scr01.utilities.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.widget.Toast
import androidx.core.app.RemoteInput
import com.scr01.utilities.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SmsStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            SmsNotificationHelper.ACTION_COPY_OTP -> {
                val otp = intent.getStringExtra(SmsNotificationHelper.EXTRA_OTP).orEmpty()
                if (otp.isNotEmpty()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("OTP", otp))
                    Toast.makeText(context, context.getString(R.string.sms_copy_otp_toast, otp), Toast.LENGTH_SHORT).show()
                }
                return
            }
            SmsNotificationHelper.ACTION_MARK_READ -> {
                val threadId = intent.getLongExtra(SmsNotificationHelper.EXTRA_THREAD_ID, -1L)
                val address = intent.getStringExtra(SmsNotificationHelper.EXTRA_ADDRESS).orEmpty()
                val appCtx = context.applicationContext
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val repo = SmsRepository(appCtx)
                        val resolvedId = if (threadId > 0L) threadId else repo.findThreadIdByAddress(address)
                        if (resolvedId > 0L) {
                            repo.markThreadRead(resolvedId)
                        }
                        SmsNotificationHelper.cancelForThread(appCtx, resolvedId, address)
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
            SmsNotificationHelper.ACTION_QUICK_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(SmsNotificationHelper.KEY_QUICK_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                val threadId = intent.getLongExtra(SmsNotificationHelper.EXTRA_THREAD_ID, -1L)
                val address = intent.getStringExtra(SmsNotificationHelper.EXTRA_ADDRESS).orEmpty()
                if (replyText.isEmpty() || address.isEmpty()) return

                val appCtx = context.applicationContext
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val repo = SmsRepository(appCtx)
                        val res = repo.sendSms(address, replyText)
                        val resolvedId = if (threadId > 0L) threadId else repo.findThreadIdByAddress(address)
                        if (resolvedId > 0L) {
                            repo.markThreadRead(resolvedId)
                        }
                        SmsNotificationHelper.cancelForThread(appCtx, resolvedId, address)
                        withContext(Dispatchers.Main) {
                            res.onSuccess {
                                Toast.makeText(
                                    appCtx,
                                    appCtx.getString(R.string.sms_notif_replied_toast, address),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }.onFailure { err ->
                                Toast.makeText(
                                    appCtx,
                                    appCtx.getString(R.string.sms_send_failed, err.message ?: "unknown"),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
        }

        val msgId = intent.getLongExtra(EXTRA_MSG_ID, -1L)
        if (msgId <= 0) return
        if (Telephony.Sms.getDefaultSmsPackage(context) != context.packageName) return

        val values = ContentValues()
        when (action) {
            ACTION_SENT -> {
                if (resultCode == Activity.RESULT_OK) {
                    values.put("status", Telephony.Sms.STATUS_NONE)
                    values.put("type", Telephony.Sms.MESSAGE_TYPE_SENT)
                } else {
                    values.put("status", Telephony.Sms.STATUS_FAILED)
                    values.put("type", Telephony.Sms.MESSAGE_TYPE_FAILED)
                }
            }
            ACTION_DELIVERED -> {
                if (resultCode == Activity.RESULT_OK) {
                    values.put("status", Telephony.Sms.STATUS_COMPLETE)
                }
            }
            else -> return
        }
        runCatching {
            val smsUri = Uri.parse("content://sms")
            context.contentResolver.update(
                smsUri,
                values,
                "_id = ?",
                arrayOf(msgId.toString())
            )
            context.contentResolver.notifyChange(smsUri, null)
        }
    }

    companion object {
        const val ACTION_SENT = "com.scr01.utilities.ACTION_SMS_SENT"
        const val ACTION_DELIVERED = "com.scr01.utilities.ACTION_SMS_DELIVERED"
        const val EXTRA_MSG_ID = "msg_id"
    }
}
