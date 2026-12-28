package com.scr01.utilities

import com.scr01.utilities.tweaks.CarrierPlanRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarrierPlanParserTest {

    @Test
    fun detectsVietnameseCarrierProfilesIncludingMobifone9199() {
        val vina = CarrierPlanRepository.profileForOperator("45202", "VinaPhone")
        assertEquals("888", vina?.shortcode)
        assertEquals("DATA", vina?.keyword)

        val viettel = CarrierPlanRepository.profileForOperator("45204", "VIETTEL")
        assertEquals("191", viettel?.shortcode)
        assertEquals("KTTK", viettel?.keyword)

        val mobi = CarrierPlanRepository.profileForOperator("45201", "MobiFone")
        assertEquals("9199", mobi?.shortcode)
        assertEquals("KT ALL", mobi?.keyword)
        assertTrue(mobi?.inboxAddresses?.contains("9199") == true)
    }

    @Test
    fun parsesRealVinaphone888SmsAndSkipsUnrelatedNotice() {
        val sms = "Quy khach dang su dung goi 12THAGA70N. Dung luong toc do cao con lai la 4742 MB, su dung den 23:59 25/12/2026. CSKH: 18001091(0d)."
        val info = CarrierPlanRepository.parseCarrierSms("888", sms, 1798202266728L)
        assertNotNull(info)
        assertFalse(info!!.noActivePlan)
        assertEquals("VinaPhone", info.carrierName)
        assertEquals("12THAGA70N", info.planName)
        assertEquals("4.74 GB (4742 MB)", info.remainingLabel)
        assertEquals("23:59 25/12/2026", info.expiryText)
        assertNotNull(info.expiryEpochMs)

        // Sub-SIM notice must be skipped
        assertNull(CarrierPlanRepository.parseCarrierSms("888", "TB cua QK dang su dung 1 SIM phu. SIM-1 1181485720", 1L))

        // No active plan notice
        val none = CarrierPlanRepository.parseCarrierSms(
            "888",
            "Quy khach hien khong dang ky su dung goi cuoc. Vui long soan tin CTKM gui 900.",
            2L
        )
        assertNotNull(none)
        assertTrue(none!!.noActivePlan)
    }

    @Test
    fun parsesViettelAndMobifoneFormats() {
        val vt = CarrierPlanRepository.parseCarrierSms(
            "191",
            "Quy khach dang su dung goi SD135. Luu luong con lai 4.5 GB, HSD 23:59 ngay 15/01/2027.",
            10L
        )
        assertEquals("Viettel", vt?.carrierName)
        assertEquals("SD135", vt?.planName)
        assertEquals("4.50 GB", vt?.remainingLabel)
        assertEquals("23:59 15/01/2027", vt?.expiryText)

        val mb = CarrierPlanRepository.parseCarrierSms(
            "9199",
            "Quy khach dang su dung goi C90N, dung luong con lai 2,5 GB su dung den 20/01/2027.",
            20L
        )
        assertEquals("MobiFone", mb?.carrierName)
        assertEquals("C90N", mb?.planName)
        assertEquals("2.50 GB", mb?.remainingLabel)
        assertEquals("20/01/2027", mb?.expiryText)
    }

    @Test
    fun formatsExpiryCountdownCorrectly() {
        val now = 1_000_000_000_000L
        assertEquals("🔴 Đã hết hạn", CarrierPlanRepository.formatExpiryCountdown(now - 60_000L, now, true))
        assertEquals("⚠️ còn 5 giờ", CarrierPlanRepository.formatExpiryCountdown(now + 5 * 3_600_000L, now, true))
        assertEquals("⚠️ còn 2 ngày", CarrierPlanRepository.formatExpiryCountdown(now + 2 * 86_400_000L + 1000L, now, true))
        assertEquals("còn 10 ngày", CarrierPlanRepository.formatExpiryCountdown(now + 10 * 86_400_000L + 1000L, now, true))
    }
}
