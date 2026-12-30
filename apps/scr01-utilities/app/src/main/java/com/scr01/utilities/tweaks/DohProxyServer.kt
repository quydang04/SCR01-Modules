package com.scr01.utilities.tweaks

import android.os.SystemClock
import com.scr01.utilities.net.SharedHttpClients
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class DohRuntimeStats(
    val running: Boolean,
    val activeUrl: String,
    val blockDot853: Boolean,
    val totalQueries: Long,
    val cacheHits: Long,
    val blockedCount: Long,
    val fallbackCount: Long,
    val lastError: String?
)

/**
 * Lightweight RFC 8484 Local DNS-to-DoH Forwarder (UDP + TCP on 0.0.0.0:5353).
 * - Zero disk writes (in-memory LRU cache, 512 entries)
 * - Handles galaxy.mobilewifi -> 192.168.1.1 locally
 * - Fail-open to clean UDP DNS (AdGuard 94.140.14.14 / Cloudflare 1.1.1.1) if DoH fails
 * - Binds sockets BEFORE applying iptables; clears iptables BEFORE closing sockets
 */
class DohProxyServer {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val workerDispatcher = Dispatchers.IO.limitedParallelism(16)

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    @Volatile private var running = false
    @Volatile private var activeUrl = DohPreset.ADGUARD.fixedUrl!!
    @Volatile private var activeBlockDot = true
    @Volatile private var lastError: String? = null
    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var tcpServer: ServerSocket? = null
    private var udpJob: Job? = null
    private var tcpJob: Job? = null

    private val totalQueries = AtomicLong(0)
    private val cacheHits = AtomicLong(0)
    private val blockedCount = AtomicLong(0)
    private val fallbackCount = AtomicLong(0)
    private val lastEvictMs = AtomicLong(0L)

    fun onNetworkChanged() {
        evictPoolThrottled(minGapMs = 500L)
    }

    private fun evictPoolThrottled(minGapMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val prev = lastEvictMs.get()
        if (now - prev >= minGapMs && lastEvictMs.compareAndSet(prev, now)) {
            SharedHttpClients.evictDohConnections()
        }
    }

