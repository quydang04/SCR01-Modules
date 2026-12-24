package com.scr01.utilities.sms

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SendSmsResult(
    val msgId: Long,
    val threadId: Long
)

class SmsRepository(private val context: Context) {

    private val appCtx = context.applicationContext
    private val prefs by lazy { appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    fun loadPinnedThreadIds(): Set<Long> =
        prefs.getStringSet(KEY_PINNED_THREADS, emptySet())
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet()
            ?: emptySet()

    fun setPinned(threadIds: Collection<Long>, pinned: Boolean) {
        val current = loadPinnedThreadIds().toMutableSet()
        if (pinned) current.addAll(threadIds) else current.removeAll(threadIds.toSet())
        prefs.edit().putStringSet(KEY_PINNED_THREADS, current.map { it.toString() }.toSet()).apply()
    }

    suspend fun loadThreads(query: String = ""): List<SmsThread> = withContext(Dispatchers.IO) {
        val grouped = linkedMapOf<Long, MutableList<SmsMessageItem>>()
        runCatching {
            val uri = Uri.parse("content://sms")
            val projection = arrayOf("_id", "thread_id", "address", "body", "date", "type", "status", "read")
            appCtx.contentResolver.query(uri, projection, null, null, "date DESC")?.use { c ->
                val idxId = c.getColumnIndexOrThrow("_id")
                val idxThread = c.getColumnIndexOrThrow("thread_id")
                val idxAddr = c.getColumnIndexOrThrow("address")
                val idxBody = c.getColumnIndexOrThrow("body")
                val idxDate = c.getColumnIndexOrThrow("date")
                val idxType = c.getColumnIndexOrThrow("type")
                val idxStatus = c.getColumnIndexOrThrow("status")
                val idxRead = c.getColumnIndexOrThrow("read")
                var rows = 0
                while (c.moveToNext() && rows < 800) {
                    rows++
                    val item = SmsMessageItem(
                        id = c.getLong(idxId),
                        threadId = c.getLong(idxThread),
                        address = c.getString(idxAddr).orEmpty(),
                        body = c.getString(idxBody).orEmpty(),
                        dateMs = c.getLong(idxDate),
                        type = c.getInt(idxType),
                        status = c.getInt(idxStatus),
                        read = c.getInt(idxRead) != 0
                    )
                    grouped.getOrPut(item.threadId) { mutableListOf() }.add(item)
                }
            }
        }
        val q = query.trim().lowercase()
        grouped.mapNotNull { (threadId, msgs) ->
            val latest = msgs.firstOrNull() ?: return@mapNotNull null
            if (q.isNotEmpty() && !latest.address.lowercase().contains(q) &&
                msgs.none { it.body.lowercase().contains(q) }
            ) return@mapNotNull null
            SmsThread(
                threadId = threadId,
                address = latest.address.ifBlank { "(unknown)" },
                snippet = latest.body,
                dateMs = latest.dateMs,
                unreadCount = msgs.count { !it.read && it.type == 1 },
                totalCount = msgs.size
            )
        }.sortedByDescending { it.dateMs }
    }

    suspend fun loadMessages(threadId: Long): List<SmsMessageItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SmsMessageItem>()
        runCatching {
            val uri = Uri.parse("content://sms")
            val projection = arrayOf("_id", "thread_id", "address", "body", "date", "type", "status", "read")
            appCtx.contentResolver.query(
                uri, projection, "thread_id = ?", arrayOf(threadId.toString()), "date ASC"
            )?.use { c ->
                val idxId = c.getColumnIndexOrThrow("_id")
                val idxThread = c.getColumnIndexOrThrow("thread_id")
                val idxAddr = c.getColumnIndexOrThrow("address")
                val idxBody = c.getColumnIndexOrThrow("body")
                val idxDate = c.getColumnIndexOrThrow("date")
                val idxType = c.getColumnIndexOrThrow("type")
                val idxStatus = c.getColumnIndexOrThrow("status")
                val idxRead = c.getColumnIndexOrThrow("read")
                while (c.moveToNext()) {
                    list.add(
                        SmsMessageItem(
                            id = c.getLong(idxId),
                            threadId = c.getLong(idxThread),
                            address = c.getString(idxAddr).orEmpty(),
                            body = c.getString(idxBody).orEmpty(),
                            dateMs = c.getLong(idxDate),
                            type = c.getInt(idxType),
                            status = c.getInt(idxStatus),
                            read = c.getInt(idxRead) != 0
                        )
                    )
                }
            }
        }
        list
    }

