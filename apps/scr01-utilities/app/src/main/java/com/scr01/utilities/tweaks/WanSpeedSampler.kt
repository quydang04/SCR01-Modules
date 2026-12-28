package com.scr01.utilities.tweaks

import android.os.SystemClock
import com.scr01.utilities.root.RootBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * On-demand WAN throughput sampler reading `/proc/net/dev` twice separated by `durationMs`.
 * Returns real RX/TX bytes/sec on the very first call with zero background polling.
 */
object WanSpeedSampler {

    private val WAN_IFACES = listOf("rmnet0", "v4-rmnet0", "ccmni0", "seth_lte0")

    data class NetDevCounters(val rxBytes: Long, val txBytes: Long)

    internal fun parseProcNetDev(raw: String): NetDevCounters? {
        val byIface = mutableMapOf<String, NetDevCounters>()
        raw.lineSequence().forEach { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) return@forEach
            val iface = line.substring(0, colon).trim()
            if (iface !in WAN_IFACES) return@forEach
            val cols = line.substring(colon + 1).trim().split(Regex("\\s+"))
            val rx = cols.getOrNull(0)?.toLongOrNull() ?: return@forEach
            val tx = cols.getOrNull(8)?.toLongOrNull() ?: return@forEach
            byIface[iface] = NetDevCounters(rx, tx)
        }
        return WAN_IFACES.firstNotNullOfOrNull { byIface[it] }
    }

    suspend fun sampleOnce(durationMs: Long = 500L): Pair<Long, Long> = withContext(Dispatchers.IO) {
        val t1 = SystemClock.elapsedRealtime()
        val c1 = parseProcNetDev(RootBridge.readSysNode("/proc/net/dev")) ?: return@withContext 0L to 0L
        delay(durationMs.coerceIn(150L, 1500L))
        val t2 = SystemClock.elapsedRealtime()
        val c2 = parseProcNetDev(RootBridge.readSysNode("/proc/net/dev")) ?: return@withContext 0L to 0L
        val dtSec = (t2 - t1) / 1000.0
        if (dtSec <= 0.0 || c2.rxBytes < c1.rxBytes || c2.txBytes < c1.txBytes) return@withContext 0L to 0L
        val rxBps = ((c2.rxBytes - c1.rxBytes) / dtSec).toLong().coerceAtLeast(0L)
        val txBps = ((c2.txBytes - c1.txBytes) / dtSec).toLong().coerceAtLeast(0L)
        rxBps to txBps
    }
}
