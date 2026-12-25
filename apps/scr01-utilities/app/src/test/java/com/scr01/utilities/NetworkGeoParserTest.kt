package com.scr01.utilities

import com.scr01.utilities.net.NetworkGeoRepository
import com.scr01.utilities.net.NetworkIpGeoInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkGeoParserTest {

    @Test
    fun parseIpWhoIsJson_extractsFields() {
        val sample = """
            {
              "ip": "113.185.76.171",
              "success": true,
              "country": "Vietnam",
              "country_code": "VN",
              "city": "Ho Chi Minh City",
              "connection": { "asn": 45899, "isp": "VNPT Corp", "org": "VNPT" }
            }
        """.trimIndent()
        val parsed = NetworkGeoRepository.parseIpWhoIsJson(sample)
        assertEquals("113.185.76.171", parsed?.ip)
        assertEquals("AS45899", parsed?.asn)
        assertEquals("VNPT Corp", parsed?.isp)
        assertEquals("Ho Chi Minh City", parsed?.city)
        assertEquals("VN", parsed?.countryCode)
    }

    @Test
    fun parseIpWhoIsJson_handlesFailureAndMalformed() {
        assertNull(NetworkGeoRepository.parseIpWhoIsJson("""{"success":false}"""))
        assertNull(NetworkGeoRepository.parseIpWhoIsJson("not json"))
    }

    @Test
    fun parseIpInfoJson_splitsAsnAndIsp() {
        val sample = """
            {
              "ip": "113.185.80.237",
              "city": "Ho Chi Minh City",
              "country": "VN",
              "org": "AS45899 VNPT Corp"
            }
        """.trimIndent()
        val parsed = NetworkGeoRepository.parseIpInfoJson(sample)
        assertEquals("113.185.80.237", parsed?.ip)
        assertEquals("AS45899", parsed?.asn)
        assertEquals("VNPT Corp", parsed?.isp)
        assertEquals("Ho Chi Minh City", parsed?.city)
        assertEquals("VN", parsed?.countryCode)
    }

    @Test
    fun formatGeoCompact_formatsCleanly() {
        val info = NetworkIpGeoInfo(
            publicIpv4 = "113.185.76.171",
            publicIpv6 = "2001:ee0:16b:63e6::1",
            isp = "VNPT Corp",
            asn = "AS45899",
            city = "Ho Chi Minh City",
            countryCode = "VN"
        )
        assertEquals("VNPT Corp (AS45899)", info.formatIspAsn())
        assertEquals("Ho Chi Minh City, VN", info.formatLocation())
        assertEquals("VNPT Corp (AS45899) · Ho Chi Minh City, VN", info.formatGeoCompact())
    }
}
