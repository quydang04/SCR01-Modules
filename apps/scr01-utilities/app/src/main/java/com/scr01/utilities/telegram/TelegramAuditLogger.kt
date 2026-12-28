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
    private val ringBuffer = ArrayDeque<String>(MAX_LINES)
    private var seeded = false
    private var approxLines = -1

    @Synchronized
    private fun ensureSeededLocked() {
        if (seeded) return
        seeded = true
        runCatching {
            if (!file.exists()) {
                approxLines = 0
                return
            }
            val lines = file.readLines(Charsets.UTF_8)
            approxLines = lines.size
            lines.takeLast(MAX_LINES).forEach { ringBuffer.addLast(it) }
        }.onFailure {
            approxLines = 0
        }
    }

    /**
     * Logs an event to the in-RAM ring buffer (visible via `/log`).
     * Only writes to eMMC (`telegram_audit.log`) when [persist] is true
     * (reserved for critical security, confirmed, or file-transfer events).
     */
    @Synchronized
    fun log(action: String, detail: String = "", persist: Boolean = false) {
        ensureSeededLocked()
        val safeDetail = redact(detail).take(200)
        val line = "${fmt.format(Date())} | $action" + if (safeDetail.isNotEmpty()) " | $safeDetail" else ""
        if (ringBuffer.size >= MAX_LINES) ringBuffer.removeFirst()
        ringBuffer.addLast(line)

        if (!persist) return

        runCatching {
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
    fun readTail(count: Int = 25): String {
        ensureSeededLocked()
        if (ringBuffer.isEmpty()) return "(no audit entries)"
        return ringBuffer.takeLast(count.coerceAtLeast(1)).joinToString("\n")
    }

    @Synchronized
    fun clear() {
        ringBuffer.clear()
        seeded = true
        runCatching {
            if (file.exists()) file.delete()
            approxLines = 0
        }
    }

    companion object {
        private const val MAX_LINES = 80
        private const val COMPACT_THRESHOLD = 150
        private val TOKEN_REGEX = Regex("(?<!\\d)\\d{6,12}:[A-Za-z0-9_-]{20,60}")

        fun redact(input: String): String = TOKEN_REGEX.replace(input, "***TOKEN_REDACTED***")
    }
}
