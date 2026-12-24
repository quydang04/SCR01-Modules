package com.scr01.utilities

import com.scr01.utilities.tweaks.ChargingConfig
import com.scr01.utilities.tweaks.ChargingDecision
import com.scr01.utilities.tweaks.ChargingSnapshot
import com.scr01.utilities.tweaks.ChargingThermalEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class ChargingThermalStateTest {

    private fun snap(soc: Int?, battC: Double = 35.0, chgC: Double = 40.0, paused: Boolean = false) =
        ChargingSnapshot(soc, "Charging", true, battC, chgC, 500.0, paused, false, "test")

    @Test
    fun failSafeAlwaysResumesBelow20OrNullSoc() {
        val cfg = ChargingConfig(cutoffEnabled = true, manualMode = ChargingConfig.MODE_FORCE_OFF)
        assertEquals(ChargingDecision.RESUME_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(15, paused = true)).first)
        assertEquals(ChargingDecision.RESUME_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(null, paused = true)).first)
    }

    @Test
    fun hysteresisPausesAtStopAndResumesAtResume() {
        val cfg = ChargingConfig(cutoffEnabled = true, stopPct = 80, resumePct = 60, thermalGuardEnabled = false)
        assertEquals(ChargingDecision.PAUSE_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(82, paused = false)).first)
        assertEquals(ChargingDecision.NO_CHANGE, ChargingThermalEngine.evaluate(cfg, snap(70, paused = true)).first)
        assertEquals(ChargingDecision.RESUME_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(59, paused = true)).first)
    }

    @Test
    fun thermalGuardPausesOnOverheatAndRecovers() {
        val cfg = ChargingConfig(cutoffEnabled = false, thermalGuardEnabled = true)
        assertEquals(ChargingDecision.PAUSE_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(50, battC = 44.0, paused = false)).first)
        assertEquals(ChargingDecision.PAUSE_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(50, chgC = 53.0, paused = false)).first)
        assertEquals(ChargingDecision.NO_CHANGE, ChargingThermalEngine.evaluate(cfg, snap(50, battC = 41.0, paused = true)).first)
        assertEquals(ChargingDecision.RESUME_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(50, battC = 38.0, chgC = 45.0, paused = true)).first)
    }

    @Test
    fun disablingAllGuardsResumesPausedCharging() {
        val cfg = ChargingConfig(cutoffEnabled = false, thermalGuardEnabled = false)
        assertEquals(ChargingDecision.RESUME_CHARGING, ChargingThermalEngine.evaluate(cfg, snap(85, paused = true)).first)
    }

    @Test
    fun disablingCutoffWhileThermalCoolResumesPausedCharging() {
        val cfg = ChargingConfig(cutoffEnabled = false, thermalGuardEnabled = true)
        assertEquals(
            ChargingDecision.RESUME_CHARGING,
            ChargingThermalEngine.evaluate(cfg, snap(85, battC = 35.0, chgC = 40.0, paused = true)).first
        )
    }

    @Test
    fun autoModeAfterForceOffResumesAndEvaluatesNormalCutoff() {
        val cfg = ChargingConfig(cutoffEnabled = true, stopPct = 80, resumePct = 60, manualMode = ChargingConfig.MODE_AUTO)
        assertEquals(
            ChargingDecision.RESUME_CHARGING,
            ChargingThermalEngine.evaluate(cfg, snap(55, paused = true)).first
        )
        assertEquals(
            ChargingDecision.PAUSE_CHARGING,
            ChargingThermalEngine.evaluate(cfg, snap(85, paused = false)).first
        )
    }
}
