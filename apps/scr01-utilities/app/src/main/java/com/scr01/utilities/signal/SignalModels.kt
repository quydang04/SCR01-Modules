package com.scr01.utilities.signal

enum class SignalQuality {
    EXCELLENT,
    GOOD,
    FAIR,
    POOR,
    UNKNOWN
}

data class CellUiModel(
    val rat: String,
    val techDetailLabel: String = rat,
    val connectionRole: String,
    val isPrimary: Boolean,
    val isSecondary: Boolean,
    val bandLabel: String,
    val frequencyMhz: Double? = null,
    val duplexMode: String? = null,
    val bandwidthMhz: String? = null,
    val arfcn: Int? = null,
    val pci: Int? = null,
    val enbId: Int? = null,
    val sectorId: Int? = null,
    val fullCellId: String? = null,
    val cellIdLabel: String? = null,
    val tacLac: Int? = null,
    val rsrp: Double? = null,
    val rsrq: Double? = null,
    val sinr: Double? = null,
    val rssi: Int? = null,
    val cqi: Int? = null,
    val ta: Int? = null,
    val csiRsrp: Int? = null,
    val csiRsrq: Int? = null,
    val csiSinr: Int? = null,
    val estimatedDistanceMeters: Int? = null,
    val quality: SignalQuality = SignalQuality.UNKNOWN,
    val rsrqQuality: SignalQuality = SignalQuality.UNKNOWN,
    val sinrQuality: SignalQuality = SignalQuality.UNKNOWN
)

data class SignalSnapshot(
    val hasPermission: Boolean,
    val locationEnabled: Boolean,
    val operatorName: String,
    val simCarrierName: String? = null,
    val plmn: String?,
    val networkModeBadge: String,
    val primaryCell: CellUiModel?,
    val nrSecondaryCell: CellUiModel? = null,
    val caBands: List<String> = emptyList(),
    val cellBandwidthsMhz: List<String> = emptyList(),
    val totalBandwidthMhz: String? = null,
    val duplexModeLabel: String? = null,
    val dataStateCode: Int = -1,
    val isRoaming: Boolean = false,
    val rxBytesPerSec: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val secondaryCells: List<CellUiModel> = emptyList(),
    val neighborCells: List<CellUiModel> = emptyList(),
    val fromRootFallback: Boolean = false,
    val vendorMatchSummary: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)
