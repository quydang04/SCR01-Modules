package com.scr01.utilities.root

import android.annotation.SuppressLint
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.Message
import android.system.Os
import android.system.OsConstants
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class Scr01RootService : RootService() {

    private val binder = object : IScr01RootApi.Stub() {

        override fun getUid(): Int = Os.getuid()

        override fun readSysNode(path: String): String {
            return runCatching {
                val f = File(path)
                if (!f.exists() || !f.canRead()) return ""
                f.inputStream().use { input ->
                    val buf = ByteArray(65536)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (total < 65536) {
                        val n = input.read(buf, 0, minOf(buf.size, 65536 - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString("UTF-8").trim()
                }
            }.getOrDefault("")
        }

        override fun writeSysNode(path: String, value: String): Boolean {
            if (!SysNodeAllowlist.isAllowedWrite(path, value)) return false
            return runCatching {
                File(path).writeText(value.trim() + "\n", Charsets.UTF_8)
                true
            }.getOrDefault(false)
        }

        override fun execStructured(cmdId: Int, args: Array<String>?, timeoutMs: Int): CommandResultParcel {
            if (cmdId == StructuredCommands.CMD_SOFTAP_ACTION) {
                return handleSoftApAction(args ?: emptyArray())
            }
            if (cmdId == StructuredCommands.CMD_SYNC_BOOT_HOOK) {
                return handleSyncBootHook(args ?: emptyArray())
            }
            if (cmdId == StructuredCommands.CMD_DATA_USAGE_QUERY) {
                return handleDataUsageQuery(args ?: emptyArray())
            }
            if (cmdId == StructuredCommands.CMD_TELEPHONY_CELLS) {
                return handleTelephonyCellsQuery()
            }
            if (cmdId == StructuredCommands.CMD_PREPARE_LOCALE_SHUTDOWN) {
                return handlePrepareLocaleShutdown()
            }
            if (cmdId == StructuredCommands.CMD_APPLY_LOCALE) {
                return handleApplyLocale(args ?: emptyArray())
            }
            if (cmdId == StructuredCommands.CMD_APPLY_EPHEMERAL_LOCALE) {
                return handleApplyEphemeralLocale(args ?: emptyArray())
            }
            if (cmdId == StructuredCommands.CMD_PIN_SAFE_BOOT_LOCALE) {
                return handlePinSafeBootLocale(args ?: emptyArray())
            }
            if (cmdId == StructuredCommands.CMD_POWER_ACTION) {
                val sub = args?.firstOrNull()
                if (sub == "reboot" || sub == "shutdown") {
                    handlePrepareLocaleShutdown()
                }
            }
            val argvList = StructuredCommands.buildArgvList(cmdId, args)
                ?: return CommandResultParcel(-1, "", "Command rejected by allowlist", false)
            val safeTimeout = timeoutMs.coerceIn(1000, 600_000).toLong()
            val maxOutChars = when (cmdId) {
                StructuredCommands.CMD_DUMPSYS_NETSTATS,
                StructuredCommands.CMD_DUMPSYS_WIFI,
                StructuredCommands.CMD_DUMPSYS_TELEPHONY -> 524_288
                else -> 262_144
            }
            val allOut = StringBuilder()
            val allErr = StringBuilder()
            var lastCode = 0
            for (argv in argvList) {
                val res = runArgv(argv, safeTimeout, maxOutChars)
                if (res.stdout.isNotEmpty()) {
                    if (allOut.isNotEmpty()) allOut.append('\n')
                    allOut.append(res.stdout)
                }
                if (res.stderr.isNotEmpty()) {
                    if (allErr.isNotEmpty()) allErr.append('\n')
                    allErr.append(res.stderr)
                }
                lastCode = res.exitCode
                if (res.timedOut || lastCode != 0) {
                    return CommandResultParcel(lastCode, allOut.toString(), allErr.toString(), res.timedOut)
                }
            }
            return CommandResultParcel(lastCode, allOut.toString(), allErr.toString(), false)
        }

        override fun statEntry(path: String): FileStatParcel? = runCatching {
            statInternal(path)
        }.getOrNull()

        override fun listDir(path: String): List<FileStatParcel> {
            return runCatching {
                val dir = File(path)
                val children = dir.listFiles() ?: return emptyList()
                children.mapNotNull { child ->
                    runCatching { statInternal(child.absolutePath) }.getOrNull()
                }.sortedWith(compareBy<FileStatParcel> { !it.isDir }.thenBy { it.name.lowercase() })
            }.getOrDefault(emptyList())
        }

        override fun chmod(path: String, mode: Int): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching {
                Os.chmod(path, mode and 0x0FFF)
                true
            }.getOrDefault(false)
        }

        override fun chown(path: String, uid: Int, gid: Int): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching {
                Os.chown(path, uid, gid)
                true
            }.getOrDefault(false)
        }

        override fun mkdirs(path: String): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching { File(path).mkdirs() }.getOrDefault(false)
        }

        override fun renamePath(src: String, dst: String): Boolean {
            if (!PathSafetyGuard.isWritable(src) || !PathSafetyGuard.isWritable(dst)) return false
            return runCatching { File(src).renameTo(File(dst)) }.getOrDefault(false)
        }

        override fun deleteRecursive(path: String): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching { deleteNoFollow(File(path)) }.getOrDefault(false)
        }

        override fun getFileSystemService(): IBinder = FileSystemManager.getService()
    }

    private fun statInternal(path: String): FileStatParcel {
        val st = Os.lstat(path)
        val isLink = OsConstants.S_ISLNK(st.st_mode)
        val isDir = OsConstants.S_ISDIR(st.st_mode)
        val linkTarget = if (isLink) runCatching { Os.readlink(path) }.getOrDefault("") else ""
        val effectiveDir = if (isDir) {
            true
        } else if (isLink) {
            runCatching { Os.stat(path).st_mode.let { OsConstants.S_ISDIR(it) } }.getOrDefault(false)
        } else {
            false
        }
        val name = if (path == "/") "/" else path.substringAfterLast('/')
        return FileStatParcel(
            name = name,
            path = path,
            size = st.st_size,
            mode = st.st_mode,
            uid = st.st_uid,
            gid = st.st_gid,
            mtimeSec = st.st_mtime,
            isDir = effectiveDir,
            isSymlink = isLink,
            symlinkTarget = linkTarget
        )
    }

    private fun deleteNoFollow(target: File): Boolean {
        val st = runCatching { Os.lstat(target.absolutePath) }.getOrNull() ?: return false
        val isLink = OsConstants.S_ISLNK(st.st_mode)
        val isDir = OsConstants.S_ISDIR(st.st_mode)
        if (!isLink && isDir) {
            target.listFiles()?.forEach { child ->
                if (!deleteNoFollow(child)) return false
            }
        }
        return target.delete()
    }

    private fun handleDataUsageQuery(args: Array<String>): CommandResultParcel {
        val todayStartMs = args.getOrNull(0)?.toLongOrNull()
        val threeDayStartMs = args.getOrNull(1)?.toLongOrNull()
        val cycleStartMs = args.getOrNull(2)?.toLongOrNull()
        val nowMs = args.getOrNull(3)?.toLongOrNull() ?: System.currentTimeMillis()
        if (todayStartMs == null || threeDayStartMs == null || cycleStartMs == null) {
            return CommandResultParcel(-1, "", "Missing time window args", false)
        }
        return runCatching {
            val nsm = applicationContext.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
            val tm = applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("MissingPermission", "HardwareIds")
            val subId = runCatching { tm.subscriberId }.getOrNull()?.takeIf { it.isNotBlank() }

            fun queryBytes(startMs: Long): Long {
                @Suppress("DEPRECATION")
                val b = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, subId, startMs, nowMs)
                return (b?.rxBytes ?: 0L) + (b?.txBytes ?: 0L)
            }
            val today = queryBytes(todayStartMs)
            val d3 = queryBytes(threeDayStartMs)
            val cycle = queryBytes(cycleStartMs)
            CommandResultParcel(0, "$today,$d3,$cycle", "", false)
        }.getOrElse {
            CommandResultParcel(-1, "", it.cause?.message ?: it.message ?: "netstats query failed", false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleTelephonyCellsQuery(): CommandResultParcel {
        return runCatching {
            val tm = applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val root = JSONObject()
            root.put("operator", runCatching { tm.networkOperatorName.orEmpty() }.getOrDefault(""))
            root.put("simCarrier", runCatching { tm.simOperatorName.orEmpty() }.getOrDefault(""))
            root.put("netOp", runCatching { tm.networkOperator.orEmpty() }.getOrDefault(""))
            root.put("dataState", runCatching { tm.dataState }.getOrDefault(-1))

            val ss = runCatching { tm.serviceState }.getOrNull()
            if (ss != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val bwsArr = JSONArray()
                runCatching { ss.cellBandwidths }.getOrNull()?.forEach { bw ->
                    if (bw > 0 && bw < 500_000) bwsArr.put(bw)
                }
                root.put("bandwidths", bwsArr)
                root.put(
                    "duplex",
                    when (runCatching { ss.duplexMode }.getOrDefault(ServiceState.DUPLEX_MODE_UNKNOWN)) {
                        ServiceState.DUPLEX_MODE_FDD -> "FDD"
                        ServiceState.DUPLEX_MODE_TDD -> "TDD"
                        else -> ""
                    }
                )
                root.put("roaming", runCatching { ss.roaming }.getOrDefault(false))
                val ssStr = ss.toString()
                root.put("nrConnected", ssStr.contains("nrState=CONNECTED"))
            }

            // Capture live SignalStrength LTE & NR summaries (often fresher than cached CellInfo)
            val sig = runCatching { tm.signalStrength }.getOrNull()
            if (sig != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val strengths = runCatching { sig.cellSignalStrengths }.getOrDefault(emptyList())
                strengths.forEach { s ->
                    when (s) {
                        is CellSignalStrengthLte -> {
                            root.put("sigLte", JSONObject().apply {
                                putIfValidInt("rsrp", s.rsrp)
                                putIfValidInt("rsrq", s.rsrq)
                                putIfValidInt("rssnr", s.rssnr)
                                putIfValidInt("rssi", s.rssi)
                                putIfValidInt("cqi", s.cqi)
                                putIfValidInt("ta", s.timingAdvance)
                            })
                        }
                        is CellSignalStrengthNr -> {
                            root.put("sigNr", JSONObject().apply {
                                putIfValidInt("ssRsrp", s.ssRsrp)
                                putIfValidInt("ssRsrq", s.ssRsrq)
                                putIfValidInt("ssSinr", s.ssSinr)
                                putIfValidInt("csiRsrp", s.csiRsrp)
                                putIfValidInt("csiRsrq", s.csiRsrq)
                                putIfValidInt("csiSinr", s.csiSinr)
                            })
                        }
                    }
                }
            }

            val cellsArr = JSONArray()
            val allCells = runCatching { tm.allCellInfo }.getOrDefault(emptyList())
            allCells.forEach { ci ->
                val obj = JSONObject()
                obj.put("registered", ci.isRegistered)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    obj.put("connStatus", ci.cellConnectionStatus)
                }
                when {
                    ci is CellInfoLte -> {
                        val id = ci.cellIdentity
                        val s = ci.cellSignalStrength
                        obj.put("rat", "LTE")
                        obj.putIfValidInt("ci", id.ci)
                        obj.putIfValidInt("pci", id.pci)
                        obj.putIfValidInt("tac", id.tac)
                        obj.putIfValidInt("earfcn", id.earfcn)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            obj.putIfValidInt("bw", id.bandwidth)
                            obj.put("mcc", id.mccString.orEmpty())
                            obj.put("mnc", id.mncString.orEmpty())
                        }
                        obj.putIfValidInt("rsrp", s.rsrp)
                        obj.putIfValidInt("rsrq", s.rsrq)
                        obj.putIfValidInt("rssnr", s.rssnr)
                        obj.putIfValidInt("cqi", s.cqi)
                        obj.putIfValidInt("ta", s.timingAdvance)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            obj.putIfValidInt("rssi", s.rssi)
                        }
                        cellsArr.put(obj)
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ci is CellInfoNr -> {
                        val id = ci.cellIdentity as? android.telephony.CellIdentityNr
                        val s = ci.cellSignalStrength as? CellSignalStrengthNr
                        if (id != null && s != null) {
                            obj.put("rat", "NR")
                            val nci = id.nci
                            if (nci != CellInfo.UNAVAILABLE_LONG && nci > 0L) obj.put("nci", nci)
                            obj.putIfValidInt("pci", id.pci)
                            obj.putIfValidInt("tac", id.tac)
                            obj.putIfValidInt("nrarfcn", id.nrarfcn)
                            obj.put("mcc", id.mccString.orEmpty())
                            obj.put("mnc", id.mncString.orEmpty())
                            obj.putIfValidInt("ssRsrp", s.ssRsrp)
                            obj.putIfValidInt("ssRsrq", s.ssRsrq)
                            obj.putIfValidInt("ssSinr", s.ssSinr)
                            obj.putIfValidInt("csiRsrp", s.csiRsrp)
                            obj.putIfValidInt("csiRsrq", s.csiRsrq)
                            obj.putIfValidInt("csiSinr", s.csiSinr)
                            cellsArr.put(obj)
                        }
                    }
                    ci is CellInfoWcdma -> {
                        val id = ci.cellIdentity
                        val s = ci.cellSignalStrength
                        obj.put("rat", "WCDMA")
                        obj.putIfValidInt("ci", id.cid)
                        obj.putIfValidInt("pci", id.psc)
                        obj.putIfValidInt("tac", id.lac)
                        obj.putIfValidInt("uarfcn", id.uarfcn)
                        obj.putIfValidInt("rscp", s.dbm)
                        cellsArr.put(obj)
                    }
                    ci is CellInfoGsm -> {
                        val id = ci.cellIdentity
                        val s = ci.cellSignalStrength
                        obj.put("rat", "GSM")
                        obj.putIfValidInt("ci", id.cid)
                        obj.putIfValidInt("pci", id.bsic)
                        obj.putIfValidInt("tac", id.lac)
                        obj.putIfValidInt("arfcn", id.arfcn)
                        obj.putIfValidInt("rssi", s.dbm)
                        cellsArr.put(obj)
                    }
                }
            }
            root.put("cells", cellsArr)
            CommandResultParcel(0, root.toString(), "", false)
        }.getOrElse {
            CommandResultParcel(-1, "", it.cause?.message ?: it.message ?: "telephony query failed", false)
        }
    }

    private fun JSONObject.putIfValidInt(key: String, value: Int) {
        if (value != Int.MAX_VALUE && value != Int.MIN_VALUE) {
            put(key, value)
        }
    }

    private fun handleSyncBootHook(args: Array<String>): CommandResultParcel {
        val op = args.getOrNull(0) ?: return CommandResultParcel(-1, "", "Missing op", false)
        val hookFile = File(StructuredCommands.BOOT_HOOK_PATH)
        return runCatching {
            when (op) {
                "enable" -> {
                    val parent = hookFile.parentFile
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs()
                        runCatching { Os.chmod(parent.absolutePath, 0x1ED) } // 0755
                    }
                    val desired = StructuredCommands.BOOT_HOOK_CONTENT
                    val current = if (hookFile.isFile) runCatching { hookFile.readText(Charsets.UTF_8) }.getOrNull() else null
                    if (current == desired) {
                        // Already up to date — skip rewrite to protect eMMC
                        runCatching { Os.chmod(hookFile.absolutePath, 0x1ED) }
                        return CommandResultParcel(0, "unchanged", "", false)
                    }
                    val tmp = File(hookFile.parentFile, "${hookFile.name}.tmp")
                    tmp.writeText(desired, Charsets.UTF_8)
                    Os.chmod(tmp.absolutePath, 0x1ED) // 0755
                    if (!tmp.renameTo(hookFile)) {
                        hookFile.writeText(desired, Charsets.UTF_8)
                        Os.chmod(hookFile.absolutePath, 0x1ED)
                        tmp.delete()
                    }
                    CommandResultParcel(0, "installed", "", false)
                }
                "disable" -> {
                    if (hookFile.exists()) hookFile.delete()
                    CommandResultParcel(0, "removed", "", false)
                }
                else -> CommandResultParcel(-1, "", "Unknown op", false)
            }
        }.getOrElse {
            CommandResultParcel(-1, "", it.message ?: "hook sync failed", false)
        }
    }

    private fun handleSoftApAction(args: Array<String>): CommandResultParcel {
        val op = args.getOrNull(0) ?: return CommandResultParcel(-1, "", "Missing op", false)
        return try {
            when (op) {
                "get_pass" -> {
                    val pass = readSoftApPassphraseRoot()
                        ?: return CommandResultParcel(-1, "", "Unable to read passphrase", false)
                    CommandResultParcel(0, pass, "", false)
                }
                "toggle" -> {
                    val enable = when (args.getOrNull(1)) {
                        "on" -> true
                        "off" -> false
                        else -> return CommandResultParcel(-1, "", "Invalid toggle arg", false)
                    }
                    val (ok, detail) = setSoftApEnabledRoot(enable)
                    if (ok) CommandResultParcel(0, if (enable) "enabled" else "disabled", "", false)
                    else CommandResultParcel(-1, "", detail.ifBlank { "Failed to toggle SoftAP" }, false)
                }
                "set_band" -> {
                    val targetBand = when (args.getOrNull(1)) {
                        "2.4" -> 1 // SoftApConfiguration.BAND_2GHZ
                        "5" -> 2   // SoftApConfiguration.BAND_5GHZ
                        else -> return CommandResultParcel(-1, "", "Invalid band arg", false)
                    }
                    val msg = updateSoftApConfigRoot(newSsid = null, newPass = null, targetBand = targetBand)
                    CommandResultParcel(0, msg, "", false)
                }
                "set_config" -> {
                    // args: ["set_config", ssidOrEmpty, passOrEmpty]
                    val ssidArg = args.getOrNull(1)?.takeIf { it.isNotEmpty() }
                    val passArg = args.getOrNull(2)?.takeIf { it.isNotEmpty() }
                    if (ssidArg == null && passArg == null) {
                        return CommandResultParcel(-1, "", "Nothing to update", false)
                    }
                    if (ssidArg != null && (ssidArg.toByteArray(Charsets.UTF_8).size !in 1..32 || ssidArg.any { it.code < 0x20 })) {
                        return CommandResultParcel(-1, "", "Invalid SSID (1-32 UTF-8 bytes)", false)
                    }
                    if (passArg != null && (passArg.length !in 8..63 || passArg.any { it.code !in 0x20..0x7E })) {
                        return CommandResultParcel(-1, "", "Invalid passphrase (8-63 printable ASCII)", false)
                    }
                    val msg = updateSoftApConfigRoot(newSsid = ssidArg, newPass = passArg, targetBand = null)
                    CommandResultParcel(0, msg, "", false)
                }
                else -> CommandResultParcel(-1, "", "Unknown SoftAP op", false)
            }
        } catch (e: Exception) {
            CommandResultParcel(-1, "", e.cause?.message ?: e.message ?: e.javaClass.simpleName, false)
        }
    }

    private fun getSemWifiManager(): Any? = runCatching {
        applicationContext.getSystemService("sem_wifi")
    }.getOrNull()

    private fun getWifiManager(): WifiManager? = runCatching {
        applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }.getOrNull()

    private fun getSoftApConfigObject(): Any? {
        getSemWifiManager()?.let { sem ->
            val cfg = runCatching { sem.javaClass.getMethod("getSoftApConfiguration").invoke(sem) }.getOrNull()
            if (cfg != null) return cfg
        }
        getWifiManager()?.let { wm ->
            val cfg = runCatching { wm.javaClass.getMethod("getSoftApConfiguration").invoke(wm) }.getOrNull()
            if (cfg != null) return cfg
        }
        return null
    }

    private fun isSoftApActiveNow(): Boolean {
        getSemWifiManager()?.let { sem ->
            val enabled = runCatching { sem.javaClass.getMethod("isWifiApEnabled").invoke(sem) as? Boolean }.getOrNull()
            if (enabled == true) return true
            val apState = runCatching { sem.javaClass.getMethod("getWifiApState").invoke(sem) as? Int }.getOrNull()
            if (apState == 13) return true // WIFI_AP_STATE_ENABLED
        }
        getWifiManager()?.let { wm ->
            val apState = runCatching { wm.javaClass.getMethod("getWifiApState").invoke(wm) as? Int }.getOrNull()
            if (apState == 13) return true
        }
        val statusRes = runArgv(
            listOf("/vendor/bin/hostapd_cli", "-p", "/data/vendor/wifi/hostapd/ctrl", "-i", "swlan0", "status"),
            3000L
        )
        return statusRes.exitCode == 0 && statusRes.stdout.contains("state=ENABLED")
    }

    private fun setSoftApEnabledRoot(enable: Boolean): Pair<Boolean, String> {
        val errors = mutableListOf<String>()

        if (!enable) {
            // 1. TetheringManager.stopTethering(TETHERING_WIFI = 0)
            val tmStopped = runCatching {
                val tm = applicationContext.getSystemService("tethering") ?: error("tethering service null")
                tm.javaClass.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(tm, 0)
                true
            }.onFailure { errors.add("tm_stop=${it.cause?.message ?: it.message}") }.getOrDefault(false)
            if (tmStopped) return true to "stopped_tm"

            // 2. ConnectivityManager.stopTethering(0)
            val cmStopped = runCatching {
                val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: error("cm null")
                cm.javaClass.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(cm, 0)
                true
            }.onFailure { errors.add("cm_stop=${it.cause?.message ?: it.message}") }.getOrDefault(false)
            if (cmStopped) return true to "stopped_cm"

            // 3. SemWifiManager.setWifiApEnabled(null, false)
            val semStopped = runCatching {
                val sem = getSemWifiManager() ?: error("sem_wifi null")
                val cfgCls = Class.forName("android.net.wifi.SoftApConfiguration")
                val ok = sem.javaClass.getMethod("setWifiApEnabled", cfgCls, Boolean::class.javaPrimitiveType)
                    .invoke(sem, null, false) as? Boolean
                ok == true
            }.onFailure { errors.add("sem_stop=${it.cause?.message ?: it.message}") }.getOrDefault(false)
            if (semStopped) return true to "stopped_sem"

            return false to "Stop SoftAP failed (${errors.joinToString("; ")})"
        }

        // ENABLE path:
        // 1. Primary: TetheringManager.startTethering(TetheringRequest, Executor, StartTetheringCallback)
        val tmResult = startWifiTetheringViaManager()
        if (tmResult.first) return tmResult
        errors.add(tmResult.second)

        // 2. Fallback: SemWifiManager.setWifiApEnabled(null, true) (works if caller signature accepted)
        val semOk = runCatching {
            val sem = getSemWifiManager() ?: error("sem_wifi null")
            val cfgCls = Class.forName("android.net.wifi.SoftApConfiguration")
            val ok = sem.javaClass.getMethod("setWifiApEnabled", cfgCls, Boolean::class.javaPrimitiveType)
                .invoke(sem, null, true) as? Boolean
            if (ok == true) {
                waitForSoftApActive(4_000L)
            } else {
                errors.add("sem_start=false")
                false
            }
        }.onFailure { errors.add("sem_start=${it.cause?.message ?: it.message}") }.getOrDefault(false)
        if (semOk) return true to "started_sem"

        return false to "Start SoftAP failed (${errors.joinToString("; ")})"
    }

    private fun startWifiTetheringViaManager(): Pair<Boolean, String> = runCatching {
        val tm = applicationContext.getSystemService("tethering") ?: return false to "tm=null"
        val cbCls = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val latch = CountDownLatch(1)
        val outcome = AtomicReference<String?>(null)
        val started = AtomicReference(false)

        val callbackProxy = if (cbCls.isInterface) {
            Proxy.newProxyInstance(cbCls.classLoader, arrayOf(cbCls)) { _, method, mArgs ->
                when (method.name) {
                    "onTetheringStarted" -> {
                        started.set(true)
                        outcome.set("started")
                        latch.countDown()
                    }
                    "onTetheringFailed" -> {
                        val code = mArgs?.firstOrNull()
                        started.set(false)
                        outcome.set("tethering_failed_code=$code")
                        latch.countDown()
                    }
                }
                null
            }
        } else {
            null
        }
        val directExecutor = Executor { r -> r.run() }

        // Prefer TetheringRequest.Builder(TETHERING_WIFI=0).setShouldShowEntitlementUi(false).build()
        val invoked = runCatching {
            val reqCls = Class.forName("android.net.TetheringManager\$TetheringRequest")
            val builderCls = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val builder = builderCls.getConstructor(Int::class.javaPrimitiveType).newInstance(0)
            builderCls.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false)
            val req = builderCls.getMethod("build").invoke(builder)
            tm.javaClass.getMethod("startTethering", reqCls, Executor::class.java, cbCls)
                .invoke(tm, req, directExecutor, callbackProxy)
            true
        }.getOrElse {
            // Fallback to 3-arg overload startTethering(int, Executor, StartTetheringCallback)
            tm.javaClass.getMethod("startTethering", Int::class.javaPrimitiveType, Executor::class.java, cbCls)
                .invoke(tm, 0, directExecutor, callbackProxy)
            true
        }

        if (!invoked) return false to "tm=not_invoked"
        if (callbackProxy != null) {
            val signaled = latch.await(6_000L, TimeUnit.MILLISECONDS)
            if (started.get()) return true to "started_tm"
            if (signaled && !started.get()) return false to "tm=${outcome.get()}"
        }
        return if (waitForSoftApActive(4_000L)) true to "started_tm_polled"
        else false to "tm=timeout_waiting_ap"
    }.getOrElse {
        false to "tm_err=${it.cause?.message ?: it.message}"
    }

    private fun waitForSoftApActive(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isSoftApActiveNow()) return true
            Thread.sleep(300L)
        }
        return false
    }

    private fun waitForSoftApInactive(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isSoftApActiveNow()) return true
            Thread.sleep(300L)
        }
        return false
    }

    private fun readSoftApPassphraseRoot(): String? {
        getSoftApConfigObject()?.let { cfg ->
            val p = runCatching { cfg.javaClass.getMethod("getPassphrase").invoke(cfg) as? String }.getOrNull()
            if (!p.isNullOrEmpty()) return p
        }
        val xml = runCatching {
            File("/data/misc/apexdata/com.android.wifi/WifiConfigStoreSoftAp.xml").readText(Charsets.UTF_8)
        }.getOrNull() ?: return null
        return Regex("<string\\s+name=\"Passphrase\">(.*?)</string>")
            .find(xml)?.groupValues?.getOrNull(1)
            ?.replace("&amp;", "&")
            ?.replace("&lt;", "<")
            ?.replace("&gt;", ">")
            ?.replace("&quot;", "\"")
            ?.replace("&apos;", "'")
    }

    private fun updateSoftApConfigRoot(
        newSsid: String?,
        newPass: String?,
        targetBand: Int?
    ): String {
        val currentCfg = getSoftApConfigObject() ?: error("getSoftApConfiguration() returned null")
        val builderCls = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
        val builder = builderCls.getConstructor(currentCfg.javaClass).newInstance(currentCfg)
        if (newSsid != null) {
            builderCls.getMethod("setSsid", String::class.java).invoke(builder, newSsid)
        }
        if (newPass != null) {
            val secType = runCatching {
                currentCfg.javaClass.getMethod("getSecurityType").invoke(currentCfg) as? Int
            }.getOrNull()?.takeIf { it == 1 || it == 2 || it == 3 } ?: 1 // WPA2_PSK fallback
            builderCls.getMethod("setPassphrase", String::class.java, Int::class.javaPrimitiveType)
                .invoke(builder, newPass, secType)
        }
        if (targetBand != null) {
            // setBand clears incompatible fixed channel automatically on Android 11
            builderCls.getMethod("setBand", Int::class.javaPrimitiveType).invoke(builder, targetBand)
        }
        val newCfg = builderCls.getMethod("build").invoke(builder)

        val wasActive = isSoftApActiveNow()
        var applied = false

        // 1. Samsung native SemWifiManager.setSoftApConfiguration(SoftApConfiguration) returns VOID!
        getSemWifiManager()?.let { sem ->
            val ok = runCatching {
                sem.javaClass.getMethod("setSoftApConfiguration", newCfg.javaClass).invoke(sem, newCfg)
                true
            }.getOrDefault(false)
            if (ok) applied = true
        }
        // 2. Fallback to standard WifiManager.setSoftApConfiguration (returns boolean)
        if (!applied) {
            getWifiManager()?.let { wm ->
                val ok = runCatching {
                    wm.javaClass.getMethod("setSoftApConfiguration", newCfg.javaClass).invoke(wm, newCfg) as? Boolean
                }.getOrNull()
                if (ok == true) applied = true
            }
        }
        if (!applied) error("setSoftApConfiguration() rejected by framework")

        // Mirror MHSHome WifiConfigUpdateUtils: brief settle then resetSoftAp(Message()) in-place
        Thread.sleep(150L)

        var restarted = false
        if (wasActive) {
            val resetOk = runCatching {
                val sem = getSemWifiManager() ?: error("sem_wifi null")
                sem.javaClass.getMethod("resetSoftAp", Message::class.java).invoke(sem, Message())
                true
            }.getOrDefault(false)
            restarted = if (resetOk) {
                waitForSoftApActive(5_000L)
            } else {
                setSoftApEnabledRoot(false)
                waitForSoftApInactive(3_000L)
                setSoftApEnabledRoot(true).first
            }
        }
        return when {
            wasActive && restarted -> "updated_restarted"
            wasActive && !restarted -> "updated_restart_failed"
            else -> "updated"
        }
    }

    private fun getSystemPropertyFast(key: String): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        sp.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as? String ?: ""
    }.getOrDefault("")

    private fun handlePrepareLocaleShutdown(): CommandResultParcel {
        val fastProp = getSystemPropertyFast("persist.sys.locale").trim()
        val fastSet = runCatching {
            android.provider.Settings.System.getString(applicationContext.contentResolver, "system_locales")
        }.getOrNull()?.trim().orEmpty()
        val ephem = runCatching {
            android.provider.Settings.System.getString(applicationContext.contentResolver, "scr01_vi_ephemeral_mode")
        }.getOrNull()?.trim().orEmpty()
        if (fastProp == "en-US" && fastSet == "en-US" && (ephem == "1" || !readLiveLocaleTag().startsWith("vi", ignoreCase = true))) {
            return CommandResultParcel(0, "already_pinned:en-US", "", false)
        }
        return handlePinSafeBootLocale(arrayOf("pin"))
    }

    private fun readLiveLocaleTag(): String {
        val fromAm = runCatching {
            val am = getActivityManagerService() ?: return@runCatching ""
            val config = am.javaClass.getMethod("getConfiguration").invoke(am) as? android.content.res.Configuration
                ?: return@runCatching ""
            val first = config.locales.toLanguageTags().substringBefore(',').trim().replace('_', '-')
            first
        }.getOrDefault("")
        if (fromAm.isNotEmpty()) return fromAm
        return runArgv(listOf("/system/bin/getprop", "persist.sys.locale"), 2_000L, 128).stdout.trim()
    }

    private fun getActivityManagerService(): Any? {
        val amClass = Class.forName("android.app.ActivityManager")
        return amClass.getMethod("getService").invoke(null)
    }

    private fun putSystemSettingIfChanged(key: String, value: String) {
        val cur = runArgv(listOf("/system/bin/settings", "get", "system", key), 2_000L, 128)
            .stdout.trim()
        val normalizedCur = if (cur == "null") "" else cur
        if (normalizedCur != value) {
            runArgv(listOf("/system/bin/settings", "put", "system", key, value), 2_000L, 64)
        }
    }

    private fun pinDiskBootLocaleToEnUs(): Boolean {
        val curProp = runArgv(listOf("/system/bin/getprop", "persist.sys.locale"), 2_000L, 128).stdout.trim()
        val curDiskProp = runArgv(listOf("/data/adb/ksud", "resetprop", "-P", "persist.sys.locale"), 2_000L, 128).stdout.trim()
        if (curProp != "en-US" || curDiskProp != "en-US") {
            runArgv(listOf("/data/adb/ksud", "resetprop", "-n", "-p", "persist.sys.locale", "en-US"), 3_000L, 64)
        }
        val curSetting = runArgv(listOf("/system/bin/settings", "get", "system", "system_locales"), 2_000L, 128)
            .stdout.trim()
        if (curSetting != "en-US") {
            runArgv(listOf("/system/bin/settings", "put", "system", "system_locales", "en-US"), 2_000L, 64)
        }
        val verifyProp = runArgv(listOf("/system/bin/getprop", "persist.sys.locale"), 2_000L, 128).stdout.trim()
        val verifyDiskProp = runArgv(listOf("/data/adb/ksud", "resetprop", "-P", "persist.sys.locale"), 2_000L, 128).stdout.trim()
        val verifySetting = runArgv(listOf("/system/bin/settings", "get", "system", "system_locales"), 2_000L, 128)
            .stdout.trim()
        return verifyProp == "en-US" && verifyDiskProp == "en-US" && verifySetting == "en-US"
    }

    private fun handlePinSafeBootLocale(args: Array<String>): CommandResultParcel {
        val mode = args.getOrNull(0)?.trim()?.lowercase().orEmpty().ifEmpty { "pin" }
        if (mode == "clear") {
            putSystemSettingIfChanged("scr01_vi_ephemeral_mode", "0")
            putSystemSettingIfChanged("scr01_vi_restore_pending", "0")
            putSystemSettingIfChanged("scr01_vi_desired_locale", "")
            return CommandResultParcel(0, "cleared", "", false)
        }

        val argLocale = args.getOrNull(1)?.trim().orEmpty()
        var desired = when {
            argLocale.startsWith("vi", ignoreCase = true) -> argLocale
            else -> readLiveLocaleTag()
        }
        if (desired.isEmpty()) {
            desired = runArgv(listOf("/system/bin/getprop", "persist.sys.locale"), 2_000L, 128).stdout.trim()
        }
        if (desired.isEmpty()) {
            desired = runArgv(listOf("/system/bin/settings", "get", "system", "system_locales"), 2_000L, 128)
                .stdout.trim().takeIf { it != "null" }.orEmpty()
        }
        if (desired.startsWith("vi", ignoreCase = true)) {
            putSystemSettingIfChanged("scr01_vi_ephemeral_mode", "1")
            putSystemSettingIfChanged("scr01_vi_desired_locale", desired)
            putSystemSettingIfChanged("scr01_vi_restore_pending", "0")
            val pinnedOk = pinDiskBootLocaleToEnUs()
            return if (pinnedOk) {
                CommandResultParcel(0, "pinned:$desired->disk:en-US", "", false)
            } else {
                CommandResultParcel(-1, "", "failed to verify persist.sys.locale/system_locales == en-US", false)
            }
        }
        return CommandResultParcel(0, "noop:$desired", "", false)
    }

    private fun handleApplyEphemeralLocale(args: Array<String>): CommandResultParcel {
        val tag = args.getOrNull(0)?.trim().orEmpty().ifEmpty { "vi-VN" }
        val localeTagRegex = Regex("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8}){0,2}(,[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8}){0,2})*$")
        if (!localeTagRegex.matches(tag)) {
            return CommandResultParcel(-1, "", "Invalid locale tag", false)
        }
        val primaryPrefix = tag.substringBefore(',').substringBefore('-').lowercase()
        return runCatching {
            val am = getActivityManagerService()
                ?: return@runCatching CommandResultParcel(-1, "", "ActivityManager service unavailable", false)
            val getCfg = am.javaClass.getMethod("getConfiguration")
            val updateCfg = am.javaClass.getMethod("updateConfiguration", android.content.res.Configuration::class.java)
            val curCfg = getCfg.invoke(am) as? android.content.res.Configuration
                ?: return@runCatching CommandResultParcel(-1, "", "getConfiguration returned null", false)

            val newCfg = android.content.res.Configuration(curCfg)
            newCfg.setLocales(android.os.LocaleList.forLanguageTags(tag))

            val userSetLocaleField = runCatching {
                android.content.res.Configuration::class.java.getField("userSetLocale")
            }.getOrNull()

            // First attempt: strictly non-persistent RAM-only configuration update
            userSetLocaleField?.setBoolean(newCfg, false)
            updateCfg.invoke(am, newCfg)

            var liveNow = readLiveLocaleTag().lowercase()
            if (!liveNow.startsWith(primaryPrefix)) {
                // Fallback if Samsung ATMS ignores locale updates when userSetLocale=false
                userSetLocaleField?.setBoolean(newCfg, true)
                updateCfg.invoke(am, newCfg)
                liveNow = readLiveLocaleTag().lowercase()
            }

            // Always ensure disk boot locale remains safe en-US so next boot never crashes stock MHSHome
            val curProp = runArgv(listOf("/system/bin/getprop", "persist.sys.locale"), 2_000L, 128).stdout.trim()
            val curDiskProp = runArgv(listOf("/data/adb/ksud", "resetprop", "-P", "persist.sys.locale"), 2_000L, 128).stdout.trim()
            val curSet = runArgv(listOf("/system/bin/settings", "get", "system", "system_locales"), 2_000L, 128)
                .stdout.trim()
            if (curProp != "en-US" || curDiskProp != "en-US" || curSet != "en-US") {
                pinDiskBootLocaleToEnUs()
            }

            if (liveNow.startsWith(primaryPrefix)) {
                putSystemSettingIfChanged("scr01_vi_ephemeral_mode", "1")
                putSystemSettingIfChanged("scr01_vi_desired_locale", tag)
                putSystemSettingIfChanged("scr01_vi_restore_pending", "0")
                CommandResultParcel(0, "ephemeral:$tag", "", false)
            } else {
                CommandResultParcel(-1, "", "live locale did not switch (got $liveNow, want $tag)", false)
            }
        }.getOrElse { e ->
            val msg = (e.cause?.message ?: e.message ?: e.javaClass.simpleName)
            CommandResultParcel(-1, "", "updateConfiguration failed: $msg", false)
        }
    }

    private fun handleApplyLocale(args: Array<String>): CommandResultParcel {
        val tag = args.getOrNull(0)?.trim().orEmpty()
        val localeTagRegex = Regex("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8}){0,2}(,[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8}){0,2})*$")
        if (tag.isEmpty() || !localeTagRegex.matches(tag)) {
            return CommandResultParcel(-1, "", "Invalid locale tag", false)
        }
        return runCatching {
            val localeList = android.os.LocaleList.forLanguageTags(tag)
            val picker = Class.forName("com.android.internal.app.LocalePicker")
            val method = picker.getMethod("updateLocales", android.os.LocaleList::class.java)
            method.invoke(null, localeList)
            CommandResultParcel(0, "applied:$tag", "", false)
        }.getOrElse { e ->
            val msg = (e.cause?.message ?: e.message ?: e.javaClass.simpleName)
            CommandResultParcel(-1, "", "updateLocales failed: $msg", false)
        }
    }

    private fun runArgv(argv: List<String>, timeoutMs: Long, maxOutChars: Int = 262_144): CommandResultParcel {
        var proc: Process? = null
        return try {
            proc = ProcessBuilder(argv).start()
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread {
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        val chunk = CharArray(4096)
                        var total = 0
                        while (total < maxOutChars) {
                            val n = r.read(chunk)
                            if (n <= 0) break
                            outBuf.append(chunk, 0, n)
                            total += n
                        }
                    }
                } catch (_: IOException) {
                }
            }
            val tErr = Thread {
                try {
                    proc.errorStream.bufferedReader().use { r ->
                        val chunk = CharArray(4096)
                        var total = 0
                        while (total < 65_536) {
                            val n = r.read(chunk)
                            if (n <= 0) break
                            errBuf.append(chunk, 0, n)
                            total += n
                        }
                    }
                } catch (_: IOException) {
                }
            }
            tOut.start()
            tErr.start()
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                tOut.join(400)
                tErr.join(400)
                return CommandResultParcel(-1, outBuf.toString().trim(), "Timed out", true)
            }
            tOut.join(800)
            tErr.join(800)
            CommandResultParcel(proc.exitValue(), outBuf.toString().trim(), errBuf.toString().trim(), false)
        } catch (e: Exception) {
            CommandResultParcel(-1, "", e.message ?: e.javaClass.simpleName, false)
        } finally {
            proc?.destroy()
        }
    }

    override fun onBind(intent: Intent): IBinder = binder
}
