package com.scr01.utilities

import com.scr01.utilities.tweaks.DataUsageEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DataUsageParserTest {

    @Test
    fun parsesXtStatsOnlyAndExcludesImsNonMetered() {
        val sample = """
            Active interfaces:
              iface=rmnet0 ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}]
            Dev stats:
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=-1 set=ALL tag=0x0
                  st=1798000000 rb=999999 rp=100 tb=999999 tp=100 op=0
            Xt stats:
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=false, defaultNetwork=false}] uid=-1 set=ALL tag=0x0
                  st=1798000000 rb=50000 rp=10 tb=50000 tp=10 op=0
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=-1 set=ALL tag=0x0
                  st=1798000000 rb=1000 rp=1 tb=2000 tp=2 op=0
                  st=1798003600 rb=3000 rp=3 tb=4000 tp=4 op=0
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=-1 set=DEFAULT tag=0x0
                  st=1798000000 rb=1000 rp=1 tb=2000 tp=2 op=0
              ident=[{type=WIFI, metered=false}] uid=-1 set=ALL tag=0x0
                  st=1798000000 rb=888888 rp=10 tb=888888 tp=10 op=0
            UID stats:
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=10123 set=FOREGROUND tag=0x0
                  st=1798000000 rb=777777 rp=5 tb=777777 tp=5 op=0
        """.trimIndent()

        val buckets = DataUsageEngine.parseNetstatsBuckets(sample, preferredSubIdPrefix = "452021")
        assertEquals(2, buckets.size)
        assertEquals(10_000L, buckets.sumOf { it.totalBytes })
    }

    @Test
    fun parsesMhsSettingsWithBackupFallback() {
        val raw = """
            mhs_data_usage_month_max=200.0
            mhs_data_usage_days_max=null
            mhs_data_usage_month_start_billing=null
            scr01_bak_mhs_data_usage_month_max=150.0
            scr01_bak_mhs_data_usage_days_max=25.0
            scr01_bak_mhs_data_usage_month_start_billing=15
        """.trimIndent()

        val cfg = DataUsageEngine.parseMhsSettingsOutput(raw)
        assertTrue(cfg.syncedFromMhs)
        assertEquals(200.0, cfg.monthMaxGb, 0.01)
        assertEquals(25.0, cfg.daysMaxGb, 0.01)
        assertEquals(15, cfg.billingStartDay)
    }

    @Test
    fun defaultsWhenMhsSettingsMissing() {
        val cfg = DataUsageEngine.parseMhsSettingsOutput("mhs_data_usage_month_max=null\n")
        assertFalse(cfg.syncedFromMhs)
        assertEquals(150.0, cfg.monthMaxGb, 0.01)
        assertEquals(15.0, cfg.daysMaxGb, 0.01)
        assertEquals(1, cfg.billingStartDay)
    }

    @Test
    fun cycleAndThreeDayWindowsComputeCorrectly() {
        val cal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 10, 12, 0, 0) }
        val (_, cycleLabel) = DataUsageEngine.startOfCycleWindow(cal.timeInMillis, resetDay = 15)
        assertEquals("15/11~14/12", cycleLabel)

        val (_, cycleLabel2) = DataUsageEngine.startOfCycleWindow(cal.timeInMillis, resetDay = 5)
        assertEquals("05/12~04/01", cycleLabel2)

        val (_, d3Label) = DataUsageEngine.startOfThreeDayWindow(cal.timeInMillis)
        assertEquals("08/12~10/12", d3Label)
    }

    @Test
    fun progressBarFormatsAccurately() {
        assertEquals("█████░░░░░ 50.0%", DataUsageEngine.renderProgressBar(50.0, 10))
        assertEquals("██████████ 120.5%", DataUsageEngine.renderProgressBar(120.5, 10))
    }

    @Test
    fun parsesNsmCsvAndFormatsSiDecimalBytes() {
        assertEquals(Triple(100L, 200L, 300L), DataUsageEngine.parseNsmCsv("100,200,300"))
        assertEquals("32.81 GB", DataUsageEngine.formatDecimalBytes(32_810_000_000L))
        assertEquals("843.9 MB", DataUsageEngine.formatDecimalBytes(843_900_000L))
        assertEquals("10.2 MB", DataUsageEngine.formatDecimalBytes(10_200_000L))
    }
}
