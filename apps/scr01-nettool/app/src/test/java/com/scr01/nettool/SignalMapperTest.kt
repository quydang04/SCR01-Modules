package com.scr01.nettool

import com.scr01.nettool.signal.SignalMapper
import com.scr01.nettool.signal.SignalQuality
import cz.mroczis.netmonster.core.model.Network
import cz.mroczis.netmonster.core.model.band.AggregatedBandLte
import cz.mroczis.netmonster.core.model.band.BandLte
import cz.mroczis.netmonster.core.model.band.BandNr
import cz.mroczis.netmonster.core.model.cell.CellLte
import cz.mroczis.netmonster.core.model.cell.CellNr
import cz.mroczis.netmonster.core.model.connection.NoneConnection
import cz.mroczis.netmonster.core.model.connection.PrimaryConnection
import cz.mroczis.netmonster.core.model.connection.SecondaryConnection
import cz.mroczis.netmonster.core.model.signal.SignalLte
import cz.mroczis.netmonster.core.model.signal.SignalNr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalMapperTest {

    @Test
    fun classifyRsrp_and_Sinr_thresholds() {
        assertEquals(SignalQuality.EXCELLENT, SignalMapper.classifyRsrp(-80.0))
        assertEquals(SignalQuality.GOOD, SignalMapper.classifyRsrp(-90.0))
        assertEquals(SignalQuality.FAIR, SignalMapper.classifyRsrp(-100.0))
        assertEquals(SignalQuality.POOR, SignalMapper.classifyRsrp(-112.0))
        assertEquals(SignalQuality.UNKNOWN, SignalMapper.classifyRsrp(null))

        assertEquals(SignalQuality.EXCELLENT, SignalMapper.classifySinr(24.0))
        assertEquals(SignalQuality.GOOD, SignalMapper.classifySinr(15.0))
        assertEquals(SignalQuality.FAIR, SignalMapper.classifySinr(5.0))
        assertEquals(SignalQuality.POOR, SignalMapper.classifySinr(-3.0))
        assertEquals(SignalQuality.UNKNOWN, SignalMapper.classifySinr(null))
    }

    @Test
    fun formatBandwidthKhz_formatsCleanly() {
        assertEquals("20 MHz", SignalMapper.formatBandwidthKhz(20000))
        assertEquals("1.4 MHz", SignalMapper.formatBandwidthKhz(1400))
        assertEquals("100 MHz", SignalMapper.formatBandwidthKhz(100000))
        assertNull(SignalMapper.formatBandwidthKhz(null))
        assertNull(SignalMapper.formatBandwidthKhz(0))

        val (labels, total) = SignalMapper.formatTotalBandwidthKhz(listOf(20000, 100000))
        assertEquals(listOf("20 MHz", "100 MHz"), labels)
        assertEquals("20 + 100 MHz (120 MHz)", total)
    }

    @Test
    fun mapCellsToSnapshot_detects5gNsaResolvesNrBandAndSortsNeighbors() {
        val net = Network.map("452", "02")
        val pcc = CellLte(
            network = net,
            eci = 156866828,
            tac = 6165,
            pci = 344,
            band = BandLte(1300, 3, "B3"),
            aggregatedBands = listOf(AggregatedBandLte(1, "B1")),
            bandwidth = 20000,
            signal = SignalLte(rssi = -67, rsrp = -76.0, rsrq = -10.0, cqi = 14, snr = 15.0, timingAdvance = 2),
            connectionStatus = PrimaryConnection(),
            subscriptionId = 1,
            timestamp = 1000L
        )
        // Simulate SCR01 RIL returning null band number/name for NR ARFCN 647328
        val sccNr = CellNr(
            network = net,
            nci = 999L,
            tac = 6165,
            pci = 279,
            band = BandNr(647328, 0, null, null),
            signal = SignalNr(null, null, null, -91, -11, 18, null),
            connectionStatus = SecondaryConnection(false),
            subscriptionId = 1,
            timestamp = 1000L
        )
        val weakNbr = CellLte(
            network = net,
            eci = null,
            tac = null,
            pci = 22,
            band = BandLte(500, 1, "B1"),
            aggregatedBands = emptyList(),
            bandwidth = null,
            signal = SignalLte(null, -110.0, -14.0, null, null, null),
            connectionStatus = NoneConnection(),
            subscriptionId = 1,
            timestamp = 1000L
        )
        val strongNbr = CellLte(
            network = net,
            eci = null,
            tac = null,
            pci = 33,
            band = BandLte(1300, 3, "B3"),
            aggregatedBands = emptyList(),
            bandwidth = null,
            signal = SignalLte(null, -94.0, -10.0, null, null, null),
            connectionStatus = NoneConnection(),
            subscriptionId = 1,
            timestamp = 1000L
        )

        val snap = SignalMapper.mapCellsToSnapshot(
            cells = listOf(weakNbr, pcc, sccNr, strongNbr),
            operatorName = "VinaPhone",
            hasPermission = true,
            locationEnabled = true,
            nowMs = 1234L,
            cellBandwidthsKhz = listOf(20000, 100000)
        )

        assertEquals("5G NSA", snap.networkModeBadge)
        assertEquals("VinaPhone", snap.operatorName)
        assertEquals("452-02", snap.plmn)
        assertEquals("20 + 100 MHz (120 MHz)", snap.totalBandwidthMhz)
        assertNotNull(snap.nrSecondaryCell)
        assertEquals("n78", snap.nrSecondaryCell!!.bandLabel)
        assertEquals("100 MHz", snap.nrSecondaryCell!!.bandwidthMhz)
        assertEquals(3709.9, snap.nrSecondaryCell!!.frequencyMhz!!, 0.1)
        assertTrue(snap.caBands.contains("B3"))
        assertTrue(snap.caBands.contains("n78"))
        assertEquals(2, snap.neighborCells.size)
        assertEquals(33, snap.neighborCells[0].pci)
        assertEquals(22, snap.neighborCells[1].pci)

        assertEquals(4, snap.allCells.size)
        assertEquals("4G LTE", snap.allCells[0].techDetailLabel)
        assertEquals("5G NR · NSA", snap.allCells[1].techDetailLabel)
        assertEquals("3× 4G, 1× 5G", snap.cellCountSummary)
    }
}
