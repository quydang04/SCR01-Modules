package com.scr01.utilities.tweaks

import android.os.SystemClock
import com.scr01.utilities.net.DohBootstrapDns
import com.scr01.utilities.net.SharedHttpClients
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
 * - Zero disk writes (in-memory LRU cache, 1024 entries + 10m serve-stale grace window)
 * - Deadlock-free: dedicated fallbackDispatcher & non-blocking CompletableDeferred
 * - Singleflight in-flight deduplication to absorb bursts cleanly
 * - Upstream circuit breaker (3 failures -> 15s instant UDP fail-open)
 * - Resilient receive loops that survive transient socket errors
 * - Handles galaxy.mobilewifi -> 192.168.1.1 locally
 * - Binds sockets BEFORE applying iptables; clears iptables BEFORE closing sockets
 */
class DohProxyServer {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val workerDispatcher = Dispatchers.IO.limitedParallelism(48)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val fallbackDispatcher = Dispatchers.IO.limitedParallelism(16)

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()

    @Volatile private var running = false
    @Volatile private var rulesApplied = false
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
    private val consecutiveDohFailures = AtomicInteger(0)
    private val dohCircuitOpenUntilMs = AtomicLong(0L)

    fun onNetworkChanged() {
        consecutiveDohFailures.set(0)
        dohCircuitOpenUntilMs.set(0L)
        DohBootstrapDns.clearBootstrapCache()
        evictPoolThrottled(minGapMs = 500L)
    }

    private fun evictPoolThrottled(minGapMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val prev = lastEvictMs.get()
        if (now - prev >= minGapMs && lastEvictMs.compareAndSet(prev, now)) {
            SharedHttpClients.evictDohConnections()
        }
    }

    fun isHealthy(): Boolean = running && udpSocket?.isClosed == false && udpJob?.isActive == true

    fun ensureIptablesApplied(): Boolean {
        if (!isHealthy()) return false
        val ok = applyIptables(activeBlockDot)
        if (!ok) {
            lastError = "iptables verify/reapply failed"
        }
        return ok
    }

