package com.scr01.utilities

import com.scr01.utilities.sms.SmsRepository
import com.scr01.utilities.telegram.TelegramApiClient
import com.scr01.utilities.telegram.TelegramAuditLogger
import com.scr01.utilities.telegram.TelegramCommandRouter
import com.scr01.utilities.telegram.TelegramConfirmStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramSecurityTest {

    @Test
    fun tokenRedactionWorks() {
        val leaked = "POST https://api.telegram.org/bot000000000:AAFAKEFAKEFAKEFAKEFAKEFAKEFAKEFAKE00/sendMessage"
        val cleaned = TelegramAuditLogger.redact(leaked)
        assertTrue(!cleaned.contains("AAFAKEFAKEFAKEFAKEFAKEFAKEFAKEFAKE00"))
        assertTrue(cleaned.contains("TOKEN_REDACTED"))
    }

    @Test
    fun confirmNonceExpiresCorrectly() = runBlocking {
        val store = TelegramConfirmStore(ttlMs = 60_000L)
        val p = store.create("reboot", nowMs = 1_000L) { "ok" }
        assertNull(store.consume(p.nonce, nowMs = 62_000L))
        val p2 = store.create("reboot", nowMs = 1_000L) { "ok" }
        assertNotNull(store.consume(p2.nonce, nowMs = 5_000L))
        assertNull(store.consume(p2.nonce, nowMs = 5_500L)) // single-use
    }

    @Test
    fun filenameSanitizerBlocksTraversal() {
        assertEquals("evil.apk", TelegramCommandRouter.sanitizeFilename("../../dir/evil.apk"))
        assertEquals("a_b_c.txt", TelegramCommandRouter.sanitizeFilename("a b;c.txt"))
    }

    @Test
    fun otpExtractionWorksForVietnameseAndEnglish() {
        assertEquals("482910", SmsRepository.extractOtp("Ma xac thuc OTP cua ban la 482910."))
        assertEquals("7731", SmsRepository.extractOtp("Your verification code is 7731"))
        assertNull(SmsRepository.extractOtp("Chao ban, toi nay an com nhe!"))
    }

    @Test
    fun sendSyntaxNumberParsingWorks() {
        assertEquals("DATA" to "888", TelegramCommandRouter.parseSendArgs("/send DATA 888"))
        assertEquals("KTTK 4G" to "191", TelegramCommandRouter.parseSendArgs("/send KTTK 4G 191"))
        assertEquals("Xin chao" to "+84912345678", TelegramCommandRouter.parseSendArgs("/send Xin chao +84912345678"))
        assertNull(TelegramCommandRouter.parseSendArgs("/send 888"))
        assertNull(TelegramCommandRouter.parseSendArgs("/send DATA abc"))
        assertNull(TelegramCommandRouter.parseSendArgs("/send"))
    }

    @Test
    fun escapeHtmlEscapesSpecialChars() {
        assertEquals("&lt;b&gt;A &amp; B&lt;/b&gt;", TelegramApiClient.escapeHtml("<b>A & B</b>"))
    }

    @Test
    fun wifiAndSignalCommandsAreNoLongerRemoved() {
        assertTrue("/wifi" !in TelegramCommandRouter.REMOVED_COMMANDS)
        assertTrue("/clients" !in TelegramCommandRouter.REMOVED_COMMANDS)
        assertTrue("/data" !in TelegramCommandRouter.REMOVED_COMMANDS)
        assertTrue("/signal" !in TelegramCommandRouter.REMOVED_COMMANDS)
        assertTrue("/block" in TelegramCommandRouter.REMOVED_COMMANDS)
        assertTrue("/sh" in TelegramCommandRouter.BANNED_COMMANDS)
    }

    @Test
    fun fastTelegramClientClampsTimeoutsAndDoesNotRetry() {
        val fast = com.scr01.utilities.net.SharedHttpClients.newFastTelegramClient(1_200L)
        assertEquals(1_200, fast.callTimeoutMillis)
        assertEquals(1_200, fast.connectTimeoutMillis)
        assertEquals(1_200, fast.readTimeoutMillis)
        assertEquals(false, fast.retryOnConnectionFailure)

        val clampedLow = com.scr01.utilities.net.SharedHttpClients.newFastTelegramClient(50L)
        assertEquals(500, clampedLow.callTimeoutMillis)
        assertEquals(500, clampedLow.connectTimeoutMillis)

        com.scr01.utilities.net.SharedHttpClients.evictTelegramConnections()
    }
}
