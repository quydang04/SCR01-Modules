package com.scr01.utilities.tweaks

import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale

data class SoftApState(
    val active: Boolean,
    val ssid: String,
    val bandLabel: String,
    val bandCode: Int,
    val channel: Int? = null,
    val freqMhz: Int? = null,
    val security: String = "WPA2-PSK",
    val hidden: Boolean = false,
    val maxClients: Int? = null
)

data class ConnectedClient(
    val mac: String,
    val ip: String? = null,
    val hostname: String? = null,
    val signalDbm: Int? = null,
    val rxBytes: Long? = null,
    val txBytes: Long? = null,
    val connectedSec: Long? = null
)

data class SoftApSnapshot(
    val state: SoftApState,
    val clients: List<ConnectedClient>
)

/**
 * Safe SoftAP & connected clients controller for SCR01 (`swlan0`).
 * Never logs or prints passphrases in plain text.
 */
object SoftApController {

    private const val SOFTAP_XML_PATH = "/data/misc/apexdata/com.android.wifi/WifiConfigStoreSoftAp.xml"

    suspend fun readSnapshot(): SoftApSnapshot = withContext(Dispatchers.IO) {
        coroutineScope {
            val statusJob = async {
                RootBridge.exec(StructuredCommands.CMD_HOSTAPD_STATUS, timeoutMs = 4_000)?.stdout.orEmpty()
            }
            val xmlJob = async {
                RootBridge.readSysNode(SOFTAP_XML_PATH)
            }
            val staJob = async {
                RootBridge.exec(StructuredCommands.CMD_HOSTAPD_ALL_STA, timeoutMs = 4_000)?.stdout.orEmpty()
            }
            val neighJob = async {
                RootBridge.exec(StructuredCommands.CMD_IP_NEIGH_SWLAN0, timeoutMs = 4_000)?.stdout.orEmpty()
            }

            val live = parseHostapdStatus(statusJob.await())
            val xml = parseSoftApXml(xmlJob.await())

            val active = live.active
            val mergedBandCode = when {
                live.freqMhz != null && live.freqMhz >= 5000 -> 2
                live.freqMhz != null && live.freqMhz in 2400..2500 -> 1
                else -> xml.bandCode
            }
            val state = SoftApState(
                active = active,
                ssid = live.ssid ?: xml.ssid ?: "--",
                bandLabel = bandLabelFor(mergedBandCode),
                bandCode = mergedBandCode,
                channel = live.channel ?: xml.channel,
                freqMhz = live.freqMhz,
                security = xml.security ?: "WPA2-PSK",
                hidden = xml.hidden,
                maxClients = xml.maxClients
            )

            val neighMap = parseIpNeigh(neighJob.await())
            val staRaw = HardwareParsers.parseHostapdAllSta(staJob.await())
            val clients = staRaw.map { m ->
                val mac = m["mac"].orEmpty().lowercase(Locale.US)
                ConnectedClient(
                    mac = mac,
                    ip = neighMap[mac],
                    hostname = null,
                    signalDbm = m["signal"]?.toIntOrNull(),
                    rxBytes = m["rx_bytes"]?.toLongOrNull(),
                    txBytes = m["tx_bytes"]?.toLongOrNull(),
                    connectedSec = m["connected_time"]?.toLongOrNull()
                )
            }.sortedBy { it.ip ?: it.mac }

            SoftApSnapshot(state, clients)
        }
    }

    /** Lightweight summary for `/status` (skips XML + ip neigh). */
    suspend fun readFastSummary(): String = withContext(Dispatchers.IO) {
        coroutineScope {
            val statusJob = async {
                RootBridge.exec(StructuredCommands.CMD_HOSTAPD_STATUS, timeoutMs = 3_000)?.stdout.orEmpty()
            }
            val staJob = async {
                RootBridge.exec(StructuredCommands.CMD_HOSTAPD_ALL_STA, timeoutMs = 3_000)?.stdout.orEmpty()
            }
            val live = parseHostapdStatus(statusJob.await())
            if (!live.active) return@coroutineScope "OFF"
            val count = HardwareParsers.parseHostapdAllSta(staJob.await()).size
            val band = when {
                live.freqMhz != null && live.freqMhz >= 5000 -> "5 GHz"
                live.freqMhz != null && live.freqMhz in 2400..2500 -> "2.4 GHz"
                else -> "--"
            }
            "ON ($band · $count)"
        }
    }

