package com.scr01.nettool.ttl

enum class TtlMode {
    AUTO,
    SYSCTL_ONLY,
    HOTSPOT_ONLY
}

enum class HotspotBackend {
    NONE,
    IPTABLES_NATIVE,
    NFQUEUE_DAEMON
}

data class KernelCapabilities(
    val hasRoot: Boolean = false,
    val hasSysctl: Boolean = false,
    val hasIptables: Boolean = false,
    val hasIp6tables: Boolean = false,
    val hasXtTtl: Boolean = false,
    val hasXtHl: Boolean = false,
    val hasNfqueueV4: Boolean = false,
    val hasNfqueueV6: Boolean = false,
    val hasTtlMatch: Boolean = false,
    val hasHlMatch: Boolean = false
)

data class TtlConfig(
    val enabled: Boolean = false,
    val ttlValue: Int = 64,
    val applyIpv6: Boolean = true,
    val mode: TtlMode = TtlMode.AUTO,
    val applyOnBoot: Boolean = true,
    val keepAlive: Boolean = true,
    val disableTetherOffload: Boolean = true
)

data class TtlStatus(
    val rootAvailable: Boolean = false,
    val capabilities: KernelCapabilities = KernelCapabilities(),
    val activeIpv4Sysctl: Int? = null,
    val activeIpv6Sysctl: String? = null,
    val hotspotBackendV4: HotspotBackend = HotspotBackend.NONE,
    val hotspotBackendV6: HotspotBackend = HotspotBackend.NONE,
    val nfqRunning: Boolean = false,
    val tetherOffloadDisabled: Boolean = false,
    val lastError: String? = null
)

sealed class TtlResult {
    data class Success(val status: TtlStatus) : TtlResult()
    data class Failure(val message: String, val status: TtlStatus? = null) : TtlResult()
}
