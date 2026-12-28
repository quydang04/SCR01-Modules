package com.scr01.utilities.tweaks

import android.content.Context
import android.os.SystemClock
import android.telephony.TelephonyManager
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class MhsDataConfig(
    val monthMaxGb: Double = 150.0,
    val daysMaxGb: Double = 15.0,
    val billingStartDay: Int = 1,
    val syncedFromMhs: Boolean = false
)

data class DataUsageSnapshot(
    val todayBytes: Long,
    val threeDayBytes: Long,
    val threeDayLimitBytes: Long,
    val threeDayLabel: String,
    val cycleBytes: Long,
    val cycleLimitBytes: Long,
    val cycleLabel: String,
    val billingStartDay: Int,
    val rxBytesPerSec: Long,
    val txBytesPerSec: Long,
    val syncedFromMhs: Boolean
) {
    val threeDayPct: Double
        get() = if (threeDayLimitBytes > 0L) (threeDayBytes * 100.0 / threeDayLimitBytes).coerceAtLeast(0.0) else 0.0

    val cyclePct: Double
        get() = if (cycleLimitBytes > 0L) (cycleBytes * 100.0 / cycleLimitBytes).coerceAtLeast(0.0) else 0.0
}

/**
 * Read-only Data Usage reader with 100% MHSHome parity:
 * - Primary: `NetworkStatsManager.querySummaryForDevice(TYPE_MOBILE, subId, startMs, nowMs)` via Root (`uid=0`),
 *   including pending unflushed bytes and SI decimal units (1 GB = 1,000,000,000 bytes) matching MHSHome.
 * - Fallback: `dumpsys netstats` filtered strictly to `Xt stats:` + `type=MOBILE` + `metered=true` + `set=ALL`.
 */
class DataUsageEngine(context: Context) {

    private val appCtx = context.applicationContext

    suspend fun readSnapshot(includeLiveSpeed: Boolean = true): DataUsageSnapshot = withContext(Dispatchers.IO) {
        coroutineScope {
            val speedJob = if (includeLiveSpeed) async { WanSpeedSampler.sampleOnce(500L) } else null
            val cfgJob = async { loadMhsConfigCached() }

            val cfg = cfgJob.await()
            val nowMs = System.currentTimeMillis()
            val todayStartSec = startOfTodaySec(nowMs)
            val (threeDayStartSec, threeDayLabel) = startOfThreeDayWindow(nowMs)
            val (cycleStartSec, cycleLabel) = startOfCycleWindow(nowMs, cfg.billingStartDay)

            // Primary: exact NetworkStatsManager query via RootService (matches MHSHome byte-for-byte)
            val nsmRes = RootBridge.exec(
                StructuredCommands.CMD_DATA_USAGE_QUERY,
                arrayOf(
                    (todayStartSec * 1000L).toString(),
                    (threeDayStartSec * 1000L).toString(),
                    (cycleStartSec * 1000L).toString(),
                    nowMs.toString()
                ),
                timeoutMs = 5_000
            )
            val nsmTriple = if (nsmRes != null && nsmRes.isSuccess) parseNsmCsv(nsmRes.stdout) else null

            val (todayBytes, threeDayBytes, cycleBytes) = if (nsmTriple != null) {
                nsmTriple
            } else {
                val netstats = RootBridge.exec(StructuredCommands.CMD_DUMPSYS_NETSTATS, timeoutMs = 6_000)?.stdout.orEmpty()
                val subPrefix = runCatching {
                    val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                    @Suppress("MissingPermission", "HardwareIds")
                    tm.subscriberId?.take(6)
                }.getOrNull()
                val buckets = parseNetstatsBuckets(netstats, preferredSubIdPrefix = subPrefix)
                Triple(
                    buckets.filter { it.startSec >= todayStartSec }.sumOf { it.totalBytes },
                    buckets.filter { it.startSec >= threeDayStartSec }.sumOf { it.totalBytes },
                    buckets.filter { it.startSec >= cycleStartSec }.sumOf { it.totalBytes }
                )
            }

            val (rxRate, txRate) = speedJob?.await() ?: (0L to 0L)

            // MHSHome uses SI decimal GB (1 GB = 1,000,000,000 bytes, float 1e+09)
            DataUsageSnapshot(
                todayBytes = todayBytes,
                threeDayBytes = threeDayBytes,
                threeDayLimitBytes = (cfg.daysMaxGb * SI_GB).toLong(),
                threeDayLabel = threeDayLabel,
                cycleBytes = cycleBytes,
                cycleLimitBytes = (cfg.monthMaxGb * SI_GB).toLong(),
                cycleLabel = cycleLabel,
                billingStartDay = cfg.billingStartDay,
                rxBytesPerSec = rxRate,
                txBytesPerSec = txRate,
                syncedFromMhs = cfg.syncedFromMhs
            )
        }
    }

