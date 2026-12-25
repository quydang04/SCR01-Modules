package com.scr01.utilities.tweaks

import android.content.Context
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.SysNodeAllowlist
import com.scr01.utilities.service.BootCompletedReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ChargingDecision {
    NO_CHANGE,
    PAUSE_CHARGING,
    RESUME_CHARGING
}

data class ChargingEvalResult(
    val decision: ChargingDecision,
    val reason: String,
    val snapshot: ChargingSnapshot
)

data class ChargingConfig(
    val cutoffEnabled: Boolean = false,
    val stopPct: Int = 80,
    val resumePct: Int = 60, // Discharge mode default (verified batt_slate_mode)
    val thermalGuardEnabled: Boolean = false,
    val thermalPauseBattC: Double = 43.0,
    val thermalResumeBattC: Double = 39.0,
    val thermalPauseChgC: Double = 52.0,
    val thermalResumeChgC: Double = 46.0,
    val manualMode: String = MODE_AUTO
) {
    val anyGuardActive: Boolean
        get() = cutoffEnabled || thermalGuardEnabled || manualMode != MODE_AUTO

    companion object {
        const val MODE_AUTO = "AUTO"
        const val MODE_FORCE_ON = "FORCE_ON"
        const val MODE_FORCE_OFF = "FORCE_OFF"
    }
}

data class ChargingSnapshot(
    val soc: Int?,
    val status: String,
    val acOnline: Boolean,
    val battTempC: Double?,
    val chgTempC: Double?,
    val currentMa: Double?,
    val slateModeActive: Boolean,
    val storeModeLatchedWarning: Boolean,
    val lastReason: String
)

