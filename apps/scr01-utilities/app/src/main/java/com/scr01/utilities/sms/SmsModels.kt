package com.scr01.utilities.sms

data class SmsThread(
    val threadId: Long,
    val address: String,
    val snippet: String,
    val dateMs: Long,
    val unreadCount: Int,
    val totalCount: Int
)

data class SmsMessageItem(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    val type: Int,   // 1 = inbox, 2 = sent, 3 = draft, 4 = outbox, 5 = failed
    val status: Int,
    val read: Boolean
) {
    val isOutgoing: Boolean get() = type != 1
}
