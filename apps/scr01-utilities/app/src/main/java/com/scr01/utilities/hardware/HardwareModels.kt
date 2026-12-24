package com.scr01.utilities.hardware

enum class HardwareTab {
    OVERVIEW,
    SOC_GPU,
    BATTERY_THERMAL,
    RAM_EMMC,
    NETWORK_MODEM,
    SYSTEM_IC
}

data class HwRow(
    val label: String,
    val value: String,
    val highlightColorRes: Int? = null
)

data class HwCard(
    val title: String,
    val rows: List<HwRow>
)

data class HardwareSnapshot(
    val cardsByTab: Map<HardwareTab, List<HwCard>>,
    val hasCellPermissions: Boolean,
    val updatedAtMs: Long
)
