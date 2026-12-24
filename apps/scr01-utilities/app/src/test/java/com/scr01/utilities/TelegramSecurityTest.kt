package com.scr01.utilities

import com.scr01.utilities.sms.SmsRepository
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
}
