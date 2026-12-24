package com.scr01.utilities

import com.scr01.utilities.hardware.HardwareParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareParsersTest {

    @Test
    fun batteryUnitConversionsMatchSurvey() {
        assertEquals(4.255, HardwareParsers.parseVoltageUvToVolts("4255000")!!, 0.0001)
        assertEquals(1503.7, HardwareParsers.parseCurrentUaToMa("1503700")!!, 0.1)
        assertEquals(34.7, HardwareParsers.parseTempTenthsC("347")!!, 0.01)
        assertEquals(41.404, HardwareParsers.parseTempMilliC("41404")!!, 0.001)
    }

    @Test
    fun bogusThermalZonesAreExcluded() {
        assertFalse(HardwareParsers.isValidThermalZone("thermal_zone0", "mtktsbattery"))
        assertFalse(HardwareParsers.isValidThermalZone("thermal_zone5", "mtktspa"))
        assertFalse(HardwareParsers.isValidThermalZone("thermal_zone22", "mtk-fg-battery"))
        assertTrue(HardwareParsers.isValidThermalZone("thermal_zone4", "mtktscpu"))
        assertTrue(HardwareParsers.isValidThermalZone("thermal_zone25", "battery"))
    }

    @Test
    fun emmcHealthDecodingMatchesSurvey() {
        assertEquals("Normal (0x01)", HardwareParsers.decodeEmmcPreEol("0x01"))
        assertEquals("SLC 0–10% · MLC 0–10%", HardwareParsers.decodeEmmcLifeTime("0x01 0x01"))
    }

    @Test
    fun parsesHostapdAndDumpsysRole() {
        val sta = """
            aa:bb:cc:dd:ee:ff
            signal=-52
            connected_time=120
            rx_bytes=1024
            tx_bytes=2048
        """.trimIndent()
        val parsed = HardwareParsers.parseHostapdAllSta(sta)
        assertEquals(1, parsed.size)
        assertEquals("-52", parsed[0]["signal"])

        val roleDump = """
            user_id=0
              roles=[
                {name=android.app.role.SMS holders=[org.fossify.messages]}
              ]
        """.trimIndent()
        assertEquals("org.fossify.messages", HardwareParsers.parseSmsRoleHolder(roleDump))
    }
}
