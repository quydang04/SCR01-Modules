package com.scr01.nettool

import com.scr01.nettool.ttl.HotspotBackend
import com.scr01.nettool.ttl.KernelCapabilities
import com.scr01.nettool.ttl.TtlEngine
import com.scr01.nettool.ttl.TtlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtlEngineTest {

    @Test
    fun parseTargets_extractsCleanSet() {
        val raw = "IDLETIMER\nMARK\nNFQUEUE\nNFQUEUE\nTCPMSS\n"
        val parsed = TtlEngine.parseTargets(raw)
        assertEquals(setOf("IDLETIMER", "MARK", "NFQUEUE", "TCPMSS"), parsed)
        assertFalse(parsed.contains("TTL"))
        assertTrue(parsed.contains("NFQUEUE"))
    }

    @Test
    fun parseIpv4Sysctl_supportsRawAndKeyValue() {
        assertEquals(65, TtlEngine.parseIpv4Sysctl("65\n"))
        assertEquals(64, TtlEngine.parseIpv4Sysctl("net.ipv4.ip_default_ttl = 64"))
        assertNull(TtlEngine.parseIpv4Sysctl("0"))
        assertNull(TtlEngine.parseIpv4Sysctl(""))
    }

    @Test
    fun parseIpv6Sysctl_collapsesIdenticalValues() {
        assertEquals("65", TtlEngine.parseIpv6Sysctl("65\n65\n65\n"))
        assertEquals("64/65", TtlEngine.parseIpv6Sysctl("64\n65\n64\n"))
        assertNull(TtlEngine.parseIpv6Sysctl(""))
    }

    @Test
    fun selectHotspotBackends_prefersNativeOverNfqueue() {
        val caps = KernelCapabilities(
            hasRoot = true,
            hasSysctl = true,
            hasIptables = true,
            hasIp6tables = true,
            hasXtTtl = true,
            hasXtHl = true,
            hasNfqueueV4 = true,
            hasNfqueueV6 = true
        )
        val (v4, v6) = TtlEngine.selectHotspotBackends(caps, applyIpv6 = true, mode = TtlMode.AUTO)
        assertEquals(HotspotBackend.IPTABLES_NATIVE, v4)
        assertEquals(HotspotBackend.IPTABLES_NATIVE, v6)
    }

    @Test
    fun selectHotspotBackends_fallsBackToNfqueueOnScr01Kernel() {
        val scr01Caps = KernelCapabilities(
            hasRoot = true,
            hasSysctl = true,
            hasIptables = true,
            hasIp6tables = true,
            hasXtTtl = false,
            hasXtHl = false,
            hasNfqueueV4 = true,
            hasNfqueueV6 = true
        )
        val (v4, v6) = TtlEngine.selectHotspotBackends(scr01Caps, applyIpv6 = true, mode = TtlMode.AUTO)
        assertEquals(HotspotBackend.NFQUEUE_DAEMON, v4)
        assertEquals(HotspotBackend.NFQUEUE_DAEMON, v6)

        val (v4NoV6, v6Off) = TtlEngine.selectHotspotBackends(scr01Caps, applyIpv6 = false, mode = TtlMode.HOTSPOT_ONLY)
        assertEquals(HotspotBackend.NFQUEUE_DAEMON, v4NoV6)
        assertEquals(HotspotBackend.NONE, v6Off)

        val (v4Sys, v6Sys) = TtlEngine.selectHotspotBackends(scr01Caps, applyIpv6 = true, mode = TtlMode.SYSCTL_ONLY)
        assertEquals(HotspotBackend.NONE, v4Sys)
        assertEquals(HotspotBackend.NONE, v6Sys)
    }

    @Test
    fun buildMangleApplyScript_includesQueueBypassAndDedicatedChain() {
        val script = TtlEngine.buildMangleApplyScript(
            ttl = 65,
            applyIpv6 = true,
            backendV4 = HotspotBackend.NFQUEUE_DAEMON,
            backendV6 = HotspotBackend.NFQUEUE_DAEMON
        )
        assertTrue(script.contains(TtlEngine.CHAIN_NAME))
        assertTrue(script.contains("-o rmnet+ -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertTrue(script.contains("-o v4-rmnet+ -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertTrue(script.contains("ip6tables -w 2 -t mangle -A ${TtlEngine.CHAIN_NAME} -o rmnet+ -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertFalse(script.contains("-m ttl"))
        assertFalse(script.contains("-m hl"))
        assertTrue(script.contains("-I POSTROUTING 1 -j ${TtlEngine.CHAIN_NAME}"))
    }

    @Test
    fun buildMangleApplyScript_usesTtlAndHlMatchWhenAvailable() {
        val script = TtlEngine.buildMangleApplyScript(
            ttl = 64,
            applyIpv6 = true,
            backendV4 = HotspotBackend.NFQUEUE_DAEMON,
            backendV6 = HotspotBackend.NFQUEUE_DAEMON,
            useTtlMatch = true,
            useHlMatch = true
        )
        assertTrue(script.contains("iptables -w 2 -t mangle -A ${TtlEngine.CHAIN_NAME} -o rmnet+ -m ttl ! --ttl-eq 64 -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertTrue(script.contains("iptables -w 2 -t mangle -A ${TtlEngine.CHAIN_NAME} -o v4-rmnet+ -m ttl ! --ttl-eq 64 -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertTrue(script.contains("ip6tables -w 2 -t mangle -A ${TtlEngine.CHAIN_NAME} -o rmnet+ -m hl ! --hl-eq 64 -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertTrue(script.contains("ip6tables -w 2 -t mangle -A ${TtlEngine.CHAIN_NAME} -o v4-rmnet+ -m hl ! --hl-eq 64 -j NFQUEUE --queue-num 64 --queue-bypass"))
    }

    @Test
    fun detectBackendFromChain_identifiesCorrectBackend() {
        assertEquals(HotspotBackend.IPTABLES_NATIVE, TtlEngine.detectBackendFromChain("-A SCR01_TTL_POST -o rmnet+ -j TTL --ttl-set 65"))
        assertEquals(HotspotBackend.NFQUEUE_DAEMON, TtlEngine.detectBackendFromChain("-A SCR01_TTL_POST -o rmnet+ -j NFQUEUE --queue-num 64 --queue-bypass"))
        assertEquals(HotspotBackend.NONE, TtlEngine.detectBackendFromChain(""))
    }
}
