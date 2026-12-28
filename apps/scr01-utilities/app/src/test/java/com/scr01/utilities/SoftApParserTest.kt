package com.scr01.utilities

import com.scr01.utilities.telegram.TelegramCommandRouter
import com.scr01.utilities.tweaks.SoftApController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftApParserTest {

    @Test
    fun parsesHostapdStatus() {
        val raw = """
            state=ENABLED
            interface=swlan0
            freq=5180
            channel=36
            ssid[0]=SCR01_5G
        """.trimIndent()
        val s = SoftApController.parseHostapdStatus(raw)
        assertTrue(s.active)
        assertEquals("SCR01_5G", s.ssid)
        assertEquals(36, s.channel)
        assertEquals(5180, s.freqMhz)
    }

    @Test
    fun parsesSoftApXmlWithoutExposingPassphrase() {
        val xml = """
            <SoftApConfiguration>
              <string name="SSID">&quot;My &amp; Wifi&quot;</string>
              <string name="Passphrase">SuperSecret123</string>
              <int name="Band" value="2" />
              <int name="Channel" value="36" />
              <int name="SecurityType" value="1" />
              <boolean name="HiddenSSID" value="true" />
              <int name="MaxNumberOfClients" value="10" />
            </SoftApConfiguration>
        """.trimIndent()
        val parsed = SoftApController.parseSoftApXml(xml)
        assertEquals("My & Wifi", parsed.ssid)
        assertEquals(2, parsed.bandCode)
        assertEquals(36, parsed.channel)
        assertEquals("WPA2-PSK", parsed.security)
        assertTrue(parsed.hidden)
        assertEquals(10, parsed.maxClients)
        assertFalse(parsed.toString().contains("SuperSecret123"))
    }

    @Test
    fun parsesIpNeighPrefersReachableOverFailed() {
        val raw = """
            192.168.167.10 dev swlan0 lladdr AA:BB:CC:DD:EE:01 FAILED
            192.168.167.20 dev swlan0 lladdr aa:bb:cc:dd:ee:01 REACHABLE
            192.168.167.30 dev swlan0 lladdr 11:22:33:44:55:66 STALE
        """.trimIndent()
        val map = SoftApController.parseIpNeigh(raw)
        assertEquals("192.168.167.20", map["aa:bb:cc:dd:ee:01"])
        assertEquals("192.168.167.30", map["11:22:33:44:55:66"])
    }

    @Test
    fun validatesSsidPassphraseAndWifiCommands() {
        assertTrue(SoftApController.isValidSsid("SCR01 Home 5G"))
        assertFalse(SoftApController.isValidSsid(""))
        assertFalse(SoftApController.isValidSsid("a".repeat(33)))
        assertTrue(SoftApController.isValidPassphrase("12345678"))
        assertFalse(SoftApController.isValidPassphrase("1234567"))

        assertEquals("My Wifi Name", TelegramCommandRouter.extractAfterSubcommand("/wifi ssid My Wifi Name", 2))
        assertEquals("My Wifi" to "SecretPass1", TelegramCommandRouter.parseWifiConfigArgs("/wifi config My Wifi SecretPass1"))
        assertNull(TelegramCommandRouter.parseWifiConfigArgs("/wifi config OnlyOne"))
        assertNull(TelegramCommandRouter.parseWifiConfigArgs("/wifi config MyWifi short"))
    }
}
