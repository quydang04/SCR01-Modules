package com.scr01.nettool.signal

import cz.mroczis.netmonster.core.model.cell.CellCdma
import cz.mroczis.netmonster.core.model.cell.CellGsm
import cz.mroczis.netmonster.core.model.cell.CellLte
import cz.mroczis.netmonster.core.model.cell.CellNr
import cz.mroczis.netmonster.core.model.cell.CellTdscdma
import cz.mroczis.netmonster.core.model.cell.CellWcdma
import cz.mroczis.netmonster.core.model.cell.ICell
import cz.mroczis.netmonster.core.model.connection.PrimaryConnection
import cz.mroczis.netmonster.core.model.connection.SecondaryConnection
import java.util.Locale

object SignalMapper {

    fun classifyRsrp(rsrp: Double?): SignalQuality = when {
        rsrp == null -> SignalQuality.UNKNOWN
        rsrp >= -85.0 -> SignalQuality.EXCELLENT
        rsrp >= -95.0 -> SignalQuality.GOOD
        rsrp >= -105.0 -> SignalQuality.FAIR
        else -> SignalQuality.POOR
    }

    fun classifyRsrq(rsrq: Double?): SignalQuality = when {
        rsrq == null -> SignalQuality.UNKNOWN
        rsrq >= -10.0 -> SignalQuality.EXCELLENT
        rsrq >= -14.0 -> SignalQuality.GOOD
        rsrq >= -17.0 -> SignalQuality.FAIR
        else -> SignalQuality.POOR
    }

    fun classifySinr(sinr: Double?): SignalQuality = when {
        sinr == null -> SignalQuality.UNKNOWN
        sinr >= 20.0 -> SignalQuality.EXCELLENT
        sinr >= 13.0 -> SignalQuality.GOOD
        sinr >= 0.0 -> SignalQuality.FAIR
        else -> SignalQuality.POOR
    }

    fun formatBandwidthKhz(bwKhz: Int?): String? {
        if (bwKhz == null || bwKhz <= 0) return null
        val mhz = bwKhz / 1000.0
        return if (bwKhz % 1000 == 0) {
            "${bwKhz / 1000} MHz"
        } else {
            val formatted = String.format(Locale.US, "%.1f", mhz).removeSuffix(".0")
            "$formatted MHz"
        }
    }

    fun formatTotalBandwidthKhz(bwsKhz: List<Int>): Pair<List<String>, String?> {
        val valid = bwsKhz.filter { it > 0 && it < 500_000 }
        if (valid.isEmpty()) return emptyList<String>() to null
        val labels = valid.mapNotNull { formatBandwidthKhz(it) }
        val totalKhz = valid.sum()
        val totalStr = if (valid.size == 1) {
            labels.first()
        } else {
            val shortParts = valid.map {
                if (it % 1000 == 0) "${it / 1000}" else String.format(Locale.US, "%.1f", it / 1000.0)
            }
            "${shortParts.joinToString(" + ")} MHz (${formatBandwidthKhz(totalKhz)})"
        }
        return labels to totalStr
    }

    fun formatCellCountSummary(allCells: List<CellUiModel>): String {
        if (allCells.isEmpty()) return "--"
        val c4g = allCells.count { it.rat == "LTE" }
        val c5g = allCells.count { it.rat == "NR" }
        val c3g = allCells.count { it.rat == "WCDMA" || it.rat == "TD-SCDMA" }
        val c2g = allCells.count { it.rat == "GSM" || it.rat == "CDMA" }
        return buildList {
            if (c4g > 0) add("${c4g}× 4G")
            if (c5g > 0) add("${c5g}× 5G")
            if (c3g > 0) add("${c3g}× 3G")
            if (c2g > 0) add("${c2g}× 2G")
        }.joinToString(", ").ifEmpty { "${allCells.size}" }
    }

