package com.scr01.utilities.net

import android.os.SystemClock
import com.scr01.utilities.tweaks.DnsWireCodec
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * IPv4-first bootstrap DNS for DoH upstream endpoints.
 * - Hardcoded Anycast IPv4s for all built-in DoH presets (zero Dns.SYSTEM dependency,
 *   immune to mobile IPv6 stalls and VPN Fake-IP interception).
 * - Direct UDP/53 IPv4 bootstrap (1.1.1.1 / 8.8.8.8) with RAM cache for custom DoH hosts.
 */
object DohBootstrapDns : Dns {
    private const val FRESH_TTL_MS = 5 * 60_000L
    private const val STALE_TTL_MS = 60 * 60_000L
    private const val UDP_TIMEOUT_MS = 1_200
    private val BOOTSTRAP_DNS_IPS = arrayOf("1.1.1.1", "8.8.8.8")
    private val txSeq = AtomicInteger(0x2000)

    private val staticPresets: Map<String, List<String>> = mapOf(
        "dns.adguard-dns.com" to listOf("94.140.14.14", "94.140.15.15"),
        "security.cloudflare-dns.com" to listOf("1.1.1.2", "1.0.0.2"),
        "cloudflare-dns.com" to listOf("1.1.1.1", "1.0.0.1"),
        "freedns.controld.com" to listOf("76.76.2.2", "76.76.10.2"),
        "adblock.dns.mullvad.net" to listOf("194.242.2.3"),
        "dns.nextdns.io" to listOf("45.90.28.0", "45.90.30.0")
    )

    private data class CachedBootstrap(
        val addresses: List<InetAddress>,
        val freshUntilMs: Long,
        val staleUntilMs: Long
    )

    private val cache = ConcurrentHashMap<String, CachedBootstrap>()

    fun clearBootstrapCache() {
        cache.clear()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val key = hostname.trim().trimEnd('.').lowercase()
        staticPresets[key]?.let { ips ->
            return ips.map { InetAddress.getByName(it) }
        }

        val now = SystemClock.elapsedRealtime()
        val cached = cache[key]
        if (cached != null && now < cached.freshUntilMs) {
            return cached.addresses
        }

        val bootstrapped = resolveViaDirectUdp(key)
        if (bootstrapped.isNotEmpty()) {
            cache[key] = CachedBootstrap(
                addresses = bootstrapped,
                freshUntilMs = now + FRESH_TTL_MS,
                staleUntilMs = now + STALE_TTL_MS
            )
            return bootstrapped
        }

        if (cached != null && now < cached.staleUntilMs) {
            return cached.addresses
        }

        val sys = runCatching {
            Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
        }.getOrNull().orEmpty()
        if (sys.isNotEmpty()) {
            cache[key] = CachedBootstrap(
                addresses = sys,
                freshUntilMs = now + 60_000L,
                staleUntilMs = now + STALE_TTL_MS
            )
            return sys
        }
        throw UnknownHostException("Unable to bootstrap DoH host: $hostname")
    }

    private fun resolveViaDirectUdp(hostname: String): List<InetAddress> {
        val txId = txSeq.incrementAndGet() and 0xFFFF
        val query = DnsWireCodec.buildIpv4Query(hostname, txId) ?: return emptyList()
        for (ip in BOOTSTRAP_DNS_IPS) {
            val addrs = runCatching {
                DatagramSocket().use { sock ->
                    sock.soTimeout = UDP_TIMEOUT_MS
                    val target = InetAddress.getByName(ip)
                    sock.send(DatagramPacket(query, query.size, target, 53))
                    val buf = ByteArray(1024)
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val resp = pkt.data.copyOfRange(pkt.offset, pkt.offset + pkt.length)
                    DnsWireCodec.extractIpv4Addresses(resp).map { InetAddress.getByAddress(it) }
                }
            }.getOrNull().orEmpty()
            if (addrs.isNotEmpty()) return addrs
        }
        return emptyList()
    }
}

/**
 * IPv4-first DNS wrapper for Telegram endpoints so API calls do not stall
 * on IPv6-broken mobile or VPN routes.
 */
object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
}

/**
 * Single shared OkHttpClient pool across DoH Forwarder and Telegram Bot.
 * Reuses HTTP/2 connections & thread pool to minimize RAM, CPU, and TLS handshakes.
 */
object SharedHttpClients {
    private val dohConnectionPool = ConnectionPool(4, 45, TimeUnit.SECONDS)
    private val telegramApiPool = ConnectionPool(4, 90, TimeUnit.SECONDS)
    private val telegramPollPool = ConnectionPool(2, 60, TimeUnit.SECONDS)

    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(6, 3, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val dohClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectionPool(dohConnectionPool)
            .dns(DohBootstrapDns)
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(3_000, TimeUnit.MILLISECONDS)
            .readTimeout(3_500, TimeUnit.MILLISECONDS)
            .writeTimeout(2_500, TimeUnit.MILLISECONDS)
            .callTimeout(4_500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun evictDohConnections() {
        runCatching { dohConnectionPool.evictAll() }
    }

    fun evictTelegramConnections() {
        runCatching { telegramApiPool.evictAll() }
        runCatching { telegramPollPool.evictAll() }
    }

    val telegramApiClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectionPool(telegramApiPool)
            .dns(Ipv4FirstDns)
            .pingInterval(15, TimeUnit.SECONDS)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val telegramPollClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectionPool(telegramPollPool)
            .dns(Ipv4FirstDns)
            .pingInterval(15, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(28, TimeUnit.SECONDS)
            .callTimeout(32, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun newFastTelegramClient(callTimeoutMs: Long): OkHttpClient {
        val safeCallMs = callTimeoutMs.coerceIn(500L, 5_000L)
        return telegramApiClient.newBuilder()
            .connectTimeout(minOf(1_200L, safeCallMs), TimeUnit.MILLISECONDS)
            .readTimeout(safeCallMs, TimeUnit.MILLISECONDS)
            .writeTimeout(safeCallMs, TimeUnit.MILLISECONDS)
            .callTimeout(safeCallMs, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}
