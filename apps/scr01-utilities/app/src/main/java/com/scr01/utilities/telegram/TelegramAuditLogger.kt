package com.scr01.utilities.telegram

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelegramAuditLogger(context: Context) {

    private val file = File(context.applicationContext.filesDir, "telegram_audit.log")
    private val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US)

    @Synchronized
    fun log(action: String, detail: String = "") {
        runCatching {
            val safeDetail = redact(detail).take(240)
            val line = "${fmt.format(Date())} | $action" + if (safeDetail.isNotEmpty()) " | $safeDetail" else ""
            val existing = if (file.exists()) file.readLines(Charsets.UTF_8) else emptyList()
            val updated = (existing + line).takeLast(MAX_LINES)
            file.writeText(updated.joinToString("\n") + "\n", Charsets.UTF_8)
        }
    }

    @Synchronized
    fun readTail(count: Int = 30): String = runCatching {
        if (!file.exists()) return "(no audit entries)"
        file.readLines(Charsets.UTF_8).takeLast(count).joinToString("\n")
    }.getOrDefault("(read error)")

    companion object {
        private const val MAX_LINES = 500
        private val TOKEN_REGEX = Regex("(?<!\\d)\\d{6,12}:[A-Za-z0-9_-]{20,60}")

        fun redact(input: String): String = TOKEN_REGEX.replace(input, "***TOKEN_REDACTED***")
    }
}
