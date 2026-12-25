package com.scr01.utilities.telegram

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelegramAuditLogger(context: Context) {

    private val file = File(context.applicationContext.filesDir, "telegram_audit.log")
    private val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US)
    private var approxLines = -1

    @Synchronized
    fun log(action: String, detail: String = "") {
        runCatching {
            val safeDetail = redact(detail).take(200)
            val line = "${fmt.format(Date())} | $action" + if (safeDetail.isNotEmpty()) " | $safeDetail" else ""
            if (approxLines < 0) {
                approxLines = if (file.exists()) file.useLines { it.count() } else 0
            }
            // Lightweight append-only write (protects eMMC from rewriting entire file every event)
            FileOutputStream(file, true).use { out ->
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
            }
            approxLines++
            if (approxLines > COMPACT_THRESHOLD) {
                val trimmed = file.readLines(Charsets.UTF_8).takeLast(MAX_LINES)
                file.writeText(trimmed.joinToString("\n") + "\n", Charsets.UTF_8)
                approxLines = trimmed.size
            }
        }
    }

    @Synchronized
    fun readTail(count: Int = 25): String = runCatching {
        if (!file.exists()) return "(no audit entries)"
        file.readLines(Charsets.UTF_8).takeLast(count).joinToString("\n")
    }.getOrDefault("(read error)")

    @Synchronized
    fun clear() {
        runCatching {
            if (file.exists()) file.delete()
            approxLines = 0
        }
    }

    companion object {
        private const val MAX_LINES = 100
        private const val COMPACT_THRESHOLD = 150
        private val TOKEN_REGEX = Regex("(?<!\\d)\\d{6,12}:[A-Za-z0-9_-]{20,60}")

        fun redact(input: String): String = TOKEN_REGEX.replace(input, "***TOKEN_REDACTED***")
    }
}
