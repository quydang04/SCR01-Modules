package com.scr01.nettool

import com.scr01.nettool.signal.NetworkGeoInfo
import com.scr01.nettool.signal.NetworkGeoResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkGeoResolverTest {

    @Test
    fun parseIpWhoIsJson_extractsFields() {
        val sample = """{"ip":"113.185.76.171","success":true,"country_code":"VN","city":"Ho Chi Minh City","connection":{"asn":45899,"isp":"VNPT Corp"}}"""
        val g = NetworkGeoResolver.parseIpWhoIsJson(sample)
        assertEquals("113.185.76.171", g?.ip)
        assertEquals("AS45899", g?.asn)
        assertEquals("VNPT Corp", g?.isp)
        assertEquals("Ho Chi Minh City", g?.city)
        assertEquals("VN", g?.countryCode)
        assertNull(NetworkGeoResolver.parseIpWhoIsJson("""{"success":false}"""))
    }

    @Test
    fun parseIpInfoJson_splitsAsnAndIsp() {
        val sample = """{"ip":"113.185.80.237","city":"Hanoi","country":"VN","org":"AS45899 VNPT Corp"}"""
        val g = NetworkGeoResolver.parseIpInfoJson(sample)
        assertEquals("113.185.80.237", g?.ip)
        assertEquals("AS45899", g?.asn)
        assertEquals("VNPT Corp", g?.isp)
        assertEquals("Hanoi", g?.city)
        assertEquals("VN", g?.countryCode)
    }

    @Test
    fun formatGeoCompact_formatsCleanly() {
        val info = NetworkGeoInfo(
            publicIpv4 = "113.185.76.171",
            publicIpv6 = "2001:ee0:16b:63e6::1",
            isp = "VNPT Corp",
            asn = "AS45899",
            city = "Ho Chi Minh City",
            countryCode = "VN"
        )
        assertEquals("VNPT Corp (AS45899) · Ho Chi Minh City, VN", info.formatGeoCompact())
    }
}
