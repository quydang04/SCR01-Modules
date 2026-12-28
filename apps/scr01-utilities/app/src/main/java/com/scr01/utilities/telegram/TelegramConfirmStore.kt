package com.scr01.utilities.telegram

import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

data class PendingConfirmation(
    val nonce: String,
    val description: String,
    val expiresAtMs: Long,
    val returnTarget: String? = null,
    val action: suspend () -> String
)

class TelegramConfirmStore(private val ttlMs: Long = 60_000L) {
    private val map = ConcurrentHashMap<String, PendingConfirmation>()
    private val rng = SecureRandom()

    fun create(
        description: String,
        nowMs: Long = System.currentTimeMillis(),
        returnTarget: String? = null,
        action: suspend () -> String
    ): PendingConfirmation {
        purgeExpired(nowMs)
        val bytes = ByteArray(6)
        rng.nextBytes(bytes)
        val nonce = bytes.joinToString("") { "%02x".format(it) }
        val pending = PendingConfirmation(nonce, description, nowMs + ttlMs, returnTarget, action)
        map[nonce] = pending
        return pending
    }

    fun consume(nonce: String, nowMs: Long = System.currentTimeMillis()): PendingConfirmation? {
        purgeExpired(nowMs)
        val item = map.remove(nonce) ?: return null
        return if (nowMs <= item.expiresAtMs) item else null
    }

    fun cancel(nonce: String): Boolean = map.remove(nonce) != null

    fun cancelAndGet(nonce: String): PendingConfirmation? = map.remove(nonce)

    private fun purgeExpired(nowMs: Long) {
        map.entries.removeIf { it.value.expiresAtMs < nowMs }
    }
}
