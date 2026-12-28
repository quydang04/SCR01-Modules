package com.scr01.utilities.signal

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.tweaks.WanSpeedSampler
import cz.mroczis.netmonster.core.factory.NetMonsterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

class SignalTelemetryEngine(context: Context) {

    private val appCtx = context.applicationContext
    private val netMonster by lazy { NetMonsterFactory.get(appCtx) }
    private val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val lm = appCtx.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private fun hasRequiredPermissions(): Boolean {
        val fine = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val phone = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        return fine && phone
    }

    private fun isLocationEnabled(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        lm.isLocationEnabled
    } else {
        @Suppress("DEPRECATION")
        Settings.Secure.getInt(appCtx.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF) != Settings.Secure.LOCATION_MODE_OFF
    }

    @SuppressLint("MissingPermission")
    suspend fun readSnapshot(includeLiveSpeed: Boolean = true): SignalSnapshot = withContext(Dispatchers.IO) {
        coroutineScope {
            val speedJob = if (includeLiveSpeed) async { WanSpeedSampler.sampleOnce(500L) } else null

            val hasPerm = hasRequiredPermissions()
            val locOn = isLocationEnabled()
            val operator = runCatching { tm.networkOperatorName.orEmpty() }.getOrDefault("")
            val simCarrier = runCatching { tm.simOperatorName.orEmpty() }.getOrDefault("")
            val fallbackPlmn = CellVendorReader.normalizePlmn(
                runCatching { tm.networkOperator.orEmpty() }.getOrDefault("")
            ).ifBlank { null }
            val dataState = runCatching { tm.dataState }.getOrDefault(-1)

            var snap: SignalSnapshot? = null
            if (hasPerm && locOn) {
                val cells = runCatching { netMonster.getCells() }.getOrDefault(emptyList())
                if (cells.isNotEmpty()) {
                    val ss = runCatching { tm.serviceState }.getOrNull()
                    val bws = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ss != null) {
                        runCatching { ss.cellBandwidths.toList() }.getOrDefault(emptyList())
                    } else emptyList()
                    val duplex = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ss != null) {
                        when (runCatching { ss.duplexMode }.getOrDefault(ServiceState.DUPLEX_MODE_UNKNOWN)) {
                            ServiceState.DUPLEX_MODE_FDD -> "FDD"
                            ServiceState.DUPLEX_MODE_TDD -> "TDD"
                            else -> null
                        }
                    } else null
                    val roaming = runCatching { ss?.roaming == true }.getOrDefault(false)
                    val candidate = SignalMapper.mapCellsToSnapshot(
                        cells = cells,
                        operatorName = operator,
                        hasPermission = true,
                        locationEnabled = true,
                        cellBandwidthsKhz = bws,
                        duplexModeLabel = duplex,
                        dataStateCode = dataState,
                        isRoaming = roaming,
                        simCarrierName = simCarrier,
                        fallbackPlmn = fallbackPlmn
                    )
                    val isComplete = candidate.primaryCell != null &&
                        candidate.primaryCell.bandLabel != "--" &&
                        (candidate.nrSecondaryCell == null || candidate.nrSecondaryCell.bandLabel != "--")
                    if (isComplete) {
                        snap = candidate
                    }
                }
            }

            // Primary high-fidelity Root path (works from background & even if NetMonster was restricted)
            if (snap == null) {
                val rootRes = RootBridge.exec(StructuredCommands.CMD_TELEPHONY_CELLS, timeoutMs = 5_000)
                if (rootRes != null && rootRes.isSuccess && rootRes.stdout.isNotBlank()) {
                    snap = parseRootTelephonyJson(
                        jsonStr = rootRes.stdout,
                        fallbackOperator = operator,
                        fallbackPlmn = fallbackPlmn,
                        hasPermission = hasPerm,
                        locationEnabled = locOn
                    )
                }
            }

