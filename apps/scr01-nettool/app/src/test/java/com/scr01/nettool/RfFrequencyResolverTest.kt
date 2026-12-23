package com.scr01.nettool

import com.scr01.nettool.signal.RfFrequencyResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RfFrequencyResolverTest {

    @Test
    fun resolveLteEarfcn_resolvesBand3Correctly() {
        val b3 = RfFrequencyResolver.resolveLteEarfcn(1300)
        assertNotNull(b3)
        assertEquals("B3", b3!!.bandLabel)
        assertEquals(1815.0, b3.frequencyMhz, 0.05)
        assertEquals("FDD", b3.duplex)
        assertNull(RfFrequencyResolver.resolveLteEarfcn(-1))
    }

    @Test
    fun resolveNrArfcn_resolvesN78Correctly() {
        val n78 = RfFrequencyResolver.resolveNrArfcn(647328)
        assertNotNull(n78)
        assertEquals("n78", n78!!.bandLabel)
        assertEquals(3709.9, n78.frequencyMhz, 0.1)
        assertEquals("TDD", n78.duplex)
        assertNull(RfFrequencyResolver.resolveNrArfcn(null))
    }

    @Test
    fun distanceAndBarsAndProgress_behaveProperly() {
        assertEquals(156, RfFrequencyResolver.estimateLteDistanceMeters(2))
        assertNull(RfFrequencyResolver.estimateLteDistanceMeters(Int.MAX_VALUE))
        assertEquals("~156 m", RfFrequencyResolver.formatDistance(156))
        assertEquals("1.50 km", RfFrequencyResolver.formatDistance(1500))

        assertEquals(4, RfFrequencyResolver.signalBars(-76.0))
        assertEquals(4, RfFrequencyResolver.signalBars(-85.0))
        assertEquals(3, RfFrequencyResolver.signalBars(-95.0))
        assertEquals(2, RfFrequencyResolver.signalBars(-105.0))
        assertEquals(1, RfFrequencyResolver.signalBars(-115.0))
        assertEquals(0, RfFrequencyResolver.signalBars(-125.0))
        assertEquals(0, RfFrequencyResolver.signalBars(null))

        assertEquals(0, RfFrequencyResolver.rsrpProgress(-140.0))
        assertEquals(100, RfFrequencyResolver.rsrpProgress(-50.0))
        assertEquals("1.3 KB/s", RfFrequencyResolver.formatSpeed(1331L))
        assertEquals("8.00 Mbps", RfFrequencyResolver.formatSpeed(1_000_000L))
    }
}