    /** Reads current SoftAP passphrase for spoiler-wrapped display only. NEVER log its value. */
    suspend fun readPassphrase(): Result<String> = withContext(Dispatchers.IO) {
        val res = RootBridge.exec(StructuredCommands.CMD_SOFTAP_ACTION, arrayOf("get_pass"), timeoutMs = 5_000)
        if (res != null && res.isSuccess && res.stdout.isNotEmpty()) {
            Result.success(res.stdout)
        } else {
            Result.failure(IllegalStateException(res?.stderr?.ifBlank { "Unable to read passphrase" } ?: "Root unavailable"))
        }
    }

    suspend fun setEnabled(enable: Boolean): Result<String> = withContext(Dispatchers.IO) {
        val res = RootBridge.exec(
            StructuredCommands.CMD_SOFTAP_ACTION,
            arrayOf("toggle", if (enable) "on" else "off"),
            timeoutMs = 10_000
        )
        if (res != null && res.isSuccess) Result.success(res.stdout)
        else Result.failure(IllegalStateException(res?.stderr?.ifBlank { "Toggle failed" } ?: "Root unavailable"))
    }

    suspend fun setBand(band5Ghz: Boolean): Result<String> = withContext(Dispatchers.IO) {
        val res = RootBridge.exec(
            StructuredCommands.CMD_SOFTAP_ACTION,
            arrayOf("set_band", if (band5Ghz) "5" else "2.4"),
            timeoutMs = 12_000
        )
        if (res != null && res.isSuccess) Result.success(res.stdout)
        else Result.failure(IllegalStateException(res?.stderr?.ifBlank { "Band switch failed" } ?: "Root unavailable"))
    }

    suspend fun updateConfig(newSsid: String?, newPassphrase: String?): Result<String> = withContext(Dispatchers.IO) {
        val cleanSsid = newSsid?.trim()
        if (cleanSsid != null && !isValidSsid(cleanSsid)) {
            return@withContext Result.failure(IllegalArgumentException("SSID must be 1–32 UTF-8 bytes without control chars"))
        }
        if (newPassphrase != null && !isValidPassphrase(newPassphrase)) {
            return@withContext Result.failure(IllegalArgumentException("Passphrase must be 8–63 printable ASCII characters"))
        }
        val res = RootBridge.exec(
            StructuredCommands.CMD_SOFTAP_ACTION,
            arrayOf("set_config", cleanSsid.orEmpty(), newPassphrase.orEmpty()),
            timeoutMs = 12_000
        )
        if (res != null && res.isSuccess) Result.success(res.stdout)
        else Result.failure(IllegalStateException(res?.stderr?.ifBlank { "Config update failed" } ?: "Root unavailable"))
    }

    // ---- Pure parsers & validators (unit-tested) ----

    internal data class ParsedHostapdStatus(
        val active: Boolean = false,
        val ssid: String? = null,
        val channel: Int? = null,
        val freqMhz: Int? = null
    )

    internal data class ParsedSoftApXml(
        val ssid: String? = null,
        val bandCode: Int = 1,
        val channel: Int? = null,
        val security: String? = null,
        val hidden: Boolean = false,
        val maxClients: Int? = null
    )

    internal fun parseHostapdStatus(raw: String): ParsedHostapdStatus {
        var active = false
        var ssid: String? = null
        var channel: Int? = null
        var freq: Int? = null
        raw.lineSequence().forEach { line ->
            val t = line.trim()
            val eq = t.indexOf('=')
            if (eq <= 0) return@forEach
            val k = t.substring(0, eq)
            val v = t.substring(eq + 1)
            when (k) {
                "state" -> active = v.equals("ENABLED", ignoreCase = true)
                "ssid[0]", "ssid" -> if (ssid == null && v.isNotEmpty()) ssid = v
                "channel" -> channel = v.toIntOrNull()
                "freq" -> freq = v.toIntOrNull()
            }
        }
        return ParsedHostapdStatus(active, ssid, channel, freq)
    }