    fun mapCellsToSnapshot(
        cells: List<ICell>,
        operatorName: String,
        hasPermission: Boolean,
        locationEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        cellBandwidthsKhz: List<Int> = emptyList(),
        duplexModeLabel: String? = null,
        dataStateCode: Int = -1,
        isRoaming: Boolean = false,
        simCarrierName: String? = null,
        mobileIp: String? = null,
        hotspotIp: String? = null,
        rxBytesPerSec: Long = 0L,
        txBytesPerSec: Long = 0L,
        fallbackPlmn: String? = null
    ): SignalSnapshot {
        val primaryRaw = cells.firstOrNull { it.connectionStatus is PrimaryConnection }
        val secondaryRaw = cells.filter { it.connectionStatus is SecondaryConnection }
        val neighborRaw = cells.filter {
            it.connectionStatus !is PrimaryConnection && it.connectionStatus !is SecondaryConnection
        }

        val (bwLabels, totalBw) = formatTotalBandwidthKhz(cellBandwidthsKhz)

        val primaryUi = primaryRaw?.let { toUiModel(it) }?.let { ui ->
            if (ui.bandwidthMhz == null && bwLabels.isNotEmpty()) {
                ui.copy(bandwidthMhz = bwLabels.first())
            } else {
                ui
            }
        }
        val secondaryUi = secondaryRaw.map { toUiModel(it) }
        val nrSccCandidate = secondaryUi
            .filter { it.rat == "NR" }
            .maxByOrNull { it.rsrp ?: -999.0 }
        val nrSecondary = nrSccCandidate?.let { nr ->
            if (nr.bandwidthMhz == null && bwLabels.size >= 2) {
                nr.copy(bandwidthMhz = bwLabels[1])
            } else {
                nr
            }
        }
        val adjustedSecondaryUi = secondaryUi.map { cell ->
            if (nrSecondary != null && cell.rat == "NR" && cell.pci == nrSecondary.pci && cell.arfcn == nrSecondary.arfcn) {
                nrSecondary
            } else {
                cell
            }
        }

        val neighborUi = neighborRaw
            .map { toUiModel(it) }
            .sortedWith(
                compareByDescending<CellUiModel> { it.rsrp ?: it.rssi?.toDouble() ?: -999.0 }
            )

        val allCells = buildList {
            primaryUi?.let { add(it) }
            addAll(adjustedSecondaryUi)
            addAll(neighborUi)
        }

        val caBands = linkedSetOf<String>()
        primaryUi?.bandLabel?.takeIf { it != "--" && it.isNotBlank() }?.let { caBands.add(it) }
        if (primaryRaw is CellLte) {
            primaryRaw.aggregatedBands.forEach { agg ->
                val label = agg.number?.let { "B$it" } ?: agg.name
                if (label.isNotBlank()) caBands.add(label)
            }
        }
        adjustedSecondaryUi.forEach { cell ->
            if (cell.bandLabel != "--" && cell.bandLabel.isNotBlank()) {
                caBands.add(cell.bandLabel)
            }
        }

        val hasSecondaryNr = secondaryRaw.any { it is CellNr }
        val hasSecondaryLte = secondaryRaw.any { it is CellLte }
        val hasExtraCa = caBands.size > 1
        val networkModeBadge = resolveNetworkModeBadge(primaryRaw, hasSecondaryNr, hasSecondaryLte, hasExtraCa)

        val primaryPlmn = primaryRaw?.network?.let { net ->
            val mcc = net.mcc
            val mnc = net.mnc
            if (!mcc.isNullOrBlank() && !mnc.isNullOrBlank()) "$mcc-$mnc" else null
        }
        val plmn = primaryPlmn ?: fallbackPlmn

        return SignalSnapshot(
            hasPermission = hasPermission,
            locationEnabled = locationEnabled,
            operatorName = operatorName.ifBlank { "--" },
            simCarrierName = simCarrierName?.takeIf { it.isNotBlank() },
            plmn = plmn,
            networkModeBadge = networkModeBadge,
            primaryCell = primaryUi,
            nrSecondaryCell = nrSecondary,
            caBands = caBands.toList(),
            cellBandwidthsMhz = bwLabels,
            totalBandwidthMhz = totalBw,
            duplexModeLabel = duplexModeLabel ?: primaryUi?.duplexMode,
            dataStateCode = dataStateCode,
            isRoaming = isRoaming,
            mobileIp = mobileIp,
            hotspotIp = hotspotIp,
            rxBytesPerSec = rxBytesPerSec,
            txBytesPerSec = txBytesPerSec,
            allCells = allCells,
            cellCountSummary = formatCellCountSummary(allCells),
            secondaryCells = adjustedSecondaryUi,
            neighborCells = neighborUi,
            updatedAtMs = nowMs
        )
    }

