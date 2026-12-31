package com.scr01.utilities

import com.scr01.utilities.net.DohBootstrapDns
import com.scr01.utilities.tweaks.DnsWireCodec
import com.scr01.utilities.tweaks.DohConfig
import com.scr01.utilities.tweaks.DohPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class DohProxyTest {

    private fun buildQuery(txId: Int, domain: String, qtype: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((txId shr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(0x01); out.write(0x00) // RD=1
        out.write(0x00); out.write(0x01) // QDCOUNT=1
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        domain.split('.').forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0x00)
        out.write((qtype shr 8) and 0xFF); out.write(qtype and 0xFF)
        out.write(0x00); out.write(0x01) // IN
        return out.toByteArray()
    }

    @Test
    fun parseQuestionExtractsDomainAndType() {
        val qBytes = buildQuery(0x1234, "Galaxy.MobileWifi", 1)
        val q = DnsWireCodec.parseQuestion(qBytes)
        assertNotNull(q)
        assertEquals(0x1234, q!!.txId)
        assertEquals("galaxy.mobilewifi", q.qname)
        assertEquals(1, q.qtype)
        assertEquals("galaxy.mobilewifi|1|1", q.cacheKey)
    }

    @Test
    fun parseQuestionRejectsTruncatedPacket() {
        assertNull(DnsWireCodec.parseQuestion(ByteArray(5)))
    }

    @Test
    fun buildLocalIpv4ResponseAndDetectBlocked() {
        val q = buildQuery(0xABCD, "galaxy.mobilewifi", DnsWireCodec.QTYPE_A)
        val resp = DnsWireCodec.buildLocalIpv4Response(q, q.size, byteArrayOf(192.toByte(), 168.toByte(), 1, 1), 120)
        assertNotNull(resp)
        assertEquals(0xAB.toByte(), resp!![0])
        assertEquals(0xCD.toByte(), resp[1])
        assertEquals(120, DnsWireCodec.extractMinTtlSeconds(resp))
        assertFalse(DnsWireCodec.isBlockedAnswer(resp))

        val patched = DnsWireCodec.patchTxId(resp, 0x0042)
        assertEquals(0x00.toByte(), patched[0])
        assertEquals(0x42.toByte(), patched[1])

        val blocked = DnsWireCodec.buildLocalIpv4Response(q, q.size, byteArrayOf(0, 0, 0, 0), 60)!!
        assertTrue(DnsWireCodec.isBlockedAnswer(blocked))
    }

    @Test
    fun dohConfigResolvesPresetsAndValidatesUrls() {
        val adguard = DohConfig(preset = DohPreset.ADGUARD)
        assertEquals("https://dns.adguard-dns.com/dns-query", adguard.resolveUrl())

        val next = DohConfig(preset = DohPreset.NEXTDNS, nextDnsId = "54ffe5")
        assertEquals("https://dns.nextdns.io/54ffe5", next.resolveUrl())
        assertEquals("54ffe5", DohConfig.extractNextDnsIdFromPrivateDns("54ffe5.dns.nextdns.io"))
        assertNull(DohConfig.extractNextDnsIdFromPrivateDns("dns.adguard.com"))

        val badCustom = DohConfig(preset = DohPreset.CUSTOM, customUrl = "http://insecure.example/dns-query")
        assertFalse(DohConfig.isValidDohUrl(badCustom.customUrl))
        assertEquals(DohPreset.ADGUARD.fixedUrl, badCustom.resolveUrl())

        val goodCustom = DohConfig(preset = DohPreset.CUSTOM, customUrl = "https://dns.quad9.net/dns-query")
        assertTrue(DohConfig.isValidDohUrl(goodCustom.customUrl))
        assertEquals("https://dns.quad9.net/dns-query", goodCustom.resolveUrl())
    }

    @Test
    fun buildIpv4QueryAndExtractAddresses() {
        val q = DnsWireCodec.buildIpv4Query("dns.quydang.name.vn", 0x4242)
        assertNotNull(q)
        val parsed = DnsWireCodec.parseQuestion(q!!)
        assertNotNull(parsed)
        assertEquals(0x4242, parsed!!.txId)
        assertEquals("dns.quydang.name.vn", parsed.qname)
        assertEquals(DnsWireCodec.QTYPE_A, parsed.qtype)

        val validResp = DnsWireCodec.buildLocalIpv4Response(q, q.size, byteArrayOf(1, 2, 3, 4), 60)!!
        val addrs = DnsWireCodec.extractIpv4Addresses(validResp)
        assertEquals(1, addrs.size)
        assertEquals("1.2.3.4", addrs[0].joinToString(".") { (it.toInt() and 0xFF).toString() })

        val zeroResp = DnsWireCodec.buildLocalIpv4Response(q, q.size, byteArrayOf(0, 0, 0, 0), 60)!!
        assertTrue(DnsWireCodec.extractIpv4Addresses(zeroResp).isEmpty())

        assertTrue(DnsWireCodec.extractIpv4Addresses(ByteArray(4)).isEmpty())
    }

    @Test
    fun dohBootstrapDnsResolvesStaticPresets() {
        val adguard = DohBootstrapDns.lookup("dns.adguard-dns.com").map { it.hostAddress }
        assertEquals(listOf("94.140.14.14", "94.140.15.15"), adguard)

        val next = DohBootstrapDns.lookup("dns.nextdns.io").map { it.hostAddress }
        assertEquals(listOf("45.90.28.0", "45.90.30.0"), next)
    }
}
