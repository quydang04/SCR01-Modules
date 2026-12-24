package com.scr01.utilities.hardware

import java.util.Locale

object HardwareParsers {

    // Verified bogus / unconnected thermal zones on SCR01 (docs/scr01_hardware_survey.md)
    val IGNORED_THERMAL_ZONES = setOf("thermal_zone0", "thermal_zone5", "thermal_zone22")
    val IGNORED_THERMAL_TYPES = setOf("mtktsbattery", "mtktspa", "mtk-fg-battery")

    fun parseVoltageUvToVolts(raw: String): Double? {
        val uv = raw.trim().toLongOrNull() ?: return null
        return uv / 1_000_000.0
    }

    fun parseCurrentUaToMa(raw: String): Double? {
        val ua = raw.trim().toLongOrNull() ?: return null
        return ua / 1_000.0
    }

    fun parseTempTenthsC(raw: String): Double? {
        val t = raw.trim().toLongOrNull() ?: return null
        if (t <= -1000 || t >= 2000) return null
        return t / 10.0
    }

    fun parseTempMilliC(raw: String): Double? {
        val t = raw.trim().toLongOrNull() ?: return null
        if (t <= -100_000 || t >= 150_000) return null
        return t / 1000.0
    }

    fun formatPowerWatts(voltageV: Double?, currentMa: Double?): String {
        if (voltageV == null || currentMa == null) return "--"
        val watts = voltageV * (currentMa / 1000.0)
        return String.format(Locale.US, "%.2f W", watts)
    }

    fun isValidThermalZone(zoneName: String, zoneType: String): Boolean {
        if (zoneName in IGNORED_THERMAL_ZONES) return false
        if (zoneType in IGNORED_THERMAL_TYPES) return false
        return true
    }

    fun labelForThermalType(type: String): String = when (type) {
        "mtktscpu" -> "CPU (mtktscpu)"
        "mtktsAP" -> "AP / Board (mtktsAP)"
        "mtktsbtsmdpa" -> "4G Modem PA (btsmdpa)"
        "mtktsbtsnrpa" -> "5G NR PA (btsnrpa)"
        "mtktswmt" -> "Wi-Fi / Connsys (wmt)"
        "mtktscharger" -> "Charger IC MT6360"
        "mtktspmic" -> "PMIC MT6359"
        "battery" -> "Battery (zone25)"
        "ac" -> "AC / USB Input"
        else -> type
    }

    fun decodeEmmcLifeTime(raw: String): String {
        val parts = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "--"
        fun bucket(hex: String): String {
            val v = hex.removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: return hex
            return when (v) {
                0 -> "N/A"
                in 1..10 -> "${(v - 1) * 10}–${v * 10}%"
                11 -> ">100% (Exceeded)"
                else -> hex
            }
        }
        return if (parts.size >= 2) {
            "SLC ${bucket(parts[0])} · MLC ${bucket(parts[1])}"
        } else {
            bucket(parts[0])
        }
    }

    fun decodeEmmcPreEol(raw: String): String {
        val v = raw.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: return raw.ifBlank { "--" }
        return when (v) {
            1 -> "Normal (0x01)"
            2 -> "Warning (0x02)"
            3 -> "Urgent (0x03)"
            else -> raw.trim()
        }
    }

    fun formatIsoDateToDmy(raw: String): String {
        val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").matchEntire(raw.trim()) ?: return raw
        return "${m.groupValues[3]}/${m.groupValues[2]}/${m.groupValues[1]}"
    }

    fun parseCpuStatTotals(procStat: String): Pair<Long, Long>? {
        val line = procStat.lineSequence().firstOrNull { it.startsWith("cpu ") } ?: return null
        val nums = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return null
        val total = nums.sum()
        val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
        return total to idle
    }

    fun parseMemInfoKb(memInfo: String): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        memInfo.lineSequence().forEach { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) return@forEach
            val key = line.substring(0, colon).trim()
            val num = line.substring(colon + 1).trim().substringBefore(' ').toLongOrNull()
            if (num != null) map[key] = num
        }
        return map
    }

    fun parseGpuVarDump(raw: String): Pair<String, String> {
        var freq = "--"
        var load = "--"
        raw.lineSequence().forEach { line ->
            if (line.startsWith("idx:")) {
                val m = Regex("freq:\\s*(\\d+)").find(line)
                m?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { khz ->
                    freq = "${khz / 1000} MHz"
                }
            }
            if (line.contains("gpu_loading")) {
                val m = Regex("gpu_loading\\s*=\\s*(\\d+)").find(line)
                m?.groupValues?.getOrNull(1)?.let { load = "$it%" }
            }
        }
        return freq to load
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "--"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatUptime(rawUptime: String): String {
        val secs = rawUptime.trim().substringBefore(' ').toDoubleOrNull()?.toLong() ?: return "--"
        val days = secs / 86400
        val hrs = (secs % 86400) / 3600
        val mins = (secs % 3600) / 60
        val s = secs % 60
        return if (days > 0) "${days}d %02d:%02d:%02d".format(hrs, mins, s)
        else "%02d:%02d:%02d".format(hrs, mins, s)
    }

    fun parseHostapdAllSta(output: String): List<Map<String, String>> {
        val result = mutableListOf<Map<String, String>>()
        var current: MutableMap<String, String>? = null
        val macRegex = Regex("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$")
        output.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            if (macRegex.matches(line)) {
                current?.let { result.add(it) }
                current = linkedMapOf("mac" to line.lowercase(Locale.US))
            } else {
                val eq = line.indexOf('=')
                if (eq > 0 && current != null) {
                    current!![line.substring(0, eq)] = line.substring(eq + 1)
                }
            }
        }
        current?.let { result.add(it) }
        return result
    }

    fun parseSmsRoleHolder(dumpsysRoleOutput: String): String {
        var inUser0 = false
        var inSmsRole = false
        dumpsysRoleOutput.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.contains("user_id=") || line.contains("userId=")) {
                inUser0 = Regex("(user_id|userId)=0([^0-9]|$)").containsMatchIn(line)
                inSmsRole = false
            }
            if (inUser0 && Regex("name=android\\.app\\.role\\.SMS([^A-Za-z.]|$)").containsMatchIn(line)) {
                inSmsRole = true
            }
            if (inUser0 && inSmsRole && line.contains("holders=")) {
                val value = line.substringAfter("holders=")
                    .replace("[", "")
                    .replace("]", "")
                    .replace("{", "")
                    .replace("}", "")
                    .trim()
                return value.ifEmpty { "none" }
            }
        }
        return "none"
    }
}
