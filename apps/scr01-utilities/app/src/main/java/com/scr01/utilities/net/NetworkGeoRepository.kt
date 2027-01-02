package com.scr01.utilities.net

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

data class GeoParsed(
    val ip: String? = null,
    val isp: String? = null,
    val asn: String? = null,
    val city: String? = null,
    val country: String? = null,
    val countryCode: String? = null
)

data class NetworkIpGeoInfo(
    val localIpv4: String? = null,
    val localIpv6: String? = null,
    val publicIpv4: String? = null,
    val publicIpv6: String? = null,
    val isp: String? = null,
    val asn: String? = null,
    val city: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
    val fetchedAtMs: Long = 0L
) {
    fun effectiveIpv4(): String? = publicIpv4 ?: localIpv4
    fun effectiveIpv6(): String? = publicIpv6 ?: localIpv6

    fun formatIspAsn(): String? {
        val cleanIsp = isp?.takeIf { it.isNotBlank() }
        val cleanAsn = asn?.takeIf { it.isNotBlank() }
        return when {
            cleanIsp != null && cleanAsn != null -> "$cleanIsp ($cleanAsn)"
            cleanIsp != null -> cleanIsp
            cleanAsn != null -> cleanAsn
            else -> null
        }
    }

    fun formatLocation(): String? {
        val cleanCity = city?.takeIf { it.isNotBlank() }
        val cleanCc = countryCode?.takeIf { it.isNotBlank() } ?: country?.takeIf { it.isNotBlank() }
        return when {
            cleanCity != null && cleanCc != null -> "$cleanCity, $cleanCc"
            cleanCity != null -> cleanCity
            cleanCc != null -> cleanCc
            else -> null
        }
    }

    fun formatGeoCompact(): String? {
        val parts = listOfNotNull(formatIspAsn(), formatLocation())
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }
}

/**
 * Fetches Public IPv4, IPv6, and GeoIP (ISP / ASN / City / Country) with smart in-memory caching:
 * - Zero disk/eMMC writes
 * - 5-minute TTL, auto-invalidated when rmnet0 local IPv4/IPv6 changes or force=true
 * - Shares SharedHttpClients.dohClient (HTTP/2 pool, short timeouts)
 */
object NetworkGeoRepository {
    private const val CACHE_TTL_MS = 5 * 60_000L
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetchMutex = Mutex()
    private val refreshInFlight = AtomicBoolean(false)

    @Volatile
    private var cached: NetworkIpGeoInfo? = null
    @Volatile
    private var cachedFingerprint: String = ""
    @Volatile
    private var cachedElapsedMs: Long = 0L

