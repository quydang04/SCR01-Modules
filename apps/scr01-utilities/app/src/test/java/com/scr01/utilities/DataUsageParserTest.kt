package com.scr01.utilities

import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.tweaks.DataUsageEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class DataUsageParserTest {

    @Test
    fun parsesOnlyMeteredDefaultAllBucketsAndIgnoresImsAndDefaultSet() {
        val sample = """
            Dev stats:
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=false, defaultNetwork=false}] uid=-1 set=ALL tag=0x0
                NetworkStatsHistory: bucketDuration=3600
                  st=1798000000 rb=9999 rp=1 tb=9999 tp=1 op=0
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=-1 set=ALL tag=0x0
                NetworkStatsHistory: bucketDuration=3600
                  st=1798003600 rb=1000 rp=10 tb=500 tp=5 op=0
                  st=1798007200 rb=2000 rp=20 tb=1000 tp=10 op=0
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=-1 set=DEFAULT tag=0x0
                NetworkStatsHistory: bucketDuration=3600
                  st=1798003600 rb=5000 rp=50 tb=0 tp=0 op=0
            Xt stats:
              ident=[{type=MOBILE, subType=100, subscriberId=452021..., metered=true, defaultNetwork=true}] uid=-1 set=ALL tag=0x0
                NetworkStatsHistory: bucketDuration=3600
                  st=1798003600 rb=88888 rp=1 tb=88888 tp=1 op=0
        """.trimIndent()

        val buckets = DataUsageEngine.parseNetstatsBuckets(sample)
        assertEquals(2, buckets.size)
        assertEquals(4500L, buckets.sumOf { it.totalBytes })
    }

    @Test
    fun formatsCycleKeyAndIsoDateAsDmy() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 24, 11, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val (_, key) = DataUsageEngine.startOfCycleSec(cal.timeInMillis, resetDay = 1)
        assertEquals("01/12/2026", key)
        assertEquals("01/11/2022", HardwareParsers.formatIsoDateToDmy("2022-11-01"))
        assertEquals("custom", HardwareParsers.formatIsoDateToDmy("custom"))
    }
}
