package com.scr01.utilities.hardware

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.scr01.utilities.R
import com.scr01.utilities.net.NetworkGeoRepository
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.tweaks.TtlStatusReader
import cz.mroczis.netmonster.core.factory.NetMonsterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

class HardwareRepository(context: Context) {

    private val appCtx = context.applicationContext
    private val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val netMonster = NetMonsterFactory.get(appCtx)

    private var lastCpuTotal = 0L
    private var lastCpuIdle = 0L
    private var lastCpuLoadStr = "--"

    private var cachedTtlLabel = "--"
    private var cachedTtlTimeMs = 0L

    private var staticLoaded = false
    private var cachedStaticOverview = emptyList<HwRow>()
    private var cachedStaticSoc = emptyList<HwRow>()
    private var cachedStaticBattery = emptyList<HwRow>()
    private var cachedStaticEmmc = emptyList<HwRow>()
    private var cachedStaticIc = emptyList<HwRow>()

    fun hasCellPermissions(): Boolean {
        val fine = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val phone = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        return fine && phone
    }

    fun invalidateStaticCache() {
        staticLoaded = false
        cachedTtlTimeMs = 0L
    }

    private fun readNode(path: String): String {
        val fromRoot = RootBridge.readSysNode(path)
        if (fromRoot.isNotEmpty()) return fromRoot
        return runCatching { File(path).readText().trim() }.getOrDefault("")
    }

