package com.scr01.nettool.ttl

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.delay
import java.io.File

object TtlEngine {
    const val CHAIN_NAME = "SCR01_TTL_POST"
    const val NFQ_QUEUE_NUM = 64
    const val NFQ_PIDFILE = "/data/local/tmp/scr01_ttl_nfq.pid"
    const val NFQ_LOGFILE = "/data/local/tmp/scr01_ttl_nfq.log"
    const val DEFAULT_TTL = 64
    const val NFQ_BINARY_NAME = "libttl_nfq.so"

    val CELLULAR_IFACES = listOf("rmnet+", "v4-rmnet+", "ccmni+", "seth_lte+")

    @Volatile
    private var cachedCaps: KernelCapabilities? = null

    fun parseTargets(procText: String): Set<String> =
        procText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun parseIpv4Sysctl(output: String): Int? {
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.contains("ip_default_ttl")) {
                val value = trimmed.substringAfter('=', "").trim().toIntOrNull()
                if (value != null && value in 1..255) return value
            }
            val direct = trimmed.toIntOrNull()
            if (direct != null && direct in 1..255) return direct
        }
        return null
    }

    fun parseIpv6Sysctl(output: String): String? {
        val values = linkedSetOf<Int>()
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            val v = if (trimmed.contains('=')) {
                trimmed.substringAfter('=').trim().toIntOrNull()
            } else {
                trimmed.toIntOrNull()
            }
            if (v != null && v in 1..255) {
                values.add(v)
            }
        }
        return when {
            values.isEmpty() -> null
            values.size == 1 -> values.first().toString()
            else -> values.joinToString("/")
        }
    }

    fun selectHotspotBackends(
        caps: KernelCapabilities,
        applyIpv6: Boolean,
        mode: TtlMode
    ): Pair<HotspotBackend, HotspotBackend> {
        if (mode == TtlMode.SYSCTL_ONLY) {
            return HotspotBackend.NONE to HotspotBackend.NONE
        }
        val v4 = when {
            caps.hasIptables && caps.hasXtTtl -> HotspotBackend.IPTABLES_NATIVE
            caps.hasIptables && caps.hasNfqueueV4 -> HotspotBackend.NFQUEUE_DAEMON
            else -> HotspotBackend.NONE
        }
        val v6 = if (!applyIpv6) {
            HotspotBackend.NONE
        } else {
            when {
                caps.hasIp6tables && caps.hasXtHl -> HotspotBackend.IPTABLES_NATIVE
                caps.hasIp6tables && caps.hasNfqueueV6 -> HotspotBackend.NFQUEUE_DAEMON
                else -> HotspotBackend.NONE
            }
        }
        return v4 to v6
    }

    fun buildMangleCleanupScript(): String = """
        iptables -w 2 -t mangle -D POSTROUTING -j $CHAIN_NAME 2>/dev/null || true
        while iptables -w 2 -t mangle -D POSTROUTING -j $CHAIN_NAME 2>/dev/null; do :; done
        iptables -w 2 -t mangle -F $CHAIN_NAME 2>/dev/null || true
        iptables -w 2 -t mangle -X $CHAIN_NAME 2>/dev/null || true
        ip6tables -w 2 -t mangle -D POSTROUTING -j $CHAIN_NAME 2>/dev/null || true
        while ip6tables -w 2 -t mangle -D POSTROUTING -j $CHAIN_NAME 2>/dev/null; do :; done
        ip6tables -w 2 -t mangle -F $CHAIN_NAME 2>/dev/null || true
        ip6tables -w 2 -t mangle -X $CHAIN_NAME 2>/dev/null || true
    """.trimIndent()

    fun buildKillNfqScript(): String = """
        kill_pid_clean() {
            KP="${'$'}1"
            [ -n "${'$'}KP" ] && [ -d "/proc/${'$'}KP" ] || return 0
            EXE=$(readlink "/proc/${'$'}KP/exe" 2>/dev/null || true)
            CMD=$(tr '\0' ' ' < "/proc/${'$'}KP/cmdline" 2>/dev/null || true)
            case "${'$'}EXE ${'$'}CMD" in
                *$NFQ_BINARY_NAME*)
                    kill -TERM "${'$'}KP" 2>/dev/null || true
                    for i in 1 2 3 4 5; do
                        [ -d "/proc/${'$'}KP" ] || return 0
                        sleep 0.05
                    done
                    kill -KILL "${'$'}KP" 2>/dev/null || true
                    ;;
            esac
        }
        if [ -f $NFQ_PIDFILE ]; then
            PID=$(cat $NFQ_PIDFILE 2>/dev/null)
            kill_pid_clean "${'$'}PID"
            rm -f $NFQ_PIDFILE 2>/dev/null || true
        fi
        if command -v pidof >/dev/null 2>&1; then
            for SP in $(pidof $NFQ_BINARY_NAME 2>/dev/null || true); do
                kill_pid_clean "${'$'}SP"
            done
        elif command -v pkill >/dev/null 2>&1; then
            pkill -TERM -x $NFQ_BINARY_NAME 2>/dev/null || true
            sleep 0.1
            pkill -KILL -x $NFQ_BINARY_NAME 2>/dev/null || true
        fi
    """.trimIndent()

    fun buildMangleApplyScript(
        ttl: Int,
        applyIpv6: Boolean,
        backendV4: HotspotBackend,
        backendV6: HotspotBackend,
        useTtlMatch: Boolean = false,
        useHlMatch: Boolean = false
    ): String {
        val sb = StringBuilder()
        if (backendV4 != HotspotBackend.NONE) {
            sb.appendLine("iptables -w 2 -t mangle -N $CHAIN_NAME 2>/dev/null || iptables -w 2 -t mangle -F $CHAIN_NAME")
            for (iface in CELLULAR_IFACES) {
                if (backendV4 == HotspotBackend.IPTABLES_NATIVE) {
                    sb.appendLine("iptables -w 2 -t mangle -A $CHAIN_NAME -o $iface -j TTL --ttl-set $ttl")
                } else {
                    val matchPart = if (useTtlMatch) "-m ttl ! --ttl-eq $ttl " else ""
                    sb.appendLine("iptables -w 2 -t mangle -A $CHAIN_NAME -o $iface ${matchPart}-j NFQUEUE --queue-num $NFQ_QUEUE_NUM --queue-bypass")
                }
            }
            sb.appendLine("iptables -w 2 -t mangle -I POSTROUTING 1 -j $CHAIN_NAME")
        }
        if (applyIpv6 && backendV6 != HotspotBackend.NONE) {
            sb.appendLine("ip6tables -w 2 -t mangle -N $CHAIN_NAME 2>/dev/null || ip6tables -w 2 -t mangle -F $CHAIN_NAME")
            for (iface in CELLULAR_IFACES) {
                if (backendV6 == HotspotBackend.IPTABLES_NATIVE) {
                    sb.appendLine("ip6tables -w 2 -t mangle -A $CHAIN_NAME -o $iface -j HL --hl-set $ttl")
                } else {
                    val matchPart = if (useHlMatch) "-m hl ! --hl-eq $ttl " else ""
                    sb.appendLine("ip6tables -w 2 -t mangle -A $CHAIN_NAME -o $iface ${matchPart}-j NFQUEUE --queue-num $NFQ_QUEUE_NUM --queue-bypass")
                }
            }
            sb.appendLine("ip6tables -w 2 -t mangle -I POSTROUTING 1 -j $CHAIN_NAME")
        }
        return sb.toString().trim()
    }

    fun detectBackendFromChain(chainDump: String): HotspotBackend = when {
        chainDump.contains("-j TTL") || chainDump.contains("-j HL") -> HotspotBackend.IPTABLES_NATIVE
        chainDump.contains("-j NFQUEUE") -> HotspotBackend.NFQUEUE_DAEMON
        else -> HotspotBackend.NONE
    }

    private fun parseCapabilities(sections: Map<String, String>): KernelCapabilities {
        val hasRoot = sections["UID"]?.trim() == "0"
        if (!hasRoot) return KernelCapabilities(hasRoot = false)

        val t4 = parseTargets(sections["T4"].orEmpty())
        val t6 = parseTargets(sections["T6"].orEmpty())
        val m4 = parseTargets(sections["M4"].orEmpty())
        val m6 = parseTargets(sections["M6"].orEmpty())

        return KernelCapabilities(
            hasRoot = true,
            hasSysctl = !sections["SYSCTL"].isNullOrBlank(),
            hasIptables = !sections["IPT"].isNullOrBlank(),
            hasIp6tables = !sections["IP6T"].isNullOrBlank(),
            hasXtTtl = t4.contains("TTL"),
            hasXtHl = t6.contains("HL"),
            hasNfqueueV4 = t4.contains("NFQUEUE"),
            hasNfqueueV6 = t6.contains("NFQUEUE"),
            hasTtlMatch = m4.contains("ttl"),
            hasHlMatch = m6.contains("hl")
        )
    }

    suspend fun probeCapabilities(): KernelCapabilities {
        cachedCaps?.let { return it }
        val script = """
            echo "::UID::"
            id -u
            echo "::SYSCTL::"
            command -v sysctl 2>/dev/null || true
            echo "::IPT::"
            command -v iptables 2>/dev/null || true
            echo "::IP6T::"
            command -v ip6tables 2>/dev/null || true
            echo "::T4::"
            cat /proc/net/ip_tables_targets 2>/dev/null || true
            echo "::T6::"
            cat /proc/net/ip6_tables_targets 2>/dev/null || true
            echo "::M4::"
            cat /proc/net/ip_tables_matches 2>/dev/null || true
            echo "::M6::"
            cat /proc/net/ip6_tables_matches 2>/dev/null || true
        """.trimIndent()
        val res = RootShell.exec(script, timeoutMs = 5_000L)
        if (!res.isSuccess) {
            return KernelCapabilities(hasRoot = false)
        }
        val caps = parseCapabilities(splitSections(res.stdout))
        if (caps.hasRoot) {
            cachedCaps = caps
        }
        return caps
    }

    suspend fun readStatus(context: Context? = null, lastError: String? = null): TtlStatus {
        val knownCaps = cachedCaps
        val includeCapsProbe = knownCaps == null
        val includeOffloadShell = context == null
        val script = buildString {
            appendLine("echo \"::UID::\"")
            appendLine("id -u")
            if (includeCapsProbe) {
                appendLine("echo \"::SYSCTL::\"")
                appendLine("command -v sysctl 2>/dev/null || true")
                appendLine("echo \"::IPT::\"")
                appendLine("command -v iptables 2>/dev/null || true")
                appendLine("echo \"::IP6T::\"")
                appendLine("command -v ip6tables 2>/dev/null || true")
                appendLine("echo \"::T4::\"")
                appendLine("cat /proc/net/ip_tables_targets 2>/dev/null || true")
                appendLine("echo \"::T6::\"")
                appendLine("cat /proc/net/ip6_tables_targets 2>/dev/null || true")
                appendLine("echo \"::M4::\"")
                appendLine("cat /proc/net/ip_tables_matches 2>/dev/null || true")
                appendLine("echo \"::M6::\"")
                appendLine("cat /proc/net/ip6_tables_matches 2>/dev/null || true")
            }
            appendLine("echo \"::IP4::\"")
            appendLine("cat /proc/sys/net/ipv4/ip_default_ttl 2>/dev/null || true")
            appendLine("echo \"::IP6::\"")
            appendLine("for f in /proc/sys/net/ipv6/conf/*/hop_limit; do")
            appendLine("    [ -r \"\$f\" ] && cat \"\$f\" 2>/dev/null || true")
            appendLine("done")
            appendLine("echo \"::CHAIN4::\"")
            appendLine("iptables -w 2 -t mangle -S $CHAIN_NAME 2>/dev/null || true")
            appendLine("echo \"::CHAIN6::\"")
            appendLine("ip6tables -w 2 -t mangle -S $CHAIN_NAME 2>/dev/null || true")
            appendLine("echo \"::NFQ::\"")
            appendLine("if [ -f $NFQ_PIDFILE ]; then")
            appendLine("    PID=\$(cat $NFQ_PIDFILE 2>/dev/null)")
            appendLine("    if [ -n \"\$PID\" ] && [ -d \"/proc/\$PID\" ]; then")
            appendLine("        readlink \"/proc/\$PID/exe\" 2>/dev/null || tr '\\0' ' ' < \"/proc/\$PID/cmdline\" 2>/dev/null || true")
            appendLine("    fi")
            appendLine("fi")
            if (includeOffloadShell) {
                appendLine("echo \"::OFFLOAD::\"")
                appendLine("settings get global tether_offload_disabled 2>/dev/null || true")
            }
        }

        val res = RootShell.exec(script, timeoutMs = 6_000L)
        if (!res.isSuccess) {
            return TtlStatus(
                rootAvailable = false,
                capabilities = KernelCapabilities(hasRoot = false),
                lastError = lastError
            )
        }
        val sections = splitSections(res.stdout)
        val hasRootNow = sections["UID"]?.trim() == "0"
        if (!hasRootNow) {
            return TtlStatus(
                rootAvailable = false,
                capabilities = KernelCapabilities(hasRoot = false),
                lastError = lastError
            )
        }
        val caps = if (knownCaps != null) {
            knownCaps
        } else {
            parseCapabilities(sections).also {
                if (it.hasRoot) cachedCaps = it
            }
        }
        val ipv4 = parseIpv4Sysctl(sections["IP4"].orEmpty())
        val ipv6 = parseIpv6Sysctl(sections["IP6"].orEmpty())
        val backendV4 = detectBackendFromChain(sections["CHAIN4"].orEmpty())
        val backendV6 = detectBackendFromChain(sections["CHAIN6"].orEmpty())
        val nfqRunning = sections["NFQ"].orEmpty().contains(NFQ_BINARY_NAME)
        val offloadDisabled = if (context != null) {
            runCatching {
                Settings.Global.getInt(context.contentResolver, "tether_offload_disabled", 0) == 1
            }.getOrDefault(false)
        } else {
            sections["OFFLOAD"].orEmpty().trim() == "1"
        }

        return TtlStatus(
            rootAvailable = true,
            capabilities = caps,
            activeIpv4Sysctl = ipv4,
            activeIpv6Sysctl = ipv6,
            hotspotBackendV4 = backendV4,
            hotspotBackendV6 = backendV6,
            nfqRunning = nfqRunning,
            tetherOffloadDisabled = offloadDisabled,
            lastError = lastError
        )
    }

    suspend fun apply(context: Context, config: TtlConfig): TtlResult {
        if (!config.enabled) {
            return disable(context)
        }
        val ttl = config.ttlValue
        if (ttl !in 1..255) {
            return TtlResult.Failure("TTL must be between 1 and 255")
        }

        val caps = probeCapabilities()
        if (!caps.hasRoot) {
            return TtlResult.Failure("Root access is not available", readStatus(context = context, lastError = "No root"))
        }

        val prefs = TtlPreferences(context)
        val (backendV4, backendV6) = selectHotspotBackends(caps, config.applyIpv6, config.mode)

        var errorMsg: String? = null
        val applySysctl = config.mode == TtlMode.AUTO || config.mode == TtlMode.SYSCTL_ONLY
        val applyHotspot = config.mode == TtlMode.AUTO || config.mode == TtlMode.HOTSPOT_ONLY

        if (applyHotspot && config.disableTetherOffload) {
            val orig = runCatching {
                Settings.Global.getString(context.contentResolver, "tether_offload_disabled") ?: ""
            }.getOrElse {
                val origRes = RootShell.exec("settings get global tether_offload_disabled", timeoutMs = 4_000L)
                if (origRes.isSuccess) origRes.stdout else ""
            }
            prefs.saveOrigTetherOffloadIfUnset(orig)
        }

        val prepScript = buildString {
            appendLine(buildMangleCleanupScript())
            appendLine(buildKillNfqScript())
            if (applySysctl) {
                appendLine("echo $ttl > /proc/sys/net/ipv4/ip_default_ttl")
                if (config.applyIpv6) {
                    appendLine("for f in /proc/sys/net/ipv6/conf/*/hop_limit; do")
                    appendLine("    [ -w \"\$f\" ] && echo $ttl > \"\$f\" 2>/dev/null || true")
                    appendLine("done")
                }
            }
            if (applyHotspot && config.disableTetherOffload) {
                appendLine("settings put global tether_offload_disabled 1")
            }
        }
        val prepRes = RootShell.exec(prepScript, timeoutMs = 8_000L)
        if (!prepRes.isSuccess) {
            errorMsg = prepRes.stderr.ifBlank { "TTL prep failed (${prepRes.exitCode})" }
        }

        if (applyHotspot) {

            val needNfq = backendV4 == HotspotBackend.NFQUEUE_DAEMON || backendV6 == HotspotBackend.NFQUEUE_DAEMON
            var nfqStarted = !needNfq
            if (needNfq) {
                val binaryPath = File(context.applicationInfo.nativeLibraryDir, NFQ_BINARY_NAME).absolutePath
                val ipv6Flag = if (config.applyIpv6 && backendV6 == HotspotBackend.NFQUEUE_DAEMON) 1 else 0
                val launchScript = """
                    if [ ! -x "$binaryPath" ]; then
                        echo "BINARY_MISSING:$binaryPath" >&2
                        exit 127
                    fi
                    rm -f $NFQ_LOGFILE $NFQ_PIDFILE 2>/dev/null || true
                    "$binaryPath" --daemon --queue $NFQ_QUEUE_NUM --ttl $ttl --ipv6 $ipv6Flag --pidfile $NFQ_PIDFILE --logfile $NFQ_LOGFILE
                    RC=$?
                    if [ "${'$'}RC" -ne 0 ]; then
                        exit "${'$'}RC"
                    fi
                    if [ -f $NFQ_PIDFILE ]; then
                        PID=$(cat $NFQ_PIDFILE 2>/dev/null)
                        if [ -n "${'$'}PID" ] && [ -d "/proc/${'$'}PID" ]; then
                            echo "NFQ_OK:${'$'}PID"
                            exit 0
                        fi
                    fi
                    cat $NFQ_LOGFILE 2>/dev/null >&2 || true
                    exit 1
                """.trimIndent()
                val nfqRes = RootShell.exec(launchScript, timeoutMs = 6_000L)
                if (nfqRes.isSuccess && nfqRes.stdout.contains("NFQ_OK:")) {
                    nfqStarted = true
                } else {
                    delay(200)
                    val check = RootShell.exec(
                        "if [ -f $NFQ_PIDFILE ]; then PID=$(cat $NFQ_PIDFILE); [ -d \"/proc/${'$'}PID\" ] && echo OK; fi",
                        timeoutMs = 3_000L
                    )
                    nfqStarted = check.stdout.contains("OK")
                    if (!nfqStarted) {
                        errorMsg = nfqRes.stderr.ifBlank { "NFQUEUE daemon failed to start" }
                    }
                }
            }

            if (nfqStarted && (backendV4 != HotspotBackend.NONE || backendV6 != HotspotBackend.NONE)) {
                val mangleScript = buildMangleApplyScript(
                    ttl = ttl,
                    applyIpv6 = config.applyIpv6,
                    backendV4 = backendV4,
                    backendV6 = backendV6,
                    useTtlMatch = caps.hasTtlMatch,
                    useHlMatch = caps.hasHlMatch
                )
                if (mangleScript.isNotEmpty()) {
                    val mangleRes = RootShell.exec(mangleScript, timeoutMs = 6_000L)
                    if (!mangleRes.isSuccess) {
                        errorMsg = mangleRes.stderr.ifBlank { "iptables mangle failed (${mangleRes.exitCode})" }
                    }
                }
            } else if (backendV4 == HotspotBackend.NONE && backendV6 == HotspotBackend.NONE && errorMsg == null) {
                errorMsg = "Kernel lacks both xt_TTL/xt_HL and NFQUEUE"
            }
        }

        val status = readStatus(context = context, lastError = errorMsg)
        return if (errorMsg == null) {
            TtlResult.Success(status)
        } else {
            TtlResult.Failure(errorMsg, status)
        }
    }

    suspend fun disable(context: Context): TtlResult {
        val prefs = TtlPreferences(context)
        val savedOffload = prefs.getSavedOrigTetherOffload()
        val restoreOffloadCmd = when (savedOffload) {
            null -> ""
            TtlPreferences.SENTINEL_NULL -> "settings delete global tether_offload_disabled 2>/dev/null || true"
            else -> "settings put global tether_offload_disabled ${savedOffload.replace(Regex("[^0-9a-zA-Z_-]"), "")} 2>/dev/null || true"
        }

        val script = """
            ${buildMangleCleanupScript()}
            ${buildKillNfqScript()}
            rm -f $NFQ_LOGFILE $NFQ_PIDFILE 2>/dev/null || true
            echo $DEFAULT_TTL > /proc/sys/net/ipv4/ip_default_ttl 2>/dev/null || true
            for f in /proc/sys/net/ipv6/conf/*/hop_limit; do
                [ -w "${'$'}f" ] && echo $DEFAULT_TTL > "${'$'}f" 2>/dev/null || true
            done
            $restoreOffloadCmd
        """.trimIndent()

        val res = RootShell.exec(script, timeoutMs = 8_000L)
        if (savedOffload != null) {
            prefs.clearSavedOrigTetherOffload()
        }
        val status = readStatus(context = context, lastError = if (res.isSuccess) null else res.stderr.ifBlank { "Disable failed" })
        return if (res.isSuccess) {
            TtlResult.Success(status)
        } else {
            TtlResult.Failure(res.stderr.ifBlank { "Failed to restore default TTL" }, status)
        }
    }

    private fun splitSections(output: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var currentKey: String? = null
        val sb = StringBuilder()
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("::") && trimmed.endsWith("::") && trimmed.length > 4) {
                if (currentKey != null) {
                    map[currentKey!!] = sb.toString().trim()
                }
                currentKey = trimmed.substring(2, trimmed.length - 2)
                sb.setLength(0)
            } else if (currentKey != null) {
                sb.appendLine(line)
            }
        }
        if (currentKey != null) {
            map[currentKey!!] = sb.toString().trim()
        }
        return map
    }
}
