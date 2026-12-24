package com.scr01.utilities

import com.scr01.utilities.sms.SmsNotificationHelper
import com.scr01.utilities.sms.SmsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsHelperTest {

    @Test
    fun notificationIdIsDeterministicAndBounded() {
        val a = SmsNotificationHelper.notificationIdFor(42L, "VinaPhone")
        val b = SmsNotificationHelper.notificationIdFor(42L, "Other")
        val c = SmsNotificationHelper.notificationIdFor(-1L, "888")
        assertEquals(a, b)
        assertTrue(a >= 2000)
        assertTrue(c >= 2000)
        assertNotEquals(a, c)
    }

    @Test
    fun extractsVietnameseAndStandardOtpCodes() {
        assertEquals("482910", SmsRepository.extractOtp("Ma xac thuc OTP cua ban la 482910. Khong chia se."))
        assertEquals("123456", SmsRepository.extractOtp("VCB: Ma OTP 123456 de xac nhan giao dich."))
        assertEquals("9081", SmsRepository.extractOtp("Your verification code is: 9081"))
        assertNull(SmsRepository.extractOtp("Dung luong con lai 3699 MB, su dung den 23/12/2026."))
    }

    @Test
    fun clampsFutureSmscTimestampToNow() {
        val now = 1_798_086_616_000L
        val plus14h = now + 50_400_000L
        val twoMinsAgo = now - 120_000L
        assertEquals(now, SmsRepository.sanitizeSentTimestamp(plus14h, now))
        assertEquals(twoMinsAgo, SmsRepository.sanitizeSentTimestamp(twoMinsAgo, now))
        assertEquals(now, SmsRepository.sanitizeSentTimestamp(0L, now))
    }
}