    fun startOrUpdate(config: DohConfig): Boolean {
        val targetUrl = config.resolveUrl()
        val targetDot = config.blockDot853

        // Fast path: already bound & receive loop healthy, only URL or DoT flag changed
        if (isHealthy()) {
            val needIptables = activeBlockDot != targetDot
            val urlChanged = activeUrl != targetUrl
            activeUrl = targetUrl
            activeBlockDot = targetDot
            lastError = null
            if (urlChanged) {
                consecutiveDohFailures.set(0)
                dohCircuitOpenUntilMs.set(0L)
                synchronized(cacheLock) { cache.clear() }
                inFlight.clear()
            }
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
        consecutiveDohFailures.set(0)
        dohCircuitOpenUntilMs.set(0L)

        // 1. Bind sockets FIRST before redirecting traffic
        val boundUdp = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                runCatching { receiveBufferSize = SOCKET_BUF_BYTES }
                runCatching { sendBufferSize = SOCKET_BUF_BYTES }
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

        // 2. Apply iptables redirect + ip rule pref 5104 ONLY after sockets are bound
        if (!applyIptables(targetDot)) {
            lastError = "iptables apply failed (check Root)"
            stopAndClearRules()
            return false
        }

        // 3. Start resilient receive loops
        udpJob = scope.launch {
            val buf = ByteArray(2048)
            while (isActive && running && !boundUdp.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                val err = runCatching { boundUdp.receive(pkt) }.exceptionOrNull()
                if (err != null) {
                    if (!running || boundUdp.isClosed) break
                    lastError = "UDP recv: ${err.javaClass.simpleName}"
                    delay(50L)
                    continue
                }
                val reqBytes = pkt.data.copyOfRange(pkt.offset, pkt.offset + pkt.length)
                val clientAddr = pkt.address
                val clientPort = pkt.port
                scope.launch(workerDispatcher) {
                    val resp = resolveQuery(reqBytes, reqBytes.size)
                    if (resp != null && running && !boundUdp.isClosed) {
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
                    val result = runCatching { boundTcp.accept() }
                    val err = result.exceptionOrNull()
                    if (err != null) {
                        if (!running || boundTcp.isClosed) break
                        delay(50L)
                        continue
                    }
                    val client = result.getOrNull() ?: continue
                    scope.launch(workerDispatcher) { handleTcpClient(client) }
                }
            }
        }
        return true
    }

    fun stopAndClearRules(clearOnlyIfApplied: Boolean = false) {
        // 1. Clear iptables & pref 5104 FIRST so clients are never sent to a closed socket.
        // When clearOnlyIfApplied is true and DoH was never active in this session or via marker,
        // skip shelling out to ip/iptables to avoid boot-time rtnl_lock contention.
        if (RootBridge.isConnected()) {
            val shouldClear = if (!clearOnlyIfApplied || rulesApplied) {
                true
            } else {
                runCatching { RootBridge.api?.statEntry(StructuredCommands.DOH_ACTIVE_MARK) != null }
                    .getOrDefault(true)
            }
            if (shouldClear) {
                RootBridge.exec(StructuredCommands.CMD_DOH_IPTABLES, arrayOf("clear"), 6000)
            }
            rulesApplied = false
        }
        // 2. Close sockets & cancel loops
        stopSocketsOnly()
    }

    /** Closes local sockets and clears in-memory state with zero root/shell calls (used on device shutdown). */
    fun stopSocketsOnly() {
        running = false
        rulesApplied = false
        udpJob?.cancel(); udpJob = null
        tcpJob?.cancel(); tcpJob = null
        runCatching { udpSocket?.close() }; udpSocket = null
        runCatching { tcpServer?.close() }; tcpServer = null
        inFlight.values.forEach { it.complete(null) }
        inFlight.clear()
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
        val ok = res?.isSuccess == true
        if (ok) rulesApplied = true
        return ok
    }

    private suspend fun handleTcpClient(socket: Socket) {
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

    private suspend fun resolveQuery(query: ByteArray, length: Int): ByteArray? {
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

        // Check in-memory LRU cache (remember stale entry for emergency grace fallback)
        val nowMs = SystemClock.elapsedRealtime()
        var staleFallback: ByteArray? = null
        val freshCached = synchronized(cacheLock) {
            val entry = cache[q.cacheKey]
            when {
                entry != null && entry.expiresAtMs > nowMs -> entry.wireBytes
                entry != null && entry.staleUntilMs > nowMs -> {
                    staleFallback = entry.wireBytes
                    null
                }
                entry != null -> {
                    cache.remove(q.cacheKey)
                    null
                }
                else -> null
            }
        }
        if (freshCached != null) {
            cacheHits.incrementAndGet()
            if (DnsWireCodec.isBlockedAnswer(freshCached)) blockedCount.incrementAndGet()
            return DnsWireCodec.patchTxId(freshCached, q.txId)
        }

        // Singleflight deduplication: coalesce concurrent identical queries
        val newDeferred = CompletableDeferred<ByteArray?>()
        val existing = inFlight.putIfAbsent(q.cacheKey, newDeferred)
        if (existing != null) {
            val coalesced = withTimeoutOrNull(6_500L) { existing.await() } ?: staleFallback
            if (coalesced != null && coalesced.size >= 12) {
                cacheHits.incrementAndGet()
                if (DnsWireCodec.isBlockedAnswer(coalesced)) blockedCount.incrementAndGet()
                return DnsWireCodec.patchTxId(coalesced, q.txId)
            }
            return DnsWireCodec.buildServFail(query, length)
        }

        var resolved: ByteArray?
        try {
            val circuitOpen = SystemClock.elapsedRealtime() < dohCircuitOpenUntilMs.get()
            val dohResp = if (circuitOpen) {
                null
            } else {
                queryDoh(activeUrl, query)
            }

            if (dohResp != null) {
                consecutiveDohFailures.set(0)
                dohCircuitOpenUntilMs.set(0L)
                lastError = null
                resolved = dohResp
            } else {
                if (!circuitOpen) {
                    val fails = consecutiveDohFailures.incrementAndGet()
                    if (fails >= CIRCUIT_FAIL_THRESHOLD) {
                        dohCircuitOpenUntilMs.set(SystemClock.elapsedRealtime() + CIRCUIT_OPEN_MS)
                        evictPoolThrottled(minGapMs = 3_000L)
                    }
                }
                fallbackCount.incrementAndGet()
                resolved = forwardFailOpen(query, length)
                    ?: staleFallback
                    ?: DnsWireCodec.buildServFail(query, length)
            }

            val toCache = resolved
            if (toCache != null && toCache.size >= 12) {
                val rcode = toCache[3].toInt() and 0x0F
                // Cache NOERROR and NXDOMAIN; don't overwrite cache with SERVFAIL
                if (rcode == 0 || rcode == 3) {
                    val ttlSec = DnsWireCodec.extractMinTtlSeconds(toCache)
                    val expiresAt = SystemClock.elapsedRealtime() + ttlSec * 1000L
                    val staleUntil = expiresAt + STALE_GRACE_MS
                    synchronized(cacheLock) {
                        cache[q.cacheKey] = CacheEntry(toCache, expiresAt, staleUntil)
                    }
                }
            }
            newDeferred.complete(resolved)
        } catch (t: Throwable) {
            newDeferred.complete(staleFallback)
            resolved = staleFallback ?: DnsWireCodec.buildServFail(query, length)
        } finally {
            inFlight.remove(q.cacheKey, newDeferred)
        }

        if (resolved != null && resolved.size >= 12) {
            if (DnsWireCodec.isBlockedAnswer(resolved)) blockedCount.incrementAndGet()
            return DnsWireCodec.patchTxId(resolved, q.txId)
        }
        return DnsWireCodec.buildServFail(query, length)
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

    private suspend fun forwardFailOpen(query: ByteArray, length: Int): ByteArray? {
        val winner = CompletableDeferred<ByteArray?>()
        val remaining = AtomicInteger(FALLBACK_DNS_IPS.size)
        val jobs = FALLBACK_DNS_IPS.map { ip ->
            scope.launch(fallbackDispatcher) {
                try {
                    val res = runCatching {
                        DatagramSocket().use { sock ->
                            sock.soTimeout = FALLBACK_UDP_TIMEOUT_MS
                            val addr = InetAddress.getByName(ip)
                            sock.send(DatagramPacket(query, length, addr, 53))
                            val buf = ByteArray(2048)
                            val respPkt = DatagramPacket(buf, buf.size)
                            sock.receive(respPkt)
                            respPkt.data.copyOfRange(respPkt.offset, respPkt.offset + respPkt.length)
                        }
                    }.getOrNull()
                    if (res != null && res.size >= 12) {
                        winner.complete(res)
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        winner.complete(null)
                    }
                }
            }
        }
        val ans = withTimeoutOrNull(FALLBACK_TOTAL_TIMEOUT_MS) { winner.await() }
        if (ans != null) {
            jobs.forEach { it.cancel() }
        }
        return ans
    }

    private data class CacheEntry(
        val wireBytes: ByteArray,
        val expiresAtMs: Long,
        val staleUntilMs: Long
    )

    companion object {
        const val PORT = 5353
        private const val MAX_CACHE_ENTRIES = 1024
        private const val STALE_GRACE_MS = 30 * 60_000L
        private const val SOCKET_BUF_BYTES = 262_144
        private const val CIRCUIT_FAIL_THRESHOLD = 3
        private const val CIRCUIT_OPEN_MS = 15_000L
        private const val FALLBACK_UDP_TIMEOUT_MS = 2_000
        private const val FALLBACK_TOTAL_TIMEOUT_MS = 2_400L
        private val PORTAL_IPV4 = byteArrayOf(192.toByte(), 168.toByte(), 1, 1)
        private val DNS_MSG_MEDIA_TYPE = "application/dns-message".toMediaType()
        private val FALLBACK_DNS_IPS = arrayOf("94.140.14.14", "1.1.1.1", "8.8.8.8")
    }
}
