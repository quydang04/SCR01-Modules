package com.scr01.nettool.signal

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

data class GeoParsed(
    val ip: String? = null,
    val isp: String? = null,
    val asn: String? = null,
    val city: String? = null,
    val countryCode: String? = null
)

data class NetworkGeoInfo(
    val publicIpv4: String? = null,
    val publicIpv6: String? = null,
    val isp: String? = null,
    val asn: String? = null,
    val city: String? = null,
    val countryCode: String? = null
) {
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
        val cleanCc = countryCode?.takeIf { it.isNotBlank() }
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
 * Lightweight zero-dependency Public IPv4/IPv6 + GeoIP resolver with 5-minute RAM cache.
 * Non-blocking on Signal polling ticks; invalidates whenever rmnet0 local IPv4/IPv6 changes or force=true.
 */
object NetworkGeoResolver {
    private const val CACHE_TTL_MS = 5 * 60_000L
    private const val TIMEOUT_MS = 4_000
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var cached: NetworkGeoInfo? = null
    @Volatile
    private var cachedFingerprint: String = ""
    @Volatile
    private var cachedElapsedMs: Long = 0L

    fun getCachedOrRefreshAsync(
        localIpv4: String?,
        localIpv6: String?,
        force: Boolean = false
    ): NetworkGeoInfo {
        val fp = "${localIpv4.orEmpty()}|${localIpv6.orEmpty()}"
        val valid = !force && cached != null && cachedElapsedMs > 0L &&
            fp == cachedFingerprint &&
            (SystemClock.elapsedRealtime() - cachedElapsedMs) < CACHE_TTL_MS

        if (!valid && inFlight.compareAndSet(false, true)) {
            bgScope.launch {
                try {
                    val fetched = fetchAll(localIpv6)
                    if (fetched.publicIpv4 != null || fetched.isp != null) {
                        cached = fetched
                        cachedFingerprint = fp
                        cachedElapsedMs = SystemClock.elapsedRealtime()
                    } else {
                        cached = fetched
                    }
                } finally {
                    inFlight.set(false)
                }
            }
        }
        return cached ?: NetworkGeoInfo(publicIpv6 = localIpv6)
    }

    private suspend fun fetchAll(localIpv6: String?): NetworkGeoInfo = coroutineScope {
        val geoDef = async(Dispatchers.IO) { fetchGeo() }
        val v4Def = async(Dispatchers.IO) { fetchPlainIp(IPV4_URLS, isIpv6 = false) }
        val v6Def = async(Dispatchers.IO) { fetchPlainIp(IPV6_URLS, isIpv6 = true) }

        val geo = geoDef.await()
        val pubV4 = v4Def.await() ?: geo?.ip?.takeIf { it.contains('.') && !it.contains(':') }
        val pubV6 = v6Def.await() ?: localIpv6
        NetworkGeoInfo(
            publicIpv4 = pubV4,
            publicIpv6 = pubV6,
            isp = geo?.isp,
            asn = geo?.asn,
            city = geo?.city,
            countryCode = geo?.countryCode
        )
    }

    private fun fetchGeo(): GeoParsed? {
        httpGet("https://ipwho.is/")?.let { parseIpWhoIsJson(it)?.let { g -> return g } }
        httpGet("https://ipinfo.io/json")?.let { parseIpInfoJson(it)?.let { g -> return g } }
        return null
    }

    private fun fetchPlainIp(urls: Array<String>, isIpv6: Boolean): String? {
        for (url in urls) {
            val text = httpGet(url)?.trim() ?: continue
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

    private fun httpGet(urlStr: String): String? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/json, text/plain")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    fun parseIpWhoIsJson(jsonStr: String): GeoParsed? = runCatching {
        val obj = JSONObject(jsonStr)
        if (!obj.optBoolean("success", true)) return@runCatching null
        val conn = obj.optJSONObject("connection")
        val asn = conn?.optLong("asn", 0L)?.takeIf { it > 0L }?.let { "AS$it" }
        val isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty() }.ifBlank { null }
        GeoParsed(
            ip = obj.optString("ip").ifBlank { null },
            isp = isp,
            asn = asn,
            city = obj.optString("city").ifBlank { null },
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
        val isp = if (asn != null) rawOrg.substringAfter(' ', "").trim().ifBlank { null }
        else rawOrg.ifBlank { null }
        GeoParsed(
            ip = ip,
            isp = isp,
            asn = asn,
            city = obj.optString("city").ifBlank { null },
            countryCode = obj.optString("country").ifBlank { null }
        )
    }.getOrNull()

    private val IPV4_URLS = arrayOf("https://api4.ipify.org", "https://ipv4.icanhazip.com")
    private val IPV6_URLS = arrayOf("https://api6.ipify.org", "https://ipv6.icanhazip.com")
}