    internal fun parseSoftApXml(xml: String): ParsedSoftApXml {
        if (xml.isBlank()) return ParsedSoftApXml()
        val ssidRaw = Regex("<string\\s+name=\"(?:SSID|WifiSsid)\">(.*?)</string>")
            .find(xml)?.groupValues?.getOrNull(1)
        val ssid = ssidRaw?.let { unescapeXml(it) }?.trim('"')

        val bandVal = Regex("<int\\s+name=\"(?:Band|ApBand)\"\\s+value=\"(\\d+)\"")
            .find(xml)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: run {
                val arrMatch = Regex("<int-array\\s+name=\"Bands\"[^>]*>(.*?)</int-array>", RegexOption.DOT_MATCHES_ALL)
                    .find(xml)?.groupValues?.getOrNull(1)
                val items = Regex("value=\"(\\d+)\"").findAll(arrMatch.orEmpty())
                    .mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
                items.fold(0) { acc, b -> acc or b }.takeIf { it > 0 }
            }
            ?: 1

        val channel = Regex("<int\\s+name=\"Channel\"\\s+value=\"(\\d+)\"")
            .find(xml)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
        val hidden = Regex("<boolean\\s+name=\"HiddenSSID\"\\s+value=\"(true|false)\"")
            .find(xml)?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull() ?: false
        val maxClients = Regex("<int\\s+name=\"MaxNumberOfClients\"\\s+value=\"(\\d+)\"")
            .find(xml)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
        val secInt = Regex("<int\\s+name=\"SecurityType\"\\s+value=\"(\\d+)\"")
            .find(xml)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val sec = when (secInt) {
            0 -> "Open"
            1 -> "WPA2-PSK"
            2 -> "WPA3-SAE Transition"
            3 -> "WPA3-SAE"
            else -> null
        }
        return ParsedSoftApXml(ssid, bandVal, channel, sec, hidden, maxClients)
    }

    internal fun parseIpNeigh(raw: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val priority = mutableMapOf<String, Int>()
        val regex = Regex("^(\\d+\\.\\d+\\.\\d+\\.\\d+)\\s+.*lladdr\\s+([0-9a-fA-F:]{17})(?:\\s+(\\S+))?")
        raw.lineSequence().forEach { line ->
            val m = regex.find(line.trim()) ?: return@forEach
            val ip = m.groupValues[1]
            val mac = m.groupValues[2].lowercase(Locale.US)
            val state = m.groupValues.getOrNull(3).orEmpty().uppercase(Locale.US)
            val score = when (state) {
                "REACHABLE", "PERMANENT" -> 4
                "DELAY", "PROBE" -> 3
                "STALE" -> 2
                "FAILED", "INCOMPLETE" -> 0
                else -> 1
            }
            if (score >= (priority[mac] ?: -1)) {
                priority[mac] = score
                result[mac] = ip
            }
        }
        return result
    }

    fun bandLabelFor(bandCode: Int): String = when (bandCode) {
        1 -> "2.4 GHz"
        2 -> "5 GHz"
        3 -> "2.4 + 5 GHz"
        else -> "Auto"
    }

    fun isValidSsid(ssid: String): Boolean {
        if (ssid.isEmpty()) return false
        if (ssid.any { it.code < 0x20 }) return false
        return ssid.toByteArray(Charsets.UTF_8).size in 1..32
    }

    fun isValidPassphrase(pass: String): Boolean {
        if (pass.length !in 8..63) return false
        return pass.all { it.code in 0x20..0x7E }
    }

    fun formatDuration(seconds: Long?): String {
        if (seconds == null || seconds < 0) return "--"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}
