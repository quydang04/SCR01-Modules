package com.scr01.utilities.tweaks

import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands

data class TtlRuntimeStatus(
    val sysctl: String,
    val active: Boolean,
    val isNfqueue: Boolean,
    val isNative: Boolean,
    val nfqPid: String,
    val shortLabel: String,
    val detailLabel: String
)

object TtlStatusReader {
    private const val NFQ_PID_FILE = "/data/local/tmp/scr01_ttl_nfq.pid"
    private val DIGITS_ONLY = Regex("^[0-9]{1,7}$")

    fun read(): TtlRuntimeStatus {
        val sysctl = RootBridge.readSysNode("/proc/sys/net/ipv4/ip_default_ttl").ifBlank { "--" }
        val chain4 = RootBridge.exec(StructuredCommands.CMD_IPTABLES_TTL_SHOW, timeoutMs = 3000)?.stdout.orEmpty()

        val pidFromPidof = RootBridge.exec(StructuredCommands.CMD_FIND_PID, arrayOf("libttl_nfq.so"), 2500)
            ?.stdout?.trim()?.substringBefore(' ')?.takeIf { DIGITS_ONLY.matches(it) }.orEmpty()

        val nfqPid = if (pidFromPidof.isNotEmpty()) {
            pidFromPidof
        } else {
            val filePid = RootBridge.readSysNode(NFQ_PID_FILE).trim()
            if (DIGITS_ONLY.matches(filePid)) {
                val cmdline = RootBridge.readSysNode("/proc/$filePid/cmdline")
                if (cmdline.contains("ttl_nfq")) filePid else ""
            } else {
                ""
            }
        }

        val isNfqueue = chain4.contains("NFQUEUE") && nfqPid.isNotBlank()
        val isNative = chain4.contains("-j TTL")
        val active = isNfqueue || isNative

        val shortLabel = when {
            isNfqueue -> "ON (NFQUEUE PID $nfqPid)"
            isNative -> "ON (iptables native)"
            else -> "OFF (sysctl $sysctl)"
        }
        val detailLabel = when {
            isNfqueue -> "ON · sysctl=$sysctl · NFQUEUE PID $nfqPid"
            isNative -> "ON · sysctl=$sysctl · iptables native"
            else -> "OFF · sysctl=$sysctl"
        }
        return TtlRuntimeStatus(
            sysctl = sysctl,
            active = active,
            isNfqueue = isNfqueue,
            isNative = isNative,
            nfqPid = nfqPid,
            shortLabel = shortLabel,
            detailLabel = detailLabel
        )
    }
}