            // Final safety fallback: text dumpsys telephony.registry parser
            if (snap == null || snap.primaryCell == null) {
                val dump = RootBridge.exec(StructuredCommands.CMD_DUMPSYS_TELEPHONY, timeoutMs = 5_000)?.stdout.orEmpty()
                val parsedDump = TelephonyDumpParser.parse(
                    dump = dump,
                    fallbackOperator = operator,
                    fallbackPlmn = fallbackPlmn,
                    hasPermission = hasPerm,
                    locationEnabled = locOn
                )
                if (snap == null || parsedDump.primaryCell != null) {
                    snap = parsedDump
                }
            }

            val vendor = CellVendorReader.lookup(
                plmn = snap.plmn,
                tac = snap.primaryCell?.tacLac,
                enbOrNci = snap.primaryCell?.enbId?.toLong() ?: snap.primaryCell?.fullCellId?.toLongOrNull()
            )
            val (rxBps, txBps) = speedJob?.await() ?: (0L to 0L)
            snap.copy(
                rxBytesPerSec = rxBps,
                txBytesPerSec = txBps,
                vendorMatchSummary = vendor
            )
        }
    }

    /** Fast summary string for `/status` (zero live-speed delay). */
    suspend fun readFastSummary(): String {
        val snap = readSnapshot(includeLiveSpeed = false)
        val bands = snap.caBands.joinToString("+").ifBlank { snap.primaryCell?.bandLabel ?: "--" }
        val rsrp = snap.primaryCell?.rsrp?.let { "${it.roundToInt()} dBm" } ?: "--"
        return "${snap.networkModeBadge} · $bands · $rsrp"
    }

    companion object {
        internal fun parseRootTelephonyJson(
            jsonStr: String,
            fallbackOperator: String = "",
            fallbackPlmn: String? = null,
            hasPermission: Boolean = false,
            locationEnabled: Boolean = false,
            nowMs: Long = System.currentTimeMillis()
        ): SignalSnapshot? = runCatching {
            val root = JSONObject(jsonStr)
            val operator = root.optString("operator").ifBlank { fallbackOperator }.ifBlank { "--" }
            val simCarrier = root.optString("simCarrier").takeIf { it.isNotBlank() }
            val netOpPlmn = CellVendorReader.normalizePlmn(root.optString("netOp")).ifBlank { null }
            val dataState = root.optInt("dataState", -1)
            val duplex = root.optString("duplex").takeIf { it.isNotBlank() }
            val roaming = root.optBoolean("roaming", false)
            val nrConnected = root.optBoolean("nrConnected", false)

            val bwsKhz = mutableListOf<Int>()
            root.optJSONArray("bandwidths")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val bw = arr.optInt(i, -1)
                    if (bw > 0 && bw < 500_000) bwsKhz.add(bw)
                }
            }
            val (bwLabels, totalBw) = SignalMapper.formatTotalBandwidthKhz(bwsKhz)

            val sigLte = root.optJSONObject("sigLte")
            val sigNr = root.optJSONObject("sigNr")

            val parsedLte = mutableListOf<Pair<Boolean, CellUiModel>>()
            val parsedNr = mutableListOf<Pair<Boolean, CellUiModel>>()
            val parsedOther = mutableListOf<Pair<Boolean, CellUiModel>>()
            var detectedPlmn: String? = null

            root.optJSONArray("cells")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    val rat = c.optString("rat")
                    val registered = c.optBoolean("registered", false)
                    val mcc = c.optString("mcc")
                    val mnc = c.optString("mnc")
                    if (registered && mcc.isNotBlank() && mnc.isNotBlank() && detectedPlmn == null) {
                        detectedPlmn = "$mcc-$mnc"
                    }

                    when (rat) {
                        "LTE" -> {
                            val earfcn = optValidInt(c, "earfcn")
                            val resolved = RfFrequencyResolver.resolveLteEarfcn(earfcn)
                            val ci = optValidInt(c, "ci")
                            val enb = ci?.takeIf { it > 0 }?.let { it / 256 }
                            val sec = ci?.takeIf { it > 0 }?.let { it % 256 }
                            val cellIdLabel = when {
                                enb != null && sec != null -> "$enb-$sec"
                                ci != null -> ci.toString()
                                else -> null
                            }
                            val rsrp = optValidInt(c, "rsrp")?.takeIf { it in -150..-30 }?.toDouble()
                            val rsrq = optValidInt(c, "rsrq")?.takeIf { it in -35..5 }?.toDouble()
                            val sinr = optValidInt(c, "rssnr")?.takeIf { it in -30..50 }?.toDouble()
                            val ta = optValidInt(c, "ta")?.takeIf { it in 0..1282 }
                            parsedLte.add(
                                registered to CellUiModel(
                                    rat = "LTE",
                                    techDetailLabel = "4G LTE",
                                    connectionRole = if (registered) "PCC" else "NBR",
                                    isPrimary = registered,
                                    isSecondary = false,
                                    bandLabel = resolved?.bandLabel ?: "--",
                                    frequencyMhz = resolved?.frequencyMhz,
                                    duplexMode = if (registered) (duplex ?: resolved?.duplex) else resolved?.duplex,
                                    bandwidthMhz = SignalMapper.formatBandwidthKhz(optValidInt(c, "bw"))
                                        ?: if (registered) bwLabels.firstOrNull() else null,
                                    arfcn = earfcn,
                                    pci = optValidInt(c, "pci"),
                                    enbId = enb,
                                    sectorId = sec,
                                    fullCellId = ci?.toString(),
                                    cellIdLabel = cellIdLabel,
                                    tacLac = optValidInt(c, "tac"),
                                    rsrp = rsrp,
                                    rsrq = rsrq,
                                    sinr = sinr,
                                    rssi = optValidInt(c, "rssi")?.takeIf { it in -140..-10 },
                                    cqi = optValidInt(c, "cqi")?.takeIf { it in 0..30 },
                                    ta = ta,
                                    estimatedDistanceMeters = RfFrequencyResolver.estimateLteDistanceMeters(ta),
                                    quality = SignalMapper.classifyRsrp(rsrp),
                                    rsrqQuality = SignalMapper.classifyRsrq(rsrq),
                                    sinrQuality = SignalMapper.classifySinr(sinr)
                                )
                            )
                        }
                        "NR" -> {
                            val arfcn = optValidInt(c, "nrarfcn")
                            val resolved = RfFrequencyResolver.resolveNrArfcn(arfcn)
                            val nci = if (c.has("nci")) c.optLong("nci").takeIf { it > 0L } else null
                            val ssRsrp = optValidInt(c, "ssRsrp")?.takeIf { it in -156..-30 }?.toDouble()
                            val ssRsrq = optValidInt(c, "ssRsrq")?.takeIf { it in -43..20 }?.toDouble()
                            val ssSinr = optValidInt(c, "ssSinr")?.takeIf { it in -25..50 }?.toDouble()
                            val csiRsrp = optValidInt(c, "csiRsrp")?.takeIf { it in -156..-30 }
                            val csiRsrq = optValidInt(c, "csiRsrq")?.takeIf { it in -43..20 }
                            val csiSinr = optValidInt(c, "csiSinr")?.takeIf { it in -25..50 }
                            val rsrp = ssRsrp ?: csiRsrp?.toDouble()
                            val rsrq = ssRsrq ?: csiRsrq?.toDouble()
                            val sinr = ssSinr ?: csiSinr?.toDouble()
                            parsedNr.add(
                                registered to CellUiModel(
                                    rat = "NR",
                                    techDetailLabel = if (registered) "5G NR · NSA" else "5G NR",
                                    connectionRole = if (registered) "SCC" else "NBR",
                                    isPrimary = false,
                                    isSecondary = registered,
                                    bandLabel = resolved?.bandLabel ?: "--",
                                    frequencyMhz = resolved?.frequencyMhz,
                                    duplexMode = resolved?.duplex,
                                    bandwidthMhz = if (registered) bwLabels.getOrNull(1) else null,
                                    arfcn = arfcn,
                                    pci = optValidInt(c, "pci"),
                                    fullCellId = nci?.toString(),
                                    cellIdLabel = nci?.toString(),
                                    tacLac = optValidInt(c, "tac"),
                                    rsrp = rsrp,
                                    rsrq = rsrq,
                                    sinr = sinr,
                                    csiRsrp = csiRsrp,
                                    csiRsrq = csiRsrq,
                                    csiSinr = csiSinr,
                                    quality = SignalMapper.classifyRsrp(rsrp),
                                    rsrqQuality = SignalMapper.classifyRsrq(rsrq),
                                    sinrQuality = SignalMapper.classifySinr(sinr)
                                )
                            )
                        }
                        "WCDMA", "GSM" -> {
                            val rsrp = (optValidInt(c, "rscp") ?: optValidInt(c, "rssi"))?.toDouble()
                            val arfcn = optValidInt(c, "uarfcn") ?: optValidInt(c, "arfcn")
                            parsedOther.add(
                                registered to CellUiModel(
                                    rat = rat,
                                    techDetailLabel = if (rat == "WCDMA") "3G WCDMA" else "2G GSM",
                                    connectionRole = if (registered) "PCC" else "NBR",
                                    isPrimary = registered,
                                    isSecondary = false,
                                    bandLabel = "--",
                                    arfcn = arfcn,
                                    pci = optValidInt(c, "pci"),
                                    fullCellId = optValidInt(c, "ci")?.toString(),
                                    cellIdLabel = optValidInt(c, "ci")?.toString(),
                                    tacLac = optValidInt(c, "tac"),
                                    rsrp = rsrp,
                                    rssi = optValidInt(c, "rssi"),
                                    quality = SignalMapper.classifyRsrp(rsrp)
                                )
                            )
                        }
                    }
                }
            }

            // Enrich registered LTE / NR cells with fresher SignalStrength readings if present
            val rawPrimaryLte = parsedLte.firstOrNull { it.first }?.second
                ?: parsedLte.maxByOrNull { it.second.rsrp ?: -999.0 }?.takeIf { sigLte != null }?.second?.copy(
                    isPrimary = true,
                    connectionRole = "PCC"
                )
            val primaryLte = rawPrimaryLte?.let { lte ->
                val freshRsrp = sigLte?.let { optValidInt(it, "rsrp")?.takeIf { v -> v in -150..-30 }?.toDouble() } ?: lte.rsrp
                val freshRsrq = sigLte?.let { optValidInt(it, "rsrq")?.takeIf { v -> v in -35..5 }?.toDouble() } ?: lte.rsrq
                val freshSinr = sigLte?.let { optValidInt(it, "rssnr")?.takeIf { v -> v in -30..50 }?.toDouble() } ?: lte.sinr
                val freshRssi = sigLte?.let { optValidInt(it, "rssi")?.takeIf { v -> v in -140..-10 } } ?: lte.rssi
                val freshCqi = sigLte?.let { optValidInt(it, "cqi")?.takeIf { v -> v in 0..30 } } ?: lte.cqi
                val freshTa = sigLte?.let { optValidInt(it, "ta")?.takeIf { v -> v in 0..1282 } } ?: lte.ta
                lte.copy(
                    rsrp = freshRsrp,
                    rsrq = freshRsrq,
                    sinr = freshSinr,
                    rssi = freshRssi,
                    cqi = freshCqi,
                    ta = freshTa,
                    estimatedDistanceMeters = RfFrequencyResolver.estimateLteDistanceMeters(freshTa),
                    quality = SignalMapper.classifyRsrp(freshRsrp),
                    rsrqQuality = SignalMapper.classifyRsrq(freshRsrq),
                    sinrQuality = SignalMapper.classifySinr(freshSinr)
                )
            }

            val rawSecondaryNr = parsedNr.firstOrNull { it.first }?.second
                ?: if (nrConnected || sigNr != null) parsedNr.maxByOrNull { it.second.rsrp ?: -999.0 }?.second else null
            val secondaryNr = rawSecondaryNr?.let { nr ->
                val freshRsrp = sigNr?.let { optValidInt(it, "ssRsrp")?.takeIf { v -> v in -156..-30 }?.toDouble() } ?: nr.rsrp
                val freshRsrq = sigNr?.let { optValidInt(it, "ssRsrq")?.takeIf { v -> v in -43..20 }?.toDouble() } ?: nr.rsrq
                val freshSinr = sigNr?.let { optValidInt(it, "ssSinr")?.takeIf { v -> v in -25..50 }?.toDouble() } ?: nr.sinr
                nr.copy(
                    isPrimary = false,
                    isSecondary = true,
                    connectionRole = "SCC",
                    techDetailLabel = "5G NR · NSA",
                    bandwidthMhz = nr.bandwidthMhz ?: bwLabels.getOrNull(1),
                    rsrp = freshRsrp,
                    rsrq = freshRsrq,
                    sinr = freshSinr,
                    quality = SignalMapper.classifyRsrp(freshRsrp),
                    rsrqQuality = SignalMapper.classifyRsrq(freshRsrq),
                    sinrQuality = SignalMapper.classifySinr(freshSinr)
                )
            }

            val primaryCell = primaryLte
                ?: parsedOther.firstOrNull { it.first }?.second
                ?: secondaryNr?.copy(isPrimary = true, isSecondary = false, connectionRole = "PCC", techDetailLabel = "5G NR · SA")
            val activeNrScc = if (primaryLte != null) secondaryNr else null

            val neighbors = buildList {
                parsedLte.filter { !it.first }.forEach { add(it.second) }
                parsedNr.filter { !it.first }.forEach { add(it.second) }
                parsedOther.filter { !it.first }.forEach { add(it.second) }
            }.sortedByDescending { it.rsrp ?: it.rssi?.toDouble() ?: -999.0 }

            val caBands = linkedSetOf<String>()
            primaryCell?.bandLabel?.takeIf { it != "--" }?.let { caBands.add(it) }
            activeNrScc?.bandLabel?.takeIf { it != "--" }?.let { caBands.add(it) }

            val badge = when {
                primaryLte != null && activeNrScc != null -> "5G NSA"
                primaryLte == null && primaryCell?.rat == "NR" -> "5G SA"
                primaryLte != null && caBands.size > 1 -> "4G+ CA"
                primaryLte != null -> "4G LTE"
                primaryCell?.rat == "WCDMA" -> "3G WCDMA"
                primaryCell?.rat == "GSM" -> "2G GSM"
                else -> "--"
            }

            SignalSnapshot(
                hasPermission = hasPermission,
                locationEnabled = locationEnabled,
                operatorName = operator,
                simCarrierName = simCarrier,
                plmn = detectedPlmn ?: netOpPlmn ?: fallbackPlmn,
                networkModeBadge = badge,
                primaryCell = primaryCell,
                nrSecondaryCell = activeNrScc,
                caBands = caBands.toList(),
                cellBandwidthsMhz = bwLabels,
                totalBandwidthMhz = totalBw,
                duplexModeLabel = duplex ?: primaryCell?.duplexMode,
                dataStateCode = dataState,
                isRoaming = roaming,
                secondaryCells = listOfNotNull(activeNrScc),
                neighborCells = neighbors,
                fromRootFallback = !locationEnabled,
                updatedAtMs = nowMs
            )
        }.getOrNull()

        private fun optValidInt(obj: JSONObject, key: String): Int? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val v = obj.optInt(key, Int.MAX_VALUE)
            return if (v == Int.MAX_VALUE || v == Int.MIN_VALUE) null else v
        }
    }
}
