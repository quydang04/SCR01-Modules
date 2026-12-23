package com.scr01.nettool.signal

import java.util.Locale

data class ResolvedBand(
    val bandLabel: String,
    val frequencyMhz: Double,
    val duplex: String
)

object RfFrequencyResolver {

    private data class LteBandRange(
        val band: String,
        val fLowMhz: Double,
        val nLow: Int,
        val nHigh: Int,
        val duplex: String
    )

    private val lteRanges = listOf(
        LteBandRange("B1", 2110.0, 0, 599, "FDD"),
        LteBandRange("B2", 1930.0, 600, 1199, "FDD"),
        LteBandRange("B3", 1805.0, 1200, 1949, "FDD"),
        LteBandRange("B4", 2110.0, 1950, 2399, "FDD"),
        LteBandRange("B5", 869.0, 2400, 2649, "FDD"),
        LteBandRange("B7", 2620.0, 2750, 3449, "FDD"),
        LteBandRange("B8", 925.0, 3450, 3799, "FDD"),
        LteBandRange("B18", 860.0, 5850, 5999, "FDD"),
        LteBandRange("B19", 875.0, 6000, 6149, "FDD"),
        LteBandRange("B20", 791.0, 6150, 6449, "FDD"),
        LteBandRange("B26", 859.0, 8690, 9039, "FDD"),
        LteBandRange("B28", 758.0, 9210, 9659, "FDD"),
        LteBandRange("B38", 2570.0, 37750, 38249, "TDD"),
        LteBandRange("B39", 1880.0, 38250, 38649, "TDD"),
        LteBandRange("B40", 2300.0, 38650, 39649, "TDD"),
        LteBandRange("B41", 2496.0, 39650, 41589, "TDD"),
        LteBandRange("B42", 3400.0, 41590, 43589, "TDD")
    )

    fun resolveLteEarfcn(earfcn: Int?): ResolvedBand? {
        if (earfcn == null || earfcn < 0) return null
        val range = lteRanges.firstOrNull { earfcn in it.nLow..it.nHigh } ?: return null
        val freq = range.fLowMhz + 0.1 * (earfcn - range.nLow)
        return ResolvedBand(
            bandLabel = range.band,
            frequencyMhz = Math.round(freq * 10.0) / 10.0,
            duplex = range.duplex
        )
    }

    fun resolveNrArfcn(nrarfcn: Int?): ResolvedBand? {
        if (nrarfcn == null || nrarfcn < 0 || nrarfcn > 3279165) return null
        val freq = when {
            nrarfcn <= 599999 -> 0.005 * nrarfcn
            nrarfcn <= 2016666 -> 3000.0 + 0.015 * (nrarfcn - 600000)
            else -> 24250.08 + 0.06 * (nrarfcn - 2016667)
        }
        val rounded = Math.round(freq * 10.0) / 10.0
        val (band, duplex) = when {
            rounded in 758.0..803.0 -> "n28" to "FDD"
            rounded in 869.0..894.0 -> "n5" to "FDD"
            rounded in 925.0..960.0 -> "n8" to "FDD"
            rounded in 1805.0..1880.0 -> "n3" to "FDD"
            rounded in 2110.0..2170.0 -> "n1" to "FDD"
            rounded in 2300.0..2400.0 -> "n40" to "TDD"
            rounded in 2496.0..2690.0 -> {
                if (rounded in 2620.0..2690.0) "n7/n41" to "FDD/TDD" else "n41" to "TDD"
            }
            rounded in 3300.0..3800.0 -> "n78" to "TDD"
            rounded in 3800.0..4200.0 -> "n77" to "TDD"
            rounded in 4400.0..5000.0 -> "n79" to "TDD"
            else -> "NR" to "TDD"
        }
        return ResolvedBand(
            bandLabel = band,
            frequencyMhz = rounded,
            duplex = duplex
        )
    }

    fun formatFrequencyMhz(freqMhz: Double?): String? {
        if (freqMhz == null || freqMhz <= 0.0) return null
        val isWhole = freqMhz == Math.floor(freqMhz)
        return if (isWhole) {
            "${freqMhz.toInt()} MHz"
        } else {
            String.format(Locale.US, "%.1f MHz", freqMhz)
        }
    }

    fun estimateLteDistanceMeters(ta: Int?): Int? {
        if (ta == null || ta < 0 || ta == Int.MAX_VALUE) return null
        return ta * 78
    }

    fun rsrpProgress(rsrp: Double?): Int {
        if (rsrp == null) return 0
        return (((rsrp - (-125.0)) / 60.0) * 100.0).toInt().coerceIn(0, 100)
    }

    fun rsrqProgress(rsrq: Double?): Int {
        if (rsrq == null) return 0
        return (((rsrq - (-20.0)) / 17.0) * 100.0).toInt().coerceIn(0, 100)
    }

    fun sinrProgress(sinr: Double?): Int {
        if (sinr == null) return 0
        return (((sinr - (-5.0)) / 35.0) * 100.0).toInt().coerceIn(0, 100)
    }

    fun rssiProgress(rssi: Int?): Int {
        if (rssi == null) return 0
        return (((rssi - (-110.0)) / 60.0) * 100.0).toInt().coerceIn(0, 100)
    }

    fun signalBars(rsrp: Double?): Int = when {
        rsrp == null -> 0
        rsrp >= -85.0 -> 4
        rsrp >= -95.0 -> 3
        rsrp >= -105.0 -> 2
        rsrp >= -120.0 -> 1
        else -> 0
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val bps = bytesPerSec.coerceAtLeast(0L)
        return when {
            bps < 1000L -> "$bps B/s"
            bps < 125_000L -> String.format(Locale.US, "%.1f KB/s", bps / 1024.0)
            else -> String.format(Locale.US, "%.2f Mbps", (bps * 8.0) / 1_000_000.0)
        }
    }

    fun formatDistance(meters: Int?): String? {
        if (meters == null || meters < 0) return null
        return if (meters >= 1000) {
            String.format(Locale.US, "%.2f km", meters / 1000.0)
        } else {
            "~$meters m"
        }
    }
}