    internal fun resolveNetworkModeBadge(
        primary: ICell?,
        hasSecondaryNr: Boolean,
        hasSecondaryLte: Boolean,
        hasAggregatedBands: Boolean
    ): String = when (primary) {
        is CellNr -> "5G SA"
        is CellLte -> when {
            hasSecondaryNr -> "5G NSA"
            hasSecondaryLte || hasAggregatedBands -> "4G+ CA"
            else -> "4G LTE"
        }
        is CellWcdma -> "3G WCDMA"
        is CellGsm -> "2G GSM"
        is CellTdscdma -> "3G TD-SCDMA"
        is CellCdma -> "2G/3G CDMA"
        null -> if (hasSecondaryNr) "5G NSA" else "--"
        else -> "--"
    }

    fun toUiModel(cell: ICell): CellUiModel {
        val isPrimary = cell.connectionStatus is PrimaryConnection
        val isSecondary = cell.connectionStatus is SecondaryConnection
        val role = when {
            isPrimary -> "PCC"
            isSecondary -> "SCC"
            else -> "NBR"
        }

        return when (cell) {
            is CellLte -> {
                val rsrp = cell.signal.rsrp
                val rsrq = cell.signal.rsrq
                val sinr = cell.signal.snr
                val earfcn = cell.band?.downlinkEarfcn
                val resolved = RfFrequencyResolver.resolveLteEarfcn(earfcn)
                val band = cell.band?.number?.let { "B$it" }
                    ?: cell.band?.name?.takeIf { it.isNotBlank() }
                    ?: resolved?.bandLabel
                    ?: "--"
                val cellId = when {
                    cell.enb != null && cell.cid != null -> "${cell.enb}-${cell.cid}"
                    cell.eci != null -> cell.eci.toString()
                    else -> null
                }
                CellUiModel(
                    rat = "LTE",
                    techDetailLabel = "4G LTE",
                    connectionRole = role,
                    isPrimary = isPrimary,
                    isSecondary = isSecondary,
                    bandLabel = band,
                    frequencyMhz = resolved?.frequencyMhz,
                    duplexMode = resolved?.duplex,
                    bandwidthMhz = formatBandwidthKhz(cell.bandwidth),
                    arfcn = earfcn,
                    pci = cell.pci,
                    enbId = cell.enb,
                    sectorId = cell.cid,
                    fullCellId = cell.eci?.toString(),
                    cellIdLabel = cellId,
                    tacLac = cell.tac,
                    rsrp = rsrp,
                    rsrq = rsrq,
                    sinr = sinr,
                    rssi = cell.signal.rssi,
                    cqi = cell.signal.cqi,
                    ta = cell.signal.timingAdvance,
                    estimatedDistanceMeters = RfFrequencyResolver.estimateLteDistanceMeters(cell.signal.timingAdvance),
                    quality = classifyRsrp(rsrp),
                    rsrqQuality = classifyRsrq(rsrq),
                    sinrQuality = classifySinr(sinr)
                )
            }
            is CellNr -> {
                val rsrp = (cell.signal.ssRsrp ?: cell.signal.csiRsrp)?.toDouble()
                val rsrq = (cell.signal.ssRsrq ?: cell.signal.csiRsrq)?.toDouble()
                val sinr = (cell.signal.ssSinr ?: cell.signal.csiSinr)?.toDouble()
                val arfcn = cell.band?.downlinkArfcn
                val resolved = RfFrequencyResolver.resolveNrArfcn(arfcn)
                val band = cell.band?.number?.let { "n$it" }
                    ?: cell.band?.name?.takeIf { it.isNotBlank() }
                    ?: resolved?.bandLabel
                    ?: "--"
                val freqMhz = cell.band?.downlinkFrequency?.takeIf { it > 0 }?.let { it / 1000.0 }
                    ?: resolved?.frequencyMhz
                val nrLabel = when {
                    isPrimary -> "5G NR · SA"
                    isSecondary -> "5G NR · NSA"
                    else -> "5G NR"
                }
                CellUiModel(
                    rat = "NR",
                    techDetailLabel = nrLabel,
                    connectionRole = role,
                    isPrimary = isPrimary,
                    isSecondary = isSecondary,
                    bandLabel = band,
                    frequencyMhz = freqMhz,
                    duplexMode = resolved?.duplex,
                    bandwidthMhz = null,
                    arfcn = arfcn,
                    pci = cell.pci,
                    enbId = null,
                    sectorId = null,
                    fullCellId = cell.nci?.toString(),
                    cellIdLabel = cell.nci?.toString(),
                    tacLac = cell.tac,
                    rsrp = rsrp,
                    rsrq = rsrq,
                    sinr = sinr,
                    rssi = null,
                    cqi = null,
                    ta = cell.signal.timingAdvance,
                    csiRsrp = cell.signal.csiRsrp,
                    csiRsrq = cell.signal.csiRsrq,
                    csiSinr = cell.signal.csiSinr,
                    estimatedDistanceMeters = null,
                    quality = classifyRsrp(rsrp),
                    rsrqQuality = classifyRsrq(rsrq),
                    sinrQuality = classifySinr(sinr)
                )
            }
            is CellWcdma -> {
                val rscp = cell.signal.rscp?.toDouble()
                val band = cell.band?.number?.let { "B$it" } ?: cell.band?.name ?: "--"
                CellUiModel(
                    rat = "WCDMA",
                    techDetailLabel = "3G WCDMA",
                    connectionRole = role,
                    isPrimary = isPrimary,
                    isSecondary = isSecondary,
                    bandLabel = band,
                    arfcn = cell.band?.downlinkUarfcn,
                    pci = cell.psc,
                    fullCellId = cell.ci?.toString(),
                    cellIdLabel = cell.ci?.toString(),
                    tacLac = cell.lac,
                    rsrp = rscp,
                    rsrq = cell.signal.ecno?.toDouble(),
                    rssi = cell.signal.rssi,
                    quality = classifyRsrp(rscp)
                )
            }
            is CellGsm -> {
                val rssi = cell.signal.rssi
                val band = cell.band?.name ?: "--"
                CellUiModel(
                    rat = "GSM",
                    techDetailLabel = "2G GSM",
                    connectionRole = role,
                    isPrimary = isPrimary,
                    isSecondary = isSecondary,
                    bandLabel = band,
                    arfcn = cell.band?.arfcn,
                    pci = cell.bsic,
                    fullCellId = cell.cid?.toString(),
                    cellIdLabel = cell.cid?.toString(),
                    tacLac = cell.lac,
                    rsrp = rssi?.toDouble(),
                    rssi = rssi,
                    ta = cell.signal.timingAdvance,
                    quality = classifyRsrp(rssi?.toDouble())
                )
            }
            is CellTdscdma -> {
                val rscp = cell.signal.rscp?.toDouble()
                CellUiModel(
                    rat = "TD-SCDMA",
                    techDetailLabel = "3G TD-SCDMA",
                    connectionRole = role,
                    isPrimary = isPrimary,
                    isSecondary = isSecondary,
                    bandLabel = cell.band?.name ?: "--",
                    arfcn = cell.band?.downlinkUarfcn,
                    pci = cell.cpid,
                    fullCellId = cell.cid?.toString(),
                    cellIdLabel = cell.cid?.toString(),
                    tacLac = cell.lac,
                    rsrp = rscp,
                    rssi = cell.signal.rssi,
                    quality = classifyRsrp(rscp)
                )
            }
            is CellCdma -> {
                val rssi = cell.signal.cdmaRssi
                CellUiModel(
                    rat = "CDMA",
                    techDetailLabel = "2G/3G CDMA",
                    connectionRole = role,
                    isPrimary = isPrimary,
                    isSecondary = isSecondary,
                    bandLabel = "--",
                    pci = cell.bid,
                    fullCellId = cell.sid.toString(),
                    cellIdLabel = cell.sid.toString(),
                    tacLac = cell.nid,
                    rsrp = rssi?.toDouble(),
                    rsrq = cell.signal.cdmaEcio?.toDouble(),
                    rssi = rssi,
                    quality = classifyRsrp(rssi?.toDouble())
                )
            }
            else -> CellUiModel(
                rat = "--",
                techDetailLabel = "--",
                connectionRole = role,
                isPrimary = isPrimary,
                isSecondary = isSecondary,
                bandLabel = "--"
            )
        }
    }
}