    fun startOrUpdate(config: DohConfig): Boolean {
        val targetUrl = config.resolveUrl()
        val targetDot = config.blockDot853

        // Fast path: already bound, only URL or DoT flag changed
        if (running && udpSocket?.isClosed == false) {
            val needIptables = activeBlockDot != targetDot
            activeUrl = targetUrl
            activeBlockDot = targetDot
            lastError = null
            synchronized(cacheLock) { cache.clear() }
            if (needIptables) {
                return applyIptables(targetDot)
            }
            return true
        }

        // Clean slate
        stopAndClearRules()

        activeUrl = targetUrl
        activeBlockDot = targetDot
        lastError = null

        // 1. Bind sockets FIRST before redirecting traffic
        val boundUdp = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", PORT))
            }
        }.getOrElse { e ->
            lastError = "UDP bind: ${e.message}"
            return false
        }

        val boundTcp = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", PORT))
            }
        }.getOrNull() // UDP is mandatory; TCP is best-effort

        udpSocket = boundUdp
        tcpServer = boundTcp
        running = true

        // 2. Apply iptables redirect rules ONLY after sockets are bound
        if (!applyIptables(targetDot)) {
            lastError = "iptables apply failed (check Root)"
            stopAndClearRules()
            return false
        }

        // 3. Start receive loops
        udpJob = scope.launch {
            val buf = ByteArray(2048)
            while (isActive && running && !boundUdp.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                val ok = runCatching { boundUdp.receive(pkt) }.isSuccess
                if (!ok) break
                val reqBytes = pkt.data.copyOfRange(pkt.offset, pkt.offset + pkt.length)
                val clientAddr = pkt.address
                val clientPort = pkt.port
                scope.launch(workerDispatcher) {
                    val resp = resolveQuery(reqBytes, reqBytes.size)
                    if (resp != null) {
                        runCatching {
                            val outPkt = DatagramPacket(resp, resp.size, clientAddr, clientPort)
                            boundUdp.send(outPkt)
                        }
                    }
                }
            }
        }

        if (boundTcp != null) {
            tcpJob = scope.launch {
                while (isActive && running && !boundTcp.isClosed) {
                    val client = runCatching { boundTcp.accept() }.getOrNull() ?: break
                    scope.launch(workerDispatcher) { handleTcpClient(client) }
                }
            }
        }
        return true
    }

    fun stopAndClearRules() {
        // 1. Clear iptables FIRST so clients are never sent to a closed socket
        if (RootBridge.isConnected()) {
            RootBridge.exec(StructuredCommands.CMD_DOH_IPTABLES, arrayOf("clear"), 6000)
        }
        // 2. Close sockets & cancel loops
        running = false
        udpJob?.cancel(); udpJob = null
        tcpJob?.cancel(); tcpJob = null
        runCatching { udpSocket?.close() }; udpSocket = null
        runCatching { tcpServer?.close() }; tcpServer = null
        synchronized(cacheLock) { cache.clear() }
    }

    fun isRunning(): Boolean = running

    fun snapshotStats(): DohRuntimeStats = DohRuntimeStats(
        running = running,
        activeUrl = activeUrl,
        blockDot853 = activeBlockDot,
        totalQueries = totalQueries.get(),
        cacheHits = cacheHits.get(),
        blockedCount = blockedCount.get(),
        fallbackCount = fallbackCount.get(),
        lastError = lastError
    )

    private fun applyIptables(blockDot: Boolean): Boolean {
        val res = RootBridge.exec(
            StructuredCommands.CMD_DOH_IPTABLES,
            arrayOf("apply", PORT.toString(), if (blockDot) "1" else "0"),
            8000
        )
        return res?.isSuccess == true
    }

    private fun handleTcpClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 5000
                val input = DataInputStream(s.getInputStream())
                val output = DataOutputStream(s.getOutputStream())
                val len = input.readUnsignedShort()
                if (len < 12 || len > 4096) return@runCatching
                val query = ByteArray(len)
                input.readFully(query)
                val resp = resolveQuery(query, len) ?: return@runCatching
                val frame = ByteArray(2 + resp.size)
                frame[0] = ((resp.size shr 8) and 0xFF).toByte()
                frame[1] = (resp.size and 0xFF).toByte()
                System.arraycopy(resp, 0, frame, 2, resp.size)
                output.write(frame)
                output.flush()
            }
        }
    }

    private fun resolveQuery(query: ByteArray, length: Int): ByteArray? {
        totalQueries.incrementAndGet()
        val q = DnsWireCodec.parseQuestion(query, length)
            ?: return forwardFailOpen(query, length)

        // Local portal bypass so galaxy.mobilewifi ALWAYS opens SCR01 web UI
        if (q.qname == "galaxy.mobilewifi") {
            return when (q.qtype) {
                DnsWireCodec.QTYPE_A -> DnsWireCodec.buildLocalIpv4Response(query, length, PORTAL_IPV4, 60)
                DnsWireCodec.QTYPE_AAAA -> DnsWireCodec.buildEmptyNoError(query, length)
                else -> DnsWireCodec.buildEmptyNoError(query, length)
            }
        }

        // Check in-memory LRU cache
        val nowMs = SystemClock.elapsedRealtime()
        val cached = synchronized(cacheLock) {
            val entry = cache[q.cacheKey]
            if (entry != null && entry.expiresAtMs > nowMs) {
                entry.wireBytes
            } else {
                if (entry != null) cache.remove(q.cacheKey)
                null
            }
        }
        if (cached != null) {
            cacheHits.incrementAndGet()
            if (DnsWireCodec.isBlockedAnswer(cached)) blockedCount.incrementAndGet()
            return DnsWireCodec.patchTxId(cached, q.txId)
        }

        // Primary: DoH POST (RFC 8484)
        val dohResp = queryDoh(activeUrl, query)
        val finalResp = if (dohResp != null) {
            lastError = null
            dohResp
        } else {
            fallbackCount.incrementAndGet()
            forwardFailOpen(query, length) ?: DnsWireCodec.buildServFail(query, length)
        }

        if (finalResp != null && finalResp.size >= 12) {
            if (DnsWireCodec.isBlockedAnswer(finalResp)) blockedCount.incrementAndGet()
            val ttlSec = DnsWireCodec.extractMinTtlSeconds(finalResp)
            val rcode = finalResp[3].toInt() and 0x0F
            // Cache NOERROR and NXDOMAIN; don't cache SERVFAIL
            if (rcode == 0 || rcode == 3) {
                val expiresAt = SystemClock.elapsedRealtime() + ttlSec * 1000L
                synchronized(cacheLock) {
                    cache[q.cacheKey] = CacheEntry(finalResp, expiresAt)
                }
            }
            return DnsWireCodec.patchTxId(finalResp, q.txId)
        }
        return null
    }

    private fun queryDoh(url: String, wireQuery: ByteArray): ByteArray? = runCatching {
        val body = wireQuery.toRequestBody(DNS_MSG_MEDIA_TYPE)
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-message")
            .post(body)
            .build()
        SharedHttpClients.dohClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                lastError = "DoH HTTP ${resp.code}"
                return@runCatching null
            }
            val bytes = resp.body?.bytes()
            if (bytes == null || bytes.size < 12) {
                lastError = "DoH empty body"
                return@runCatching null
            }
            bytes
        }
    }.onFailure {
        lastError = it.javaClass.simpleName + ": " + (it.message?.take(60) ?: "timeout")
        evictPoolThrottled(minGapMs = 5_000L)
    }.getOrNull()

    private fun forwardFailOpen(query: ByteArray, length: Int): ByteArray? {
        val winner = AtomicReference<ByteArray?>(null)
        val latch = CountDownLatch(1)
        val remaining = java.util.concurrent.atomic.AtomicInteger(FALLBACK_DNS_IPS.size)
        for (ip in FALLBACK_DNS_IPS) {
            scope.launch(workerDispatcher) {
                try {
                    val res = runCatching {
                        DatagramSocket().use { sock ->
                            sock.soTimeout = 1_800
                            val addr = InetAddress.getByName(ip)
                            sock.send(DatagramPacket(query, length, addr, 53))
                            val buf = ByteArray(2048)
                            val respPkt = DatagramPacket(buf, buf.size)
                            sock.receive(respPkt)
                            respPkt.data.copyOfRange(respPkt.offset, respPkt.offset + respPkt.length)
                        }
                    }.getOrNull()
                    if (res != null && res.size >= 12 && winner.compareAndSet(null, res)) {
                        latch.countDown()
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        latch.countDown()
                    }
                }
            }
        }
        runCatching { latch.await(2_000L, TimeUnit.MILLISECONDS) }
        return winner.get()
    }

    private data class CacheEntry(val wireBytes: ByteArray, val expiresAtMs: Long)

    companion object {
        const val PORT = 5353
        private const val MAX_CACHE_ENTRIES = 512
        private val PORTAL_IPV4 = byteArrayOf(192.toByte(), 168.toByte(), 1, 1)
        private val DNS_MSG_MEDIA_TYPE = "application/dns-message".toMediaType()
        private val FALLBACK_DNS_IPS = arrayOf("94.140.14.14", "1.1.1.1")
    }
}