    suspend fun markThreadRead(threadId: Long) = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp() || threadId <= 0L) return@withContext
        runCatching {
            val values = ContentValues().apply { put("read", 1) }
            appCtx.contentResolver.update(
                Uri.parse("content://sms"),
                values,
                "thread_id = ? AND read = 0",
                arrayOf(threadId.toString())
            )
        }
    }

    suspend fun markThreadUnread(threadId: Long) = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp() || threadId <= 0L) return@withContext
        runCatching {
            val latestInboxId = appCtx.contentResolver.query(
                Uri.parse("content://sms"),
                arrayOf("_id"),
                "thread_id = ? AND type = 1",
                arrayOf(threadId.toString()),
                "date DESC"
            )?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else -1L
            } ?: -1L
            if (latestInboxId > 0L) {
                val values = ContentValues().apply { put("read", 0) }
                appCtx.contentResolver.update(
                    Uri.parse("content://sms"),
                    values,
                    "_id = ?",
                    arrayOf(latestInboxId.toString())
                )
            }
        }
    }

    suspend fun markAllRead(): Int = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp()) return@withContext 0
        runCatching {
            val values = ContentValues().apply { put("read", 1) }
            appCtx.contentResolver.update(
                Uri.parse("content://sms"),
                values,
                "read = 0",
                null
            )
        }.getOrDefault(0)
    }

    suspend fun deleteThread(threadId: Long): Boolean = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp()) return@withContext false
        runCatching {
            appCtx.contentResolver.delete(
                Uri.parse("content://sms"),
                "thread_id = ?",
                arrayOf(threadId.toString())
            ) > 0
        }.getOrDefault(false)
    }

    suspend fun deleteThreads(threadIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp() || threadIds.isEmpty()) return@withContext 0
        var deleted = 0
        threadIds.forEach { tid ->
            if (deleteThread(tid)) deleted++
        }
        setPinned(threadIds, pinned = false)
        deleted
    }

    suspend fun deleteMessage(msgId: Long): Boolean = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp() || msgId <= 0L) return@withContext false
        runCatching {
            appCtx.contentResolver.delete(
                Uri.parse("content://sms"),
                "_id = ?",
                arrayOf(msgId.toString())
            ) > 0
        }.getOrDefault(false)
    }

    suspend fun deleteMessages(msgIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp() || msgIds.isEmpty()) return@withContext 0
        var deleted = 0
        msgIds.forEach { id ->
            if (deleteMessage(id)) deleted++
        }
        deleted
    }

    suspend fun findThreadIdByAddress(address: String): Long = withContext(Dispatchers.IO) {
        val cleanAddr = address.trim()
        if (cleanAddr.isEmpty()) return@withContext -1L
        runCatching {
            appCtx.contentResolver.query(
                Uri.parse("content://sms"),
                arrayOf("thread_id"),
                "address = ?",
                arrayOf(cleanAddr),
                "date DESC"
            )?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
    }

    fun isDefaultSmsApp(): Boolean =
        Telephony.Sms.getDefaultSmsPackage(appCtx) == appCtx.packageName

    suspend fun sendSms(address: String, body: String): Result<SendSmsResult> = withContext(Dispatchers.IO) {
        val cleanAddr = address.trim()
        val cleanBody = body.trim()
        if (cleanAddr.isEmpty() || cleanBody.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty address or body"))
        }
        runCatching {
            var resolvedThreadId = runCatching {
                Telephony.Threads.getOrCreateThreadId(appCtx, cleanAddr)
            }.getOrDefault(-1L)

            val msgId = if (isDefaultSmsApp()) {
                val values = ContentValues().apply {
                    put("address", cleanAddr)
                    put("body", cleanBody)
                    put("date", System.currentTimeMillis())
                    put("read", 1)
                    put("type", 2) // sent
                    put("status", Telephony.Sms.STATUS_PENDING)
                    if (resolvedThreadId > 0L) {
                        put("thread_id", resolvedThreadId)
                    }
                }
                val uri = appCtx.contentResolver.insert(Uri.parse("content://sms/sent"), values)
                val id = uri?.lastPathSegment?.toLongOrNull() ?: -1L
                if (uri != null && resolvedThreadId <= 0L) {
                    resolvedThreadId = runCatching {
                        appCtx.contentResolver.query(uri, arrayOf("thread_id"), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getLong(0) else -1L
                        } ?: -1L
                    }.getOrDefault(-1L)
                }
                id
            } else {
                -1L
            }

            val smsMgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appCtx.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }

            val sentIntent = PendingIntent.getBroadcast(
                appCtx,
                msgId.toInt().coerceAtLeast(1),
                Intent(appCtx, SmsStatusReceiver::class.java)
                    .setAction(SmsStatusReceiver.ACTION_SENT)
                    .putExtra(SmsStatusReceiver.EXTRA_MSG_ID, msgId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val deliveredIntent = PendingIntent.getBroadcast(
                appCtx,
                (msgId.toInt().coerceAtLeast(1)) + 10000,
                Intent(appCtx, SmsStatusReceiver::class.java)
                    .setAction(SmsStatusReceiver.ACTION_DELIVERED)
                    .putExtra(SmsStatusReceiver.EXTRA_MSG_ID, msgId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val parts = smsMgr.divideMessage(cleanBody)
            if (parts.size > 1) {
                val sentList = ArrayList<PendingIntent>(parts.size)
                val delivList = ArrayList<PendingIntent>(parts.size)
                for (i in parts.indices) {
                    sentList.add(sentIntent)
                    delivList.add(deliveredIntent)
                }
                smsMgr.sendMultipartTextMessage(cleanAddr, null, parts, sentList, delivList)
            } else {
                smsMgr.sendTextMessage(cleanAddr, null, cleanBody, sentIntent, deliveredIntent)
            }
            SendSmsResult(msgId, resolvedThreadId)
        }
    }

    suspend fun insertIncoming(sender: String, body: String, sentTimestampMs: Long): Pair<Long, Long> = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp()) return@withContext (-1L to -1L)
        runCatching {
            val nowMs = System.currentTimeMillis()
            val safeSentMs = sanitizeSentTimestamp(sentTimestampMs, nowMs)
            var threadId = runCatching {
                Telephony.Threads.getOrCreateThreadId(appCtx, sender)
            }.getOrDefault(-1L)
            val values = ContentValues().apply {
                put("address", sender)
                put("body", body)
                put("date", nowMs)
                put("date_sent", safeSentMs)
                put("read", 0)
                put("seen", 0)
                put("type", 1) // inbox
                if (threadId > 0L) {
                    put("thread_id", threadId)
                }
            }
            val uri = appCtx.contentResolver.insert(Uri.parse("content://sms/inbox"), values)
            val msgId = uri?.lastPathSegment?.toLongOrNull() ?: -1L
            if (uri != null && threadId <= 0L) {
                threadId = runCatching {
                    appCtx.contentResolver.query(uri, arrayOf("thread_id"), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getLong(0) else -1L
                    } ?: -1L
                }.getOrDefault(-1L)
            }
            msgId to threadId
        }.getOrDefault(-1L to -1L)
    }

    /**
     * Repairs incoming SMS rows whose `date` was stored far in the future by carriers
     * with wrong SMSC PDU timezone offsets (e.g., VinaPhone +14h), using official ContentResolver.
     */
    suspend fun repairFutureDates(): Int = withContext(Dispatchers.IO) {
        if (!isDefaultSmsApp()) return@withContext 0
        val nowMs = System.currentTimeMillis()
        val thresholdMs = nowMs + 300_000L
        val smsUri = Uri.parse("content://sms")
        val toFix = mutableListOf<Pair<Long, Long>>()
        runCatching {
            appCtx.contentResolver.query(
                smsUri,
                arrayOf("_id", "date"),
                "date > ?",
                arrayOf(thresholdMs.toString()),
                null
            )?.use { c ->
                val idxId = c.getColumnIndexOrThrow("_id")
                val idxDate = c.getColumnIndexOrThrow("date")
                while (c.moveToNext()) {
                    toFix.add(c.getLong(idxId) to c.getLong(idxDate))
                }
            }
        }
        var fixed = 0
        for ((id, badDate) in toFix) {
            val shifted = badDate - 50_400_000L // undo +14h SMSC offset
            val corrected = if (shifted in (nowMs - 7L * 86_400_000L)..nowMs) shifted else nowMs
            val values = ContentValues().apply {
                put("date", corrected)
                put("date_sent", corrected)
            }
            val updated = runCatching {
                appCtx.contentResolver.update(smsUri, values, "_id = ?", arrayOf(id.toString()))
            }.getOrDefault(0)
            if (updated > 0) fixed++
        }
        if (fixed > 0) {
            runCatching { appCtx.contentResolver.notifyChange(smsUri, null) }
        }
        fixed
    }

    companion object {
        private const val PREFS_NAME = "scr01_sms_prefs"
        private const val KEY_PINNED_THREADS = "pinned_thread_ids"
        private val OTP_KEYWORD = Regex("(?i)(otp|code|mã|ma xac|verification|pin|passcode|token)[^0-9]{0,20}(\\d{4,8})")
        private val OTP_STANDALONE = Regex("\\b(\\d{6}|\\d{4}|\\d{8})\\b")

        fun sanitizeSentTimestamp(sentMs: Long, nowMs: Long): Long =
            if (sentMs in (nowMs - 7L * 86_400_000L)..(nowMs + 300_000L)) sentMs else nowMs

        fun extractOtp(body: String): String? {
            OTP_KEYWORD.find(body)?.groupValues?.getOrNull(2)?.let { return it }
            if (body.length <= 160 && body.contains(Regex("(?i)(otp|code|mã|xác thực|xac thuc|verify|bank|vcb|momo|zalo|google|telegram)"))) {
                OTP_STANDALONE.find(body)?.groupValues?.getOrNull(1)?.let { return it }
            }
            return null
        }
    }
}
