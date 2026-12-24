package com.scr01.utilities.tweaks

import android.content.Context
import android.net.wifi.WifiManager
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SoftApInfoState(
    val ssid: String,
    val bandLabel: String,
    val bandRaw: Int,
    val active: Boolean
)

object SoftApController {

    private val reconnectScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun readState(): SoftApInfoState = withContext(Dispatchers.IO) {
        val dump = RootBridge.exec(StructuredCommands.CMD_DUMPSYS_WIFI, timeoutMs = 4000)?.stdout.orEmpty()
        val ssid = Regex("mApConfig\\.SoftApConfiguration\\.SSID:\\s*(.+)").find(dump)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("SSID:\\s*(.+)").find(dump)?.groupValues?.getOrNull(1)?.trim()
            ?: "--"
        val bandRaw = Regex("mApConfig\\.SoftApConfiguration\\.mBand:\\s*(\\d+)").find(dump)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val bandLabel = when (bandRaw) {
            1 -> "2.4 GHz"
            2 -> "5 GHz"
            3 -> "2.4 + 5 GHz"
            else -> "Unknown"
        }
        val active = dump.contains("SoftApManager:") && dump.contains("curState=StartedState")
        SoftApInfoState(ssid, bandLabel, bandRaw, active)
    }

    /** Reads current SoftAP passphrase via reflection if allowed; never logs it. */
    fun readCurrentPassphrase(context: Context): String = runCatching {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val cfg = wm.javaClass.getMethod("getSoftApConfiguration").invoke(wm) ?: return@runCatching ""
        (cfg.javaClass.getMethod("getPassphrase").invoke(cfg) as? String).orEmpty()
    }.getOrDefault("")

    suspend fun setMobileData(enable: Boolean): Boolean = withContext(Dispatchers.IO) {
        val action = if (enable) "enable" else "disable"
        RootBridge.exec(StructuredCommands.CMD_SVC_DATA, arrayOf(action), 5000)?.isSuccess == true
    }

    /**
     * Safe Mobile Data Reconnect: disables mobile data and ALWAYS schedules re-enable after 10 seconds
     * so remote Telegram /reconnect can never permanently strand SCR01 offline.
     */
    suspend fun safeReconnect(delaySec: Int = 10): Boolean = withContext(Dispatchers.IO) {
        val off = setMobileData(false)
        reconnectScope.launch {
            delay(delaySec.coerceIn(5, 30) * 1000L)
            setMobileData(true)
        }
        off
    }

    /**
     * Updates SoftAP SSID & WPA2 passphrase while strictly preserving existing ApBand and Channel.
     * Uses Android hidden SoftApConfiguration API (never `cmd wifi start-softap`, which drops tethering).
     */
    fun updateSsidAndPassword(context: Context, newSsid: String, newPassphrase: String): Result<String> {
        val ssid = newSsid.trim()
        if (ssid.toByteArray(Charsets.UTF_8).size !in 1..32) {
            return Result.failure(IllegalArgumentException("SSID must be 1–32 UTF-8 bytes"))
        }
        if (newPassphrase.length !in 8..63) {
            return Result.failure(IllegalArgumentException("Passphrase must be 8–63 characters"))
        }
        return runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val getMethod = wm.javaClass.getMethod("getSoftApConfiguration")
            val currentCfg = getMethod.invoke(wm) ?: error("getSoftApConfiguration() returned null")
            val builderCls = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            val builder = builderCls.getConstructor(currentCfg.javaClass).newInstance(currentCfg)
            builderCls.getMethod("setSsid", String::class.java).invoke(builder, ssid)
            // SecurityType WPA2_PSK = 1
            builderCls.getMethod("setPassphrase", String::class.java, Int::class.javaPrimitiveType)
                .invoke(builder, newPassphrase, 1)
            val newCfg = builderCls.getMethod("build").invoke(builder)
            val setMethod = wm.javaClass.getMethod("setSoftApConfiguration", newCfg.javaClass)
            val ok = setMethod.invoke(wm, newCfg) as? Boolean ?: false
            if (!ok) error("setSoftApConfiguration() rejected (requires system permission; change on MHSHome if denied)")
            "Updated SSID to '$ssid' (band/channel preserved)"
        }
    }
}