    fun readRmnet0LocalIps(): Pair<String?, String?> {
        var bestV4: Pair<String, String>? = null
        var bestV6: Pair<String, String>? = null
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (!name.startsWith("rmnet") && !name.startsWith("v4-rmnet") && !name.startsWith("ccmni")) continue
                // Skip IMS interface rmnet1 when looking for primary mobile WAN
                if (name == "rmnet1") continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (bestV4 == null || name == "rmnet0") bestV4 = name to ip
                    } else if (addr is Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
                        val raw = addr.hostAddress?.substringBefore('%') ?: continue
                        val lower = raw.lowercase()
                        if (!lower.startsWith("fe80") && !lower.startsWith("fc") && !lower.startsWith("fd")) {
                            if (bestV6 == null || name == "rmnet0") bestV6 = name to raw
                        }
                    }
                }
            }
        }
        return bestV4?.second to bestV6?.second
    }

    private fun isCacheValid(fingerprint: String, force: Boolean): Boolean {
        if (force || cached == null || cachedElapsedMs == 0L) return false
        if (fingerprint != cachedFingerprint) return false
        return (SystemClock.elapsedRealtime() - cachedElapsedMs) < CACHE_TTL_MS
    }

    /**
     * Non-blocking for live UI tabs: returns current cached data immediately (with fresh local IPs),
     * and launches a single deduplicated background refresh if cache is stale/invalidated.
     */
    fun getCachedOrTriggerRefresh(force: Boolean = false, onUpdated: ((NetworkIpGeoInfo) -> Unit)? = null): NetworkIpGeoInfo {
        val (localV4, localV6) = readRmnet0LocalIps()
        val fp = "${localV4.orEmpty()}|${localV6.orEmpty()}"
        val valid = isCacheValid(fp, force)
        if (!valid && refreshInFlight.compareAndSet(false, true)) {
            bgScope.launch {
                try {
                    val fresh = fetchOrCached(force = true)
                    onUpdated?.invoke(fresh)
                } finally {
                    refreshInFlight.set(false)
                }
            }
        }
        return cached?.copy(localIpv4 = localV4, localIpv6 = localV6)
            ?: NetworkIpGeoInfo(localIpv4 = localV4, localIpv6 = localV6)
    }

    suspend fun fetchOrCached(force: Boolean = false): NetworkIpGeoInfo {
        val (localV4, localV6) = readRmnet0LocalIps()
        val fp = "${localV4.orEmpty()}|${localV6.orEmpty()}"
        if (isCacheValid(fp, force)) {
            return cached!!.copy(localIpv4 = localV4, localIpv6 = localV6)
        }
        return fetchMutex.withLock {
            val (curV4, curV6) = readRmnet0LocalIps()
            val curFp = "${curV4.orEmpty()}|${curV6.orEmpty()}"
            if (isCacheValid(curFp, force)) {
                return@withLock cached!!.copy(localIpv4 = curV4, localIpv6 = curV6)
            }
            val result = withTimeoutOrNull(4_500L) {
                coroutineScope {
                    val geoDef = async(Dispatchers.IO) { fetchGeo() }
                    val v4Def = async(Dispatchers.IO) { fetchPlainIp(IPV4_URLS, isIpv6 = false) }
                    val v6Def = if (curV6 != null) {
                        async(Dispatchers.IO) { fetchPlainIp(IPV6_URLS, isIpv6 = true) }
                    } else null

                    val geo = geoDef.await()
                    val pubV4 = v4Def.await() ?: geo?.ip?.takeIf { it.contains('.') && !it.contains(':') }
                    val pubV6 = v6Def?.await() ?: curV6

                    NetworkIpGeoInfo(
                        localIpv4 = curV4,
                        localIpv6 = curV6,
                        publicIpv4 = pubV4,
                        publicIpv6 = pubV6,
                        isp = geo?.isp,
                        asn = geo?.asn,
                        city = geo?.city,
                        country = geo?.country,
                        countryCode = geo?.countryCode,
                        fetchedAtMs = System.currentTimeMillis()
                    )
                }
            } ?: NetworkIpGeoInfo(
                localIpv4 = curV4,
                localIpv6 = curV6,
                publicIpv4 = cached?.publicIpv4,
                publicIpv6 = cached?.publicIpv6 ?: curV6,
                isp = cached?.isp,
                asn = cached?.asn,
                city = cached?.city,
                country = cached?.country,
                countryCode = cached?.countryCode,
                fetchedAtMs = System.currentTimeMillis()
            )
            // Only cache for full 5m if at least one remote endpoint succeeded
            if (result.publicIpv4 != null || result.isp != null) {
                cached = result
                cachedFingerprint = curFp
                cachedElapsedMs = SystemClock.elapsedRealtime()
            } else {
                cached = result
            }
            result
        }
    }

    private fun fetchGeo(): GeoParsed? {
        httpGetText("https://ipwho.is/")?.let { body ->
            parseIpWhoIsJson(body)?.let { return it }
        }
        httpGetText("https://ipinfo.io/json")?.let { body ->
            parseIpInfoJson(body)?.let { return it }
        }
        return null
    }

    private fun fetchPlainIp(urls: Array<String>, isIpv6: Boolean): String? {
        for (url in urls) {
            val text = httpGetText(url)?.trim() ?: continue
            val candidate = text.lineSequence().firstOrNull()?.trim().orEmpty()
            if (candidate.isEmpty() || candidate.length > 64) continue
            val valid = if (isIpv6) {
                candidate.contains(':') && !candidate.contains(' ')
            } else {
                candidate.contains('.') && !candidate.contains(':') && !candidate.contains(' ')
            }
            if (valid) return candidate
        }
        return null
    }

    private fun httpGetText(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain")
            .get()
            .build()
        SharedHttpClients.dohClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body?.string()
        }
    }.getOrNull()

    fun parseIpWhoIsJson(jsonStr: String): GeoParsed? = runCatching {
        val obj = JSONObject(jsonStr)
        if (!obj.optBoolean("success", true)) return@runCatching null
        val conn = obj.optJSONObject("connection")
        val rawAsn = conn?.optLong("asn", 0L)?.takeIf { it > 0L }?.let { "AS$it" }
        val isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty() }.ifBlank { null }
        GeoParsed(
            ip = obj.optString("ip").ifBlank { null },
            isp = isp,
            asn = rawAsn,
            city = obj.optString("city").ifBlank { null },
            country = obj.optString("country").ifBlank { null },
            countryCode = obj.optString("country_code").ifBlank { null }
        )
    }.getOrNull()

    fun parseIpInfoJson(jsonStr: String): GeoParsed? = runCatching {
        val obj = JSONObject(jsonStr)
        val ip = obj.optString("ip").ifBlank { null } ?: return@runCatching null
        val rawOrg = obj.optString("org").trim()
        val asn = if (rawOrg.startsWith("AS", ignoreCase = true)) {
            rawOrg.substringBefore(' ').takeIf { it.length > 2 }
        } else null
        val isp = if (asn != null) {
            rawOrg.substringAfter(' ', "").trim().ifBlank { null }
        } else rawOrg.ifBlank { null }
        GeoParsed(
            ip = ip,
            isp = isp,
            asn = asn,
            city = obj.optString("city").ifBlank { null },
            country = obj.optString("country").ifBlank { null },
            countryCode = obj.optString("country").ifBlank { null }
        )
    }.getOrNull()

    private val IPV4_URLS = arrayOf("https://api4.ipify.org", "https://ipv4.icanhazip.com")
    private val IPV6_URLS = arrayOf("https://api6.ipify.org", "https://ipv6.icanhazip.com")
}