    private fun readProp(key: String): String {
        val r = RootBridge.exec(StructuredCommands.CMD_GETPROP, arrayOf(key), 3000)
        if (r?.isSuccess == true && r.stdout.isNotBlank()) return r.stdout.trim()
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            cls.getMethod("get", String::class.java).invoke(null, key) as? String ?: ""
        }.getOrDefault("")
    }

    private fun readTtlLabelCached(): String {
        val now = SystemClock.elapsedRealtime()
        if (cachedTtlTimeMs > 0L && (now - cachedTtlTimeMs) < TTL_CACHE_MS) {
            return cachedTtlLabel
        }
        val label = TtlStatusReader.read().shortLabel
        cachedTtlLabel = label
        cachedTtlTimeMs = now
        return label
    }

    private fun readCpuLoad(): String {
        val cpuTotals = HardwareParsers.parseCpuStatTotals(readNode("/proc/stat"))
        if (cpuTotals != null && lastCpuTotal > 0L && cpuTotals.first > lastCpuTotal) {
            val dTotal = cpuTotals.first - lastCpuTotal
            val dIdle = cpuTotals.second - lastCpuIdle
            val pct = ((dTotal - dIdle) * 100.0 / dTotal).coerceIn(0.0, 100.0)
            lastCpuTotal = cpuTotals.first
            lastCpuIdle = cpuTotals.second
            lastCpuLoadStr = String.format(Locale.US, "%.1f%%", pct)
        } else if (cpuTotals != null) {
            lastCpuTotal = cpuTotals.first
            lastCpuIdle = cpuTotals.second
        }
        return lastCpuLoadStr
    }

    private fun loadStaticIfNeeded() {
        if (staticLoaded) return
        val suVer = RootBridge.exec(StructuredCommands.CMD_SU_VERSION, timeoutMs = 3000)?.stdout.orEmpty().ifBlank { "--" }
        val selinux = RootBridge.exec(StructuredCommands.CMD_GETENFORCE, timeoutMs = 3000)?.stdout.orEmpty().ifBlank { "--" }
        val kernel = readNode("/proc/version").substringBefore(" (").ifBlank { System.getProperty("os.version") ?: "--" }

        cachedStaticOverview = listOf(
            HwRow(appCtx.getString(R.string.hw_lbl_model), "${Build.MODEL} (${Build.DEVICE})"),
            HwRow(appCtx.getString(R.string.hw_lbl_board), "${readProp("ro.product.board")} / ${readProp("ro.board.platform")}"),
            HwRow(appCtx.getString(R.string.hw_lbl_firmware), Build.DISPLAY),
            HwRow(appCtx.getString(R.string.hw_lbl_android_patch), "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${HardwareParsers.formatIsoDateToDmy(Build.VERSION.SECURITY_PATCH)}"),
            HwRow(appCtx.getString(R.string.hw_lbl_baseband), readProp("gsm.version.baseband").ifBlank { "--" }),
            HwRow(appCtx.getString(R.string.hw_lbl_kernel), kernel),
            HwRow(appCtx.getString(R.string.hw_lbl_root_selinux), "$suVer · $selinux"),
            HwRow(appCtx.getString(R.string.hw_lbl_csc_abi), "${readProp("ro.csc.sales_code")} (${readProp("ro.csc.country_code")}) · arm64-v8a")
        )

        val p0Min = readNode("/sys/devices/system/cpu/cpufreq/policy0/cpuinfo_min_freq").toLongOrNull()?.div(1000) ?: 500
        val p0Max = readNode("/sys/devices/system/cpu/cpufreq/policy0/cpuinfo_max_freq").toLongOrNull()?.div(1000) ?: 2000
        val p6Min = readNode("/sys/devices/system/cpu/cpufreq/policy6/cpuinfo_min_freq").toLongOrNull()?.div(1000) ?: 725
        val p6Max = readNode("/sys/devices/system/cpu/cpufreq/policy6/cpuinfo_max_freq").toLongOrNull()?.div(1000) ?: 2000
        val gov = readNode("/sys/devices/system/cpu/cpufreq/policy0/scaling_governor").ifBlank { "--" }
        val gpuInfo = readNode("/sys/class/misc/mali0/device/gpuinfo").ifBlank { "Mali-G57" }
        val lcdType = readNode("/sys/class/lcd/panel/lcd_type").ifBlank { "BOE_9AD221" }

        cachedStaticSoc = listOf(
            HwRow(appCtx.getString(R.string.hw_lbl_soc), "MediaTek MT6853V/NZA"),
            HwRow("Cluster 0 (cpu0–5)", "6× Cortex-A55 ($p0Min–$p0Max MHz)"),
            HwRow("Cluster 1 (cpu6–7)", "2× Cortex-A76 ($p6Min–$p6Max MHz)"),
            HwRow(appCtx.getString(R.string.hw_lbl_governor), gov),
            HwRow("GPU", gpuInfo),
            HwRow("OpenGL ES", "3.2 (${readProp("ro.hardware.egl").ifBlank { "meow" }})"),
            HwRow(appCtx.getString(R.string.hw_lbl_display), "$lcdType · 720×1480 @ 60Hz"),
            HwRow(appCtx.getString(R.string.hw_lbl_touch_ic), "synaptics_tcm (SPI)")
        )

        val designMah = readNode("/sys/class/power_supply/battery/charge_full_design").toLongOrNull()?.div(1000)?.let { "$it mAh" } ?: "--"
        val fgAsoc = readNode("/sys/class/power_supply/battery/fg_asoc").let { if (it.isNotBlank()) "$it%" else "--" }
        val cycleRaw = readNode("/sys/class/power_supply/battery/battery_cycle").toDoubleOrNull()?.let { String.format(Locale.US, "%.2f", it / 100.0) } ?: "--"
        val fgCycle = readNode("/sys/class/power_supply/mtk-fg-battery/cycle_count").ifBlank { "--" }
        val battType = readNode("/sys/class/power_supply/battery/batt_type").substringBefore('+').ifBlank { "--" }

        cachedStaticBattery = listOf(
            HwRow(appCtx.getString(R.string.hw_lbl_batt_model), battType),
            HwRow(appCtx.getString(R.string.hw_lbl_design_cap), designMah),
            HwRow(appCtx.getString(R.string.hw_lbl_fg_asoc), fgAsoc),
            HwRow(appCtx.getString(R.string.hw_lbl_cycle), "$cycleRaw / $fgCycle"),
            HwRow(appCtx.getString(R.string.hw_lbl_charger_ic), "MediaTek MT6360 (PDIC 15W)")
        )

        val mmcBase = "/sys/devices/platform/bootdevice/mmc_host/mmc0/mmc0:0001"
        val mmcName = readNode("$mmcBase/name").ifBlank { "--" }
        val mmcDate = readNode("$mmcBase/date").ifBlank { "--" }
        val mmcPreEol = HardwareParsers.decodeEmmcPreEol(readNode("$mmcBase/pre_eol_info"))
        val mmcLife = HardwareParsers.decodeEmmcLifeTime(readNode("$mmcBase/life_time"))
        val sched = readNode("/sys/block/mmcblk0/queue/scheduler").ifBlank { "--" }
        val fbe = readProp("ro.crypto.type").ifBlank { "--" }
        val fnMode = readProp("ro.crypto.volume.filenames_mode").ifBlank { "--" }

        cachedStaticEmmc = listOf(
            HwRow(appCtx.getString(R.string.hw_lbl_storage_type), "Samsung eMMC 5.1 (mmcblk0)"),
            HwRow(appCtx.getString(R.string.hw_lbl_chip_date), "$mmcName · $mmcDate"),
            HwRow(appCtx.getString(R.string.hw_lbl_pre_eol), mmcPreEol),
            HwRow(appCtx.getString(R.string.hw_lbl_wear), mmcLife),
            HwRow(appCtx.getString(R.string.hw_lbl_scheduler), sched),
            HwRow(appCtx.getString(R.string.hw_lbl_encryption), "$fbe ($fnMode)")
        )

        val dtModel = readNode("/proc/device-tree/model").replace("\u0000", "").ifBlank { "MT6853V/NZA" }
        val i2cSummary = buildList {
            for (d in listOf("0-0011", "3-0008", "5-0034", "5-004e", "6-0034")) {
                val n = readNode("/sys/bus/i2c/devices/$d/name")
                if (n.isNotBlank()) add("$d: $n")
            }
        }
        cachedStaticIc = buildList {
            add(HwRow("Device-Tree", dtModel))
            add(HwRow("SPI Touch", "spi1.0 (synaptics_tcm)"))
            i2cSummary.forEach { entry ->
                add(HwRow("I2C ${entry.substringBefore(':')}", entry.substringAfter(':').trim()))
            }
            add(HwRow(appCtx.getString(R.string.hw_lbl_sensors), appCtx.getString(R.string.hw_no_hardware)))
            add(HwRow(appCtx.getString(R.string.hw_lbl_drm_audio), appCtx.getString(R.string.hw_no_hardware)))
        }

        if (RootBridge.isConnected()) {
            staticLoaded = true
        }
    }

    /**
     * Reads ONLY the sysfs/proc/IPC nodes required for [onlyTab] (or all tabs when null).
     * Dramatically reduces CPU wake-ups, battery drain, and root IPC overhead.
     */
    @SuppressLint("MissingPermission")
    suspend fun readSnapshot(onlyTab: HardwareTab? = null, forceGeoRefresh: Boolean = false): HardwareSnapshot = withContext(Dispatchers.IO) {
        loadStaticIfNeeded()
        val hasPerm = hasCellPermissions()
        val map = mutableMapOf<HardwareTab, List<HwCard>>()

        if (onlyTab == null || onlyTab == HardwareTab.OVERVIEW) {
            val uptime = HardwareParsers.formatUptime(readNode("/proc/uptime"))
            val loadavg = readNode("/proc/loadavg").split(' ').take(3).joinToString(" / ").ifBlank { "--" }
            val cpuLoadStr = readCpuLoad()
            val memMap = HardwareParsers.parseMemInfoKb(readNode("/proc/meminfo"))
            val memTotal = (memMap["MemTotal"] ?: 0L) * 1024L
            val memAvail = (memMap["MemAvailable"] ?: 0L) * 1024L
            val bmIntent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = readNode("/sys/class/power_supply/battery/capacity")
                .ifBlank { bmIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }?.toString() ?: "--" }
            val status = readNode("/sys/class/power_supply/battery/status").ifBlank { "--" }
            val battTempC = HardwareParsers.parseTempTenthsC(readNode("/sys/class/power_supply/battery/temp"))
                ?: bmIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1000)?.takeIf { it > -500 }?.div(10.0)
            val ttlState = readTtlLabelCached()

            val liveOverviewCard = HwCard(
                appCtx.getString(R.string.hw_card_live_summary),
                listOf(
                    HwRow(appCtx.getString(R.string.hw_lbl_uptime), uptime),
                    HwRow(appCtx.getString(R.string.hw_lbl_load_avg), loadavg),
                    HwRow(appCtx.getString(R.string.hw_lbl_cpu_load), cpuLoadStr),
                    HwRow(appCtx.getString(R.string.hw_lbl_ram_free_total), "${HardwareParsers.formatBytes(memAvail)} / ${HardwareParsers.formatBytes(memTotal)}"),
                    HwRow(appCtx.getString(R.string.hw_lbl_battery), "$level% · ${battTempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--"} · $status"),
                    HwRow(appCtx.getString(R.string.hw_lbl_ttl), ttlState)
                )
            )
            map[HardwareTab.OVERVIEW] = listOf(liveOverviewCard, HwCard(appCtx.getString(R.string.hw_card_device_fw), cachedStaticOverview))
        }

        if (onlyTab == null || onlyTab == HardwareTab.SOC_GPU) {
            val cpuLoadStr = readCpuLoad()
            val c0Freq = readNode("/sys/devices/system/cpu/cpufreq/policy0/scaling_cur_freq").toLongOrNull()?.div(1000)?.let { "$it MHz" } ?: "--"
            val c6Freq = readNode("/sys/devices/system/cpu/cpufreq/policy6/scaling_cur_freq").toLongOrNull()?.div(1000)?.let { "$it MHz" } ?: "--"
            val (gpuFreq, gpuLoad) = HardwareParsers.parseGpuVarDump(readNode("/proc/gpufreq/gpufreq_var_dump"))
            val backlight = readNode("/sys/class/backlight/panel/brightness").ifBlank { "--" }

            val socLiveCard = HwCard(
                appCtx.getString(R.string.hw_card_live_clocks),
                listOf(
                    HwRow(appCtx.getString(R.string.hw_lbl_cpu_total_load), cpuLoadStr),
                    HwRow("A55 Cluster (policy0)", c0Freq),
                    HwRow("A76 Cluster (policy6)", c6Freq),
                    HwRow(appCtx.getString(R.string.hw_lbl_gpu_freq_load), "$gpuFreq · $gpuLoad"),
                    HwRow(appCtx.getString(R.string.hw_lbl_backlight), "$backlight / 306")
                )
            )
            map[HardwareTab.SOC_GPU] = listOf(socLiveCard, HwCard(appCtx.getString(R.string.hw_card_hw_topology), cachedStaticSoc))
        }

        if (onlyTab == null || onlyTab == HardwareTab.BATTERY_THERMAL) {
            val bmIntent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = readNode("/sys/class/power_supply/battery/capacity")
                .ifBlank { bmIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }?.toString() ?: "--" }
            val status = readNode("/sys/class/power_supply/battery/status").ifBlank { "--" }
            val chgType = readNode("/sys/class/power_supply/battery/charging_type").ifBlank { "--" }
            val voltV = HardwareParsers.parseVoltageUvToVolts(readNode("/sys/class/power_supply/battery/voltage_now"))
                ?: bmIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.div(1000.0)
            val currMa = HardwareParsers.parseCurrentUaToMa(readNode("/sys/class/power_supply/battery/batt_current_ua_now"))
                ?: readNode("/sys/class/power_supply/battery/current_now").toDoubleOrNull()
            val battTempC = HardwareParsers.parseTempTenthsC(readNode("/sys/class/power_supply/battery/temp"))
                ?: bmIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1000)?.takeIf { it > -500 }?.div(10.0)
            val chgTempC = HardwareParsers.parseTempTenthsC(readNode("/sys/class/power_supply/battery/chg_temp"))

            val thermalRows = mutableListOf<HwRow>()
            val validZones = listOf(
                "thermal_zone4", "thermal_zone1", "thermal_zone2",
                "thermal_zone3", "thermal_zone7", "thermal_zone23",
                "thermal_zone6", "thermal_zone25"
            )
            validZones.forEach { z ->
                val type = readNode("/sys/class/thermal/$z/type")
                if (type.isNotBlank() && HardwareParsers.isValidThermalZone(z, type)) {
                    val c = HardwareParsers.parseTempMilliC(readNode("/sys/class/thermal/$z/temp"))
                    if (c != null) {
                        thermalRows.add(HwRow(HardwareParsers.labelForThermalType(type), String.format(Locale.US, "%.1f °C", c)))
                    }
                }
            }
            listOf(
                "sec-ap-thermistor" to "SEC AP Thermistor",
                "sec-cp-thermistor" to "SEC CP Thermistor",
                "sec-pa-thermistor" to "SEC PA Thermistor",
                "sec-wf-thermistor" to "SEC Wi-Fi Thermistor"
            ).forEach { (dir, label) ->
                val c = HardwareParsers.parseTempTenthsC(readNode("/sys/class/sec/$dir/temperature"))
                if (c != null) {
                    thermalRows.add(HwRow(label, String.format(Locale.US, "%.1f °C", c)))
                }
            }

            val battLiveRows = listOf(
                HwRow(appCtx.getString(R.string.hw_lbl_level_status), "$level% · $status ($chgType)"),
                HwRow(appCtx.getString(R.string.hw_lbl_voltage), voltV?.let { String.format(Locale.US, "%.3f V", it) } ?: "--"),
                HwRow(appCtx.getString(R.string.hw_lbl_current), currMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "--"),
                HwRow(appCtx.getString(R.string.hw_lbl_power), HardwareParsers.formatPowerWatts(voltV, currMa)),
                HwRow(appCtx.getString(R.string.hw_lbl_batt_temp), battTempC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "--"),
                HwRow(appCtx.getString(R.string.hw_lbl_chg_temp), chgTempC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "--")
            )
            map[HardwareTab.BATTERY_THERMAL] = listOf(
                HwCard(appCtx.getString(R.string.hw_card_batt_live), battLiveRows),
                HwCard(appCtx.getString(R.string.hw_card_thermal), thermalRows),
                HwCard(appCtx.getString(R.string.hw_card_batt_design), cachedStaticBattery)
            )
        }

        if (onlyTab == null || onlyTab == HardwareTab.RAM_EMMC) {
            val memMap = HardwareParsers.parseMemInfoKb(readNode("/proc/meminfo"))
            val memTotal = (memMap["MemTotal"] ?: 0L) * 1024L
            val memAvail = (memMap["MemAvailable"] ?: 0L) * 1024L
            val zramSize = readNode("/sys/block/zram0/disksize").toLongOrNull() ?: 0L
            val zramAlgo = readNode("/sys/block/zram0/comp_algorithm").ifBlank { "--" }
            val zramMm = readNode("/sys/block/zram0/mm_stat").split(Regex("\\s+"))
            val zramOrig = zramMm.getOrNull(0)?.toLongOrNull() ?: 0L
            val zramComp = zramMm.getOrNull(1)?.toLongOrNull() ?: 0L
            val psiCpu = readNode("/proc/pressure/cpu").lineSequence().firstOrNull()?.substringAfter("some ")?.substringBefore(" total") ?: "--"
            val psiMem = readNode("/proc/pressure/memory").lineSequence().firstOrNull()?.substringAfter("some ")?.substringBefore(" total") ?: "--"
            val psiIo = readNode("/proc/pressure/io").lineSequence().firstOrNull()?.substringAfter("some ")?.substringBefore(" total") ?: "--"
            val dataAvail = PathSafetyGuard.getDataAvailableBytes()
            val dataTotal = PathSafetyGuard.getDataTotalBytes()

            val ramLiveCard = HwCard(
                appCtx.getString(R.string.hw_card_ram_zram),
                listOf(
                    HwRow(appCtx.getString(R.string.hw_lbl_ram_avail), "${HardwareParsers.formatBytes(memAvail)} / ${HardwareParsers.formatBytes(memTotal)}"),
                    HwRow(appCtx.getString(R.string.hw_lbl_zram_used), "${HardwareParsers.formatBytes(zramOrig)} (cmp ${HardwareParsers.formatBytes(zramComp)}) / ${HardwareParsers.formatBytes(zramSize)}"),
                    HwRow(appCtx.getString(R.string.hw_lbl_zram_algo), zramAlgo),
                    HwRow("PSI CPU", psiCpu),
                    HwRow("PSI Memory", psiMem),
                    HwRow("PSI I/O", psiIo),
                    HwRow(appCtx.getString(R.string.hw_lbl_data_free), "${HardwareParsers.formatBytes(dataAvail)} / ${HardwareParsers.formatBytes(dataTotal)}")
                )
            )
            map[HardwareTab.RAM_EMMC] = listOf(ramLiveCard, HwCard(appCtx.getString(R.string.hw_card_emmc), cachedStaticEmmc))
        }

        if (onlyTab == null || onlyTab == HardwareTab.NETWORK_MODEM) {
            val operator = runCatching { tm.networkOperatorName }.getOrDefault("").ifBlank { "--" }
            val plmn = runCatching { tm.networkOperator }.getOrDefault("").ifBlank { "--" }
            val netRows = mutableListOf(
                HwRow(appCtx.getString(R.string.hw_lbl_operator), "$operator ($plmn)")
            )
            if (hasPerm) {
                val cells = runCatching { netMonster.getCells() }.getOrDefault(emptyList())
                val primary = cells.firstOrNull()
                netRows.add(HwRow(appCtx.getString(R.string.hw_lbl_cells), "${cells.size} (${primary?.javaClass?.simpleName ?: "--"})"))
                primary?.let { c ->
                    netRows.add(HwRow(appCtx.getString(R.string.hw_lbl_primary_band), c.band?.name ?: "--"))
                    netRows.add(HwRow(appCtx.getString(R.string.hw_lbl_primary_rsrp), "${c.signal?.dbm ?: "--"} dBm"))
                }
            }
            val ips = readInterfaceIps()
            val geo = NetworkGeoRepository.getCachedOrTriggerRefresh(force = forceGeoRefresh)
            netRows.add(HwRow("Public IPv4", geo.publicIpv4 ?: "--"))
            netRows.add(HwRow("Public IPv6", geo.effectiveIpv6() ?: "--"))
            netRows.add(HwRow("ISP / ASN", geo.formatIspAsn() ?: "--"))
            netRows.add(HwRow("GeoIP", geo.formatLocation() ?: "--"))
            netRows.add(HwRow("WAN IPv4 (rmnet0)", ips["rmnet0"] ?: geo.localIpv4 ?: "--"))
            netRows.add(HwRow("WAN IPv6 (rmnet0)", geo.localIpv6 ?: "--"))
            netRows.add(HwRow("IMS IP (rmnet1)", ips["rmnet1"] ?: "--"))
            netRows.add(HwRow("Hotspot IP (swlan0)", ips["swlan0"] ?: "--"))
            netRows.add(HwRow(appCtx.getString(R.string.hw_lbl_ttl_status), readTtlLabelCached()))
            map[HardwareTab.NETWORK_MODEM] = listOf(HwCard(appCtx.getString(R.string.hw_card_net_modem), netRows))
        }

        if (onlyTab == null || onlyTab == HardwareTab.SYSTEM_IC) {
            map[HardwareTab.SYSTEM_IC] = listOf(HwCard(appCtx.getString(R.string.hw_card_dt_ic), cachedStaticIc))
        }

        HardwareSnapshot(
            cardsByTab = map,
            hasCellPermissions = hasPerm,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun readInterfaceIps(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ipv4 = iface.inetAddresses.toList()
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress ?: continue
                map[iface.name] = ipv4
            }
        }
        return map
    }

    companion object {
        private const val TTL_CACHE_MS = 5_000L
    }
}
