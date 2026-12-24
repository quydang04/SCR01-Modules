package com.scr01.utilities.root

object SysNodeAllowlist {
    const val BATT_SLATE_MODE = "/sys/class/power_supply/battery/batt_slate_mode"

    // Empirically verified on live SCR01 (2026-12-24):
    // - batt_slate_mode: ONLY safe, reversible cutoff node (0 <-> 1).
    // - store_mode: EXCLUDED! Latching bug on SCR01 sec-battery (writing 0 fails to clear 1).
    // - siop_level: EXCLUDED! Does not stop charging on SCR01.
    private val WRITABLE_NODES: Map<String, Regex> = mapOf(
        BATT_SLATE_MODE to Regex("^[01]$")
    )

    fun isAllowedWrite(path: String, value: String): Boolean {
        val rule = WRITABLE_NODES[path] ?: return false
        return rule.matches(value.trim())
    }
}