class ChargingThermalEngine(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadConfig(): ChargingConfig = ChargingConfig(
        cutoffEnabled = prefs.getBoolean("cutoff_enabled", false),
        stopPct = prefs.getInt("stop_pct", 80).coerceIn(50, 95),
        resumePct = prefs.getInt("resume_pct", 60).coerceIn(30, 85),
        thermalGuardEnabled = prefs.getBoolean("thermal_enabled", false),
        thermalPauseBattC = prefs.getFloat("th_pause_batt", 43.0f).toDouble(),
        thermalResumeBattC = prefs.getFloat("th_resume_batt", 39.0f).toDouble(),
        thermalPauseChgC = prefs.getFloat("th_pause_chg", 52.0f).toDouble(),
        thermalResumeChgC = prefs.getFloat("th_resume_chg", 46.0f).toDouble(),
        manualMode = prefs.getString("manual_mode", ChargingConfig.MODE_AUTO) ?: ChargingConfig.MODE_AUTO
    )

    fun saveConfig(cfg: ChargingConfig) {
        val safeStop = cfg.stopPct.coerceIn(50, 95)
        val safeResume = cfg.resumePct.coerceIn(30, safeStop - 10) // enforce >= 10% hysteresis for discharge cutoff
        prefs.edit()
            .putBoolean("cutoff_enabled", cfg.cutoffEnabled)
            .putInt("stop_pct", safeStop)
            .putInt("resume_pct", safeResume)
            .putBoolean("thermal_enabled", cfg.thermalGuardEnabled)
            .putFloat("th_pause_batt", cfg.thermalPauseBattC.toFloat())
            .putFloat("th_resume_batt", cfg.thermalResumeBattC.toFloat())
            .putFloat("th_pause_chg", cfg.thermalPauseChgC.toFloat())
            .putFloat("th_resume_chg", cfg.thermalResumeChgC.toFloat())
            .putString("manual_mode", cfg.manualMode)
            .apply()
        BootCompletedReceiver.syncComponentEnabled(appContext)
    }

    suspend fun readSnapshot(): ChargingSnapshot = withContext(Dispatchers.IO) {
        val soc = RootBridge.readSysNode("/sys/class/power_supply/battery/capacity").toIntOrNull()
        val status = RootBridge.readSysNode("/sys/class/power_supply/battery/status").ifBlank { "--" }
        val ac = RootBridge.readSysNode("/sys/class/power_supply/ac/online") == "1"
        val battC = HardwareParsers.parseTempTenthsC(RootBridge.readSysNode("/sys/class/power_supply/battery/temp"))
        val chgC = HardwareParsers.parseTempTenthsC(RootBridge.readSysNode("/sys/class/power_supply/battery/chg_temp"))
        val currMa = HardwareParsers.parseCurrentUaToMa(RootBridge.readSysNode("/sys/class/power_supply/battery/batt_current_ua_now"))
        val slate = RootBridge.readSysNode(SysNodeAllowlist.BATT_SLATE_MODE) == "1"
        val storeLatched = RootBridge.readSysNode("/sys/class/power_supply/battery/store_mode") == "1"
        val reason = prefs.getString("last_reason", "Normal").orEmpty()
        ChargingSnapshot(soc, status, ac, battC, chgC, currMa, slate, storeLatched, reason)
    }

    suspend fun evaluateAndApply(): ChargingEvalResult = withContext(Dispatchers.IO) {
        val cfg = loadConfig()
        val snap = readSnapshot()
        val (decision, reason) = evaluate(cfg, snap)
        when (decision) {
            ChargingDecision.PAUSE_CHARGING -> writeSlateMode(true)
            ChargingDecision.RESUME_CHARGING -> writeSlateMode(false)
            ChargingDecision.NO_CHANGE -> {}
        }
        if (decision != ChargingDecision.NO_CHANGE) {
            prefs.edit().putString("last_reason", reason).apply()
        }
        ChargingEvalResult(decision, reason, snap)
    }

    suspend fun restoreDefaultsNow(): Boolean = withContext(Dispatchers.IO) {
        saveConfig(loadConfig().copy(cutoffEnabled = false, thermalGuardEnabled = false, manualMode = ChargingConfig.MODE_AUTO))
        prefs.edit().putString("last_reason", "Manual reset to normal charging").apply()
        writeSlateMode(false)
    }

    suspend fun setAutoMode(): Boolean = withContext(Dispatchers.IO) {
        saveConfig(loadConfig().copy(manualMode = ChargingConfig.MODE_AUTO))
        evaluateAndApply()
        true
    }

    suspend fun setManualPause(pause: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (pause) {
            val soc = RootBridge.readSysNode("/sys/class/power_supply/battery/capacity").toIntOrNull() ?: 0
            if (soc < FAILSAFE_MIN_SOC) return@withContext false
            saveConfig(loadConfig().copy(manualMode = ChargingConfig.MODE_FORCE_OFF))
            writeSlateMode(true)
        } else {
            saveConfig(loadConfig().copy(manualMode = ChargingConfig.MODE_FORCE_ON))
            writeSlateMode(false)
        }
    }

    private fun writeSlateMode(pause: Boolean): Boolean {
        val api = RootBridge.api ?: return false
        return runCatching {
            api.writeSysNode(SysNodeAllowlist.BATT_SLATE_MODE, if (pause) "1" else "0")
        }.getOrDefault(false)
    }

    companion object {
        private const val PREFS = "scr01_charging_prefs"
        const val FAILSAFE_MIN_SOC = 20

        fun evaluate(cfg: ChargingConfig, snap: ChargingSnapshot): Pair<ChargingDecision, String> {
            val soc = snap.soc
            // 1. Hard Fail-Safe: low battery or sensor read error ALWAYS resumes charging
            if (soc == null || soc < FAILSAFE_MIN_SOC) {
                return if (snap.slateModeActive) {
                    ChargingDecision.RESUME_CHARGING to "Fail-safe (<$FAILSAFE_MIN_SOC% or sensor error)"
                } else {
                    ChargingDecision.NO_CHANGE to "Fail-safe OK"
                }
            }

            // 2. Manual overrides (still protected by <20% fail-safe above)
            if (cfg.manualMode == ChargingConfig.MODE_FORCE_ON) {
                return if (snap.slateModeActive) ChargingDecision.RESUME_CHARGING to "Manual ON"
                else ChargingDecision.NO_CHANGE to "Manual ON"
            }
            if (cfg.manualMode == ChargingConfig.MODE_FORCE_OFF) {
                return if (!snap.slateModeActive) ChargingDecision.PAUSE_CHARGING to "Manual OFF"
                else ChargingDecision.NO_CHANGE to "Manual OFF"
            }

            // 3. Thermal Guard (higher priority than SOC cutoff)
            if (cfg.thermalGuardEnabled) {
                val hotBatt = snap.battTempC != null && snap.battTempC >= cfg.thermalPauseBattC
                val hotChg = snap.chgTempC != null && snap.chgTempC >= cfg.thermalPauseChgC
                if (hotBatt || hotChg) {
                    return if (!snap.slateModeActive) {
                        ChargingDecision.PAUSE_CHARGING to "Thermal pause (batt=${snap.battTempC}°C chg=${snap.chgTempC}°C)"
                    } else {
                        ChargingDecision.NO_CHANGE to "Thermal paused"
                    }
                }
                val coolBatt = snap.battTempC == null || snap.battTempC <= cfg.thermalResumeBattC
                val coolChg = snap.chgTempC == null || snap.chgTempC <= cfg.thermalResumeChgC
                if (!cfg.cutoffEnabled && snap.slateModeActive && coolBatt && coolChg) {
                    return ChargingDecision.RESUME_CHARGING to "Thermal recovered"
                }
            }

            // 4. Charging Cutoff Hysteresis (discharge mode: stopPct / resumePct)
            if (cfg.cutoffEnabled) {
                if (soc >= cfg.stopPct && !snap.slateModeActive) {
                    return ChargingDecision.PAUSE_CHARGING to "Cutoff reached ($soc% >= ${cfg.stopPct}%)"
                }
                if (soc <= cfg.resumePct && snap.slateModeActive) {
                    val safeTemp = !cfg.thermalGuardEnabled ||
                        ((snap.battTempC == null || snap.battTempC <= cfg.thermalResumeBattC) &&
                            (snap.chgTempC == null || snap.chgTempC <= cfg.thermalResumeChgC))
                    if (safeTemp) {
                        return ChargingDecision.RESUME_CHARGING to "Resume threshold ($soc% <= ${cfg.resumePct}%)"
                    }
                }
            } else if (!cfg.thermalGuardEnabled && snap.slateModeActive) {
                return ChargingDecision.RESUME_CHARGING to "Guards disabled — resume normal charging"
            }
            return ChargingDecision.NO_CHANGE to "Normal"
        }
    }
}
