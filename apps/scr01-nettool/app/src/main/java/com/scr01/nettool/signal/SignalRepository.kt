package com.scr01.nettool.signal

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.TrafficStats
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import cz.mroczis.netmonster.core.factory.NetMonsterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

class SignalRepository(private val context: Context) {

    private val appContext = context.applicationContext
    private val netMonster = NetMonsterFactory.get(appContext)
    private val telephonyManager =
        appContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var lastRxBytes: Long = TrafficStats.UNSUPPORTED.toLong()
    private var lastTxBytes: Long = TrafficStats.UNSUPPORTED.toLong()
    private var lastTrafficTimeMs: Long = 0L

    fun hasRequiredPermissions(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val phone = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        return fine && phone
    }

    fun isLocationEnabled(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            val mode = Settings.Secure.getInt(
                appContext.contentResolver,
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF
            )
            mode != Settings.Secure.LOCATION_MODE_OFF
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun readSnapshot(): SignalSnapshot = withContext(Dispatchers.IO) {
        val hasPerm = hasRequiredPermissions()
        val locEnabled = isLocationEnabled()
        val operator = runCatching { telephonyManager.networkOperatorName.orEmpty() }
            .getOrDefault("")
        val networkOp = runCatching { telephonyManager.networkOperator.orEmpty() }
            .getOrDefault("")
        val fallbackPlmn = CellVendorDb.normalizePlmn(networkOp).ifBlank { null }
        val simCarrier = runCatching { telephonyManager.simOperatorName.orEmpty() }
            .getOrDefault("")
        val dataState = runCatching { telephonyManager.dataState }.getOrDefault(-1)
        val (mobileIp, hotspotIp) = readActiveIpv4Addresses()
        val (rxBps, txBps) = computeMobileThroughput()

        if (!hasPerm || !locEnabled) {
            return@withContext SignalSnapshot(
                hasPermission = hasPerm,
                locationEnabled = locEnabled,
                operatorName = operator.ifBlank { "--" },
                simCarrierName = simCarrier.ifBlank { null },
                plmn = null,
                networkModeBadge = "--",
                primaryCell = null,
                caBands = emptyList(),
                dataStateCode = dataState,
                mobileIp = mobileIp,
                hotspotIp = hotspotIp,
                rxBytesPerSec = rxBps,
                txBytesPerSec = txBps,
                secondaryCells = emptyList(),
                neighborCells = emptyList(),
                updatedAtMs = System.currentTimeMillis()
            )
        }

        val cells = runCatching { netMonster.getCells() }.getOrDefault(emptyList())
        val ss = runCatching { telephonyManager.serviceState }.getOrNull()
        val bandwidths = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ss != null) {
            runCatching { ss.cellBandwidths.toList() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val duplex = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ss != null) {
            when (runCatching { ss.duplexMode }.getOrDefault(ServiceState.DUPLEX_MODE_UNKNOWN)) {
                ServiceState.DUPLEX_MODE_FDD -> "FDD"
                ServiceState.DUPLEX_MODE_TDD -> "TDD"
                else -> null
            }
        } else {
            null
        }
        val roaming = runCatching { ss?.roaming == true }.getOrDefault(false)

        SignalMapper.mapCellsToSnapshot(
            cells = cells,
            operatorName = operator,
            hasPermission = true,
            locationEnabled = true,
            cellBandwidthsKhz = bandwidths,
            duplexModeLabel = duplex,
            dataStateCode = dataState,
            isRoaming = roaming,
            simCarrierName = simCarrier,
            mobileIp = mobileIp,
            hotspotIp = hotspotIp,
            rxBytesPerSec = rxBps,
            txBytesPerSec = txBps,
            fallbackPlmn = fallbackPlmn
        )
    }

    private fun readActiveIpv4Addresses(): Pair<String?, String?> {
        val mobileCandidates = mutableListOf<Pair<String, String>>()
        val hotspotPrimary = mutableListOf<Pair<String, String>>()
        val hotspotUsb = mutableListOf<Pair<String, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                val ipv4 = iface.inetAddresses.toList()
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress ?: continue
                when {
                    name.startsWith("rmnet") || name.startsWith("v4-rmnet") ||
                        name.startsWith("ccmni") || name.startsWith("seth_lte") ->
                        mobileCandidates.add(name to ipv4)
                    name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("softap") ->
                        hotspotPrimary.add(name to ipv4)
                    name.startsWith("rndis") ->
                        hotspotUsb.add(name to ipv4)
                }
            }
        }
        val mobileIp = mobileCandidates.minByOrNull { (name, _) ->
            val digits = name.filter { it.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE
            val prefixOrder = if (name.startsWith("rmnet")) 0 else 1
            prefixOrder * 1000 + digits
        }?.second
        val hotspotIp = (hotspotPrimary.minByOrNull { it.first } ?: hotspotUsb.minByOrNull { it.first })?.second
        return mobileIp to hotspotIp
    }

    private fun computeMobileThroughput(): Pair<Long, Long> {
        val now = SystemClock.elapsedRealtime()
        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            return 0L to 0L
        }
        if (lastTrafficTimeMs == 0L || now <= lastTrafficTimeMs || rx < lastRxBytes || tx < lastTxBytes) {
            lastRxBytes = rx
            lastTxBytes = tx
            lastTrafficTimeMs = now
            return 0L to 0L
        }
        val dtSec = (now - lastTrafficTimeMs) / 1000.0
        val rxRate = ((rx - lastRxBytes) / dtSec).toLong().coerceAtLeast(0L)
        val txRate = ((tx - lastTxBytes) / dtSec).toLong().coerceAtLeast(0L)
        lastRxBytes = rx
        lastTxBytes = tx
        lastTrafficTimeMs = now
        return rxRate to txRate
    }
}