    private fun loadMhsConfigCached(): MhsDataConfig {
        val now = SystemClock.elapsedRealtime()
        val prev = cachedConfig
        if (prev != null && (now - cachedConfigMs) < CONFIG_CACHE_MS) {
            return prev
        }
        val out = RootBridge.exec(StructuredCommands.CMD_MHS_DATA_SETTINGS, timeoutMs = 4_000)?.stdout.orEmpty()
        val parsed = parseMhsSettingsOutput(out)
        cachedConfig = parsed
        cachedConfigMs = now
        return parsed
    }

    data class NetstatsBucket(val startSec: Long, val rxBytes: Long, val txBytes: Long) {
        val totalBytes: Long get() = rxBytes + txBytes
    }

    companion object {
        private const val CONFIG_CACHE_MS = 30_000L
        const val SI_KB = 1_000.0
        const val SI_MB = 1_000_000.0
        const val SI_GB = 1_000_000_000.0

        @Volatile
        private var cachedConfig: MhsDataConfig? = null

        @Volatile
        private var cachedConfigMs: Long = 0L

        internal fun parseNsmCsv(raw: String): Triple<Long, Long, Long>? {
            val parts = raw.trim().split(',')
            if (parts.size != 3) return null
            val t = parts[0].trim().toLongOrNull() ?: return null
            val d3 = parts[1].trim().toLongOrNull() ?: return null
            val c = parts[2].trim().toLongOrNull() ?: return null
            return Triple(t.coerceAtLeast(0L), d3.coerceAtLeast(0L), c.coerceAtLeast(0L))
        }

        /** Formats bytes using SI decimal units (1 GB = 1e9 B) to match MHSHome exactly. */
        fun formatDecimalBytes(bytes: Long): String {
            if (bytes < 0L) return "--"
            return when {
                bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / SI_GB)
                bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / SI_MB)
                bytes >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / SI_KB)
                else -> "$bytes B"
            }
        }

        internal fun parseMhsSettingsOutput(raw: String): MhsDataConfig {
            val map = mutableMapOf<String, String>()
            raw.lineSequence().forEach { line ->
                val eq = line.indexOf('=')
                if (eq <= 0) return@forEach
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                if (v.isNotEmpty() && v != "null") map[k] = v
            }
            fun pickDouble(key: String): Double? =
                map[key]?.toDoubleOrNull()?.takeIf { it > 0.0 }
                    ?: map["scr01_bak_$key"]?.toDoubleOrNull()?.takeIf { it > 0.0 }

            fun pickInt(key: String): Int? =
                map[key]?.toIntOrNull()?.takeIf { it in 1..28 }
                    ?: map["scr01_bak_$key"]?.toIntOrNull()?.takeIf { it in 1..28 }

            val monthMax = pickDouble("mhs_data_usage_month_max")
            val daysMax = pickDouble("mhs_data_usage_days_max")
            val startDay = pickInt("mhs_data_usage_month_start_billing")
            val synced = monthMax != null || daysMax != null || startDay != null
            return MhsDataConfig(
                monthMaxGb = (monthMax ?: 150.0).coerceIn(0.5, 99999.0),
                daysMaxGb = (daysMax ?: 15.0).coerceIn(0.5, 99999.0),
                billingStartDay = (startDay ?: 1).coerceIn(1, 28),
                syncedFromMhs = synced
            )
        }

        /**
         * Extracts strictly `Xt stats:` (falling back to `Dev stats:` only if absent) buckets
         * matching `type=MOBILE` AND `metered=true`. Never mixes sections or `uid!= -1`.
         */
        internal fun parseNetstatsBuckets(
            rawDump: String,
            preferredSubIdPrefix: String? = null
        ): List<NetstatsBucket> {
            val section = extractBestStatsSection(rawDump)
            if (section.isEmpty()) return emptyList()

            val bucketRegex = Regex("st=(\\d+).*?rb=(\\d+).*?tb=(\\d+)")
            val subRegex = Regex("subscriberId=([0-9]+)")
            val uidRegex = Regex("\\buid=(-?\\d+)")
            val setRegex = Regex("\\bset=([A-Z]+)")

            data class TaggedBucket(val subId: String, val bucket: NetstatsBucket)

            val allMatched = mutableListOf<TaggedBucket>()
            var includeIdent = false
            var currentSubId = ""

            section.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.contains("ident=[")) {
                    val isMobile = line.contains("type=MOBILE")
                    val isMetered = line.contains("metered=true")
                    val uidMatch = uidRegex.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    val uidOk = uidMatch == null || uidMatch == -1
                    val setMatch = setRegex.find(line)?.groupValues?.getOrNull(1)
                    // Android 11 SCR01 Xt stats contains BOTH set=ALL and set=DEFAULT (subset duplicate).
                    // Accept strictly set=ALL (or lines without set= tag).
                    val setOk = setMatch == null || setMatch == "ALL"
                    includeIdent = isMobile && isMetered && uidOk && setOk
                    currentSubId = subRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
                    return@forEach
                }
                if (!includeIdent || !line.startsWith("st=")) return@forEach
                val m = bucketRegex.find(line) ?: return@forEach
                val st = m.groupValues[1].toLongOrNull() ?: return@forEach
                val rb = m.groupValues[2].toLongOrNull() ?: 0L
                val tb = m.groupValues[3].toLongOrNull() ?: 0L
                allMatched.add(TaggedBucket(currentSubId, NetstatsBucket(st, rb, tb)))
            }

            if (allMatched.isEmpty()) return emptyList()
            val pref = preferredSubIdPrefix?.takeIf { it.isNotEmpty() }
            if (pref != null) {
                val filtered = allMatched.filter { it.subId.startsWith(pref) }
                if (filtered.isNotEmpty()) return filtered.map { it.bucket }
            }
            return allMatched.map { it.bucket }
        }

        private fun extractBestStatsSection(rawDump: String): String {
            val lines = rawDump.lines()
            fun sliceBetween(header: String, stopPrefixes: List<String>): String? {
                val startIdx = lines.indexOfFirst { it.trim().equals(header, ignoreCase = true) }
                if (startIdx < 0) return null
                val out = StringBuilder()
                for (i in (startIdx + 1) until lines.size) {
                    val trimmed = lines[i].trim()
                    if (stopPrefixes.any { trimmed.startsWith(it, ignoreCase = true) }) break
                    out.append(lines[i]).append('\n')
                }
                return out.toString()
            }
            val stops = listOf("Active interfaces:", "Active UID interfaces:", "Dev stats:", "Xt stats:", "UID stats:", "UID tag stats:")
            sliceBetween("Xt stats:", stops)?.takeIf { it.contains("st=") }?.let { return it }
            sliceBetween("Dev stats:", stops)?.takeIf { it.contains("st=") }?.let { return it }
            // Fallback for minimal snippets that have no section headers
            return if (!rawDump.contains("UID stats:", ignoreCase = true)) rawDump else ""
        }

        internal fun startOfTodaySec(nowMs: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis / 1000L
        }

        /** Matches MHSHome `getDataUsage(3, 2)`: today + 2 previous calendar days (`dd/MM~dd/MM`). */
        internal fun startOfThreeDayWindow(nowMs: Long): Pair<Long, String> {
            val fmt = SimpleDateFormat("dd/MM", Locale.US)
            val startCal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_MONTH, -2)
            }
            val label = "${fmt.format(Date(startCal.timeInMillis))}~${fmt.format(Date(nowMs))}"
            return (startCal.timeInMillis / 1000L) to label
        }

        /** Computes billing cycle start timestamp and `dd/MM~dd/MM` display label. */
        internal fun startOfCycleWindow(nowMs: Long, resetDay: Int): Pair<Long, String> {
            val safeDay = resetDay.coerceIn(1, 28)
            val fmt = SimpleDateFormat("dd/MM", Locale.US)
            val startCal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (get(Calendar.DAY_OF_MONTH) < safeDay) {
                    add(Calendar.MONTH, -1)
                }
                set(Calendar.DAY_OF_MONTH, safeDay)
            }
            val endCal = (startCal.clone() as Calendar).apply {
                add(Calendar.MONTH, 1)
                add(Calendar.DAY_OF_MONTH, -1)
            }
            val label = "${fmt.format(Date(startCal.timeInMillis))}~${fmt.format(Date(endCal.timeInMillis))}"
            return (startCal.timeInMillis / 1000L) to label
        }

        fun renderProgressBar(pct: Double, width: Int = 10): String {
            val clamped = pct.coerceIn(0.0, 100.0)
            val filled = ((clamped / 100.0) * width).toInt().coerceIn(0, width)
            return "█".repeat(filled) + "░".repeat(width - filled) +
                " " + String.format(Locale.US, "%.1f%%", pct)
        }
    }
}
