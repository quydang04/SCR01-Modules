package com.scr01.utilities.tweaks

import android.content.Context
import android.os.SystemClock
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

data class DataUsageConfig(
    val limitGb: Double = 150.0,
    val resetDay: Int = 1,
    val alertsEnabled: Boolean = true
)

data class DataUsageSnapshot(
    val todayBytes: Long,
    val cycleBytes: Long,
    val limitBytes: Long,
    val rxBytesPerSec: Long,
    val txBytesPerSec: Long,
    val cycleKey: String
) {
    val usagePct: Double
        get() = if (limitBytes > 0) (cycleBytes * 100.0 / limitBytes).coerceAtLeast(0.0) else 0.0
}

class DataUsageEngine(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadConfig(): DataUsageConfig = DataUsageConfig(
        limitGb = prefs.getFloat("limit_gb", 150.0f).toDouble().coerceAtLeast(1.0),
        resetDay = prefs.getInt("reset_day", 1).coerceIn(1, 28),
        alertsEnabled = prefs.getBoolean("alerts_enabled", true)
    )

    fun saveConfig(cfg: DataUsageConfig) {
        prefs.edit()
            .putFloat("limit_gb", cfg.limitGb.coerceIn(1.0, 9999.0).toFloat())
            .putInt("reset_day", cfg.resetDay.coerceIn(1, 28))
            .putBoolean("alerts_enabled", cfg.alertsEnabled)
            .apply()
    }

    suspend fun syncLimitToMhsHome(limitGb: Double): Boolean = withContext(Dispatchers.IO) {
        val formatted = String.format(Locale.US, "%.1f", limitGb.coerceIn(1.0, 9999.0))
        val r1 = RootBridge.exec(StructuredCommands.CMD_SETTINGS_PUT, arrayOf("system", "mhs_data_usage_month_max", formatted), 4000)
        val r2 = RootBridge.exec(StructuredCommands.CMD_SETTINGS_PUT, arrayOf("system", "scr01_bak_mhs_data_usage_month_max", formatted), 4000)
        val r3 = RootBridge.exec(StructuredCommands.CMD_SETTINGS_PUT, arrayOf("system", "scr01_bak_mhs_data_usage_valid", "1"), 4000)
        (r1?.isSuccess == true) && (r2?.isSuccess == true) && (r3?.isSuccess == true)
    }

    suspend fun readSnapshot(): DataUsageSnapshot = withContext(Dispatchers.IO) {
        val cfg = loadConfig()
        val nowMs = System.currentTimeMillis()
        val todayStartSec = startOfTodaySec(nowMs)
        val (cycleStartSec, cycleKey) = startOfCycleSec(nowMs, cfg.resetDay)

        val netstats = RootBridge.exec(StructuredCommands.CMD_DUMPSYS_NETSTATS, timeoutMs = 6000)?.stdout.orEmpty()
        val buckets = parseNetstatsBuckets(netstats)
        val todayBytes = buckets.filter { it.startSec >= todayStartSec }.sumOf { it.totalBytes }
        val cycleBytes = buckets.filter { it.startSec >= cycleStartSec }.sumOf { it.totalBytes }
        val (rxRate, txRate) = readRmnet0Speed()
        val limitBytes = (cfg.limitGb * 1024.0 * 1024.0 * 1024.0).toLong()

        DataUsageSnapshot(todayBytes, cycleBytes, limitBytes, rxRate, txRate, cycleKey)
    }

    /** Returns threshold crossed (80 or 95) if not yet alerted for current cycle. */
    fun consumeAlertIfNeeded(snap: DataUsageSnapshot): Int? {
        val cfg = loadConfig()
        if (!cfg.alertsEnabled || snap.limitBytes <= 0) return null
        val lastCycle = prefs.getString("alert_cycle", "")
        var sent80 = if (lastCycle == snap.cycleKey) prefs.getBoolean("sent_80", false) else false
        var sent95 = if (lastCycle == snap.cycleKey) prefs.getBoolean("sent_95", false) else false
        val pct = snap.usagePct
        return when {
            pct >= 95.0 && !sent95 -> {
                sent95 = true; sent80 = true
                saveAlertState(snap.cycleKey, sent80, sent95)
                95
            }
            pct >= 80.0 && !sent80 -> {
                sent80 = true
                saveAlertState(snap.cycleKey, sent80, sent95)
                80
            }
            else -> null
        }
    }

    private fun saveAlertState(cycleKey: String, sent80: Boolean, sent95: Boolean) {
        prefs.edit()
            .putString("alert_cycle", cycleKey)
            .putBoolean("sent_80", sent80)
            .putBoolean("sent_95", sent95)
            .apply()
    }

    private fun readRmnet0Speed(): Pair<Long, Long> {
        val raw = RootBridge.readSysNode("/proc/net/dev")
        val line = raw.lineSequence().firstOrNull { it.trim().startsWith("rmnet0:") } ?: return 0L to 0L
        val cols = line.substringAfter(':').trim().split(Regex("\\s+"))
        val rx = cols.getOrNull(0)?.toLongOrNull() ?: return 0L to 0L
        val tx = cols.getOrNull(8)?.toLongOrNull() ?: return 0L to 0L
        return computeSpeed(rx, tx, SystemClock.elapsedRealtime())
    }

    data class NetstatsBucket(val startSec: Long, val rxBytes: Long, val txBytes: Long) {
        val totalBytes: Long get() = rxBytes + txBytes
    }

    companion object {
        private const val PREFS = "scr01_data_usage_prefs"
        private var lastRx = -1L
        private var lastTx = -1L
        private var lastTimeMs = 0L

        @Synchronized
        private fun computeSpeed(rx: Long, tx: Long, nowMs: Long): Pair<Long, Long> {
            if (lastTimeMs == 0L || nowMs <= lastTimeMs || rx < lastRx || tx < lastTx) {
                lastRx = rx; lastTx = tx; lastTimeMs = nowMs
                return 0L to 0L
            }
            val dt = (nowMs - lastTimeMs) / 1000.0
            val rxRate = ((rx - lastRx) / dt).toLong().coerceAtLeast(0L)
            val txRate = ((tx - lastTx) / dt).toLong().coerceAtLeast(0L)
            lastRx = rx; lastTx = tx; lastTimeMs = nowMs
            return rxRate to txRate
        }

        /**
         * Parses `dumpsys netstats` Dev stats for metered default mobile network (rmnet0),
         * strictly selecting `uid=-1 set=ALL tag=0x0` to avoid double counting or IMS (rmnet1).
         */
        fun parseNetstatsBuckets(dumpsysOutput: String): List<NetstatsBucket> {
            val out = mutableListOf<NetstatsBucket>()
            var inDevStats = false
            var inTargetIdent = false
            val bucketRegex = Regex("st=(\\d+)\\s+rb=(\\d+)\\s+rp=\\d+\\s+tb=(\\d+)")

            for (raw in dumpsysOutput.lineSequence()) {
                val line = raw.trim()
                if (line.startsWith("Dev stats:")) {
                    inDevStats = true
                    inTargetIdent = false
                    continue
                }
                if (inDevStats && (line.startsWith("Xt stats:") || line.startsWith("UID stats:"))) {
                    break
                }
                if (!inDevStats) continue

                if (line.startsWith("ident=")) {
                    inTargetIdent = line.contains("type=MOBILE") &&
                        line.contains("metered=true") &&
                        line.contains("defaultNetwork=true") &&
                        line.contains("uid=-1") &&
                        line.contains("set=ALL") &&
                        line.contains("tag=0x0")
                    continue
                }
                if (inTargetIdent) {
                    bucketRegex.find(line)?.let { m ->
                        val st = m.groupValues[1].toLongOrNull() ?: return@let
                        val rb = m.groupValues[2].toLongOrNull() ?: return@let
                        val tb = m.groupValues[3].toLongOrNull() ?: return@let
                        out.add(NetstatsBucket(st, rb, tb))
                    }
                }
            }
            return out
        }

        fun startOfTodaySec(nowMs: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis / 1000L
        }

        fun startOfCycleSec(nowMs: Long, resetDay: Int): Pair<Long, String> {
            val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
            val day = cal.get(Calendar.DAY_OF_MONTH)
            if (day < resetDay) {
                cal.add(Calendar.MONTH, -1)
            }
            cal.set(Calendar.DAY_OF_MONTH, resetDay.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            val key = "%02d/%02d/%04d".format(cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR))
            return (cal.timeInMillis / 1000L) to key
        }
    }
}
