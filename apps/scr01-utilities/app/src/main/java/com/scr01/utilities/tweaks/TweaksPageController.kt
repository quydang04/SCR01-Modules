package com.scr01.utilities.tweaks

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.scr01.utilities.R
import com.scr01.utilities.databinding.PageTweaksBinding
import com.scr01.utilities.net.NetworkGeoRepository
import com.scr01.utilities.net.NetworkIpGeoInfo
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.service.GuardForegroundService
import com.scr01.utilities.telegram.TelegramAuditLogger
import com.scr01.utilities.telegram.TelegramBotService
import com.scr01.utilities.telegram.TelegramSecurePrefs
import com.scr01.utilities.ui.OneUiInputBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

class TweaksPageController(
    private val context: Context,
    private val binding: PageTweaksBinding,
    private val scope: LifecycleCoroutineScope
) {
    private enum class TweaksFilter { ALL, NET, POWER, TG, SYS }

    private var updatingUi = false
    private var selectedFilter = TweaksFilter.ALL
    private val criticalModules = setOf("meta-overlayfs", "scr01_scroot_menu")
    private val chargeEngine = ChargingThermalEngine(context)
    private val usbCtrl = UsbTetheringController(context)
    private val tgPrefs = TelegramSecurePrefs.getInstance(context)
    private val tgAudit = TelegramAuditLogger(context)

    init {
        val filterChips = mapOf(
            TweaksFilter.ALL to binding.chipTwAll,
            TweaksFilter.NET to binding.chipTwNet,
            TweaksFilter.POWER to binding.chipTwPower,
            TweaksFilter.TG to binding.chipTwTg,
            TweaksFilter.SYS to binding.chipTwSys
        )
        filterChips.forEach { (filter, tv) ->
            tv.setOnClickListener {
                selectedFilter = filter
                applyCategoryFilter(filterChips)
            }
        }

        // Open SCR01 NetTool
        binding.btnOpenNettool.setOnClickListener {
            context.packageManager.getLaunchIntentForPackage(NETTOOL_PKG)?.let { context.startActivity(it) }
                ?: Toast.makeText(context, R.string.tw_ttl_nettool_missing, Toast.LENGTH_SHORT).show()
        }

        // Local DoH AdBlock
        binding.switchAdblock.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            val cfg = DohAdblockController.loadConfig(context).copy(enabled = checked)
            DohAdblockController.saveConfig(context, cfg)
            GuardForegroundService.reloadState(context)
            Toast.makeText(
                context,
                if (checked) context.getString(R.string.tw_adblock_on_doh, cfg.shortLabel())
                else context.getString(R.string.tw_adblock_off),
                Toast.LENGTH_SHORT
            ).show()
            scope.launch {
                delay(400)
                refresh()
            }
        }
        binding.switchAdblockDot.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            val cfg = DohAdblockController.loadConfig(context).copy(blockDot853 = checked)
            DohAdblockController.saveConfig(context, cfg)
            if (cfg.enabled) {
                GuardForegroundService.reloadState(context)
            }
            scope.launch {
                delay(300)
                refresh()
            }
        }
        binding.btnAdblockConfig.setOnClickListener { showDohConfigDialog() }

        // Auto USB Tethering
        binding.switchAutoUsb.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            usbCtrl.setAutoRndisEnabled(checked)
            scope.launch {
                val res = usbCtrl.setRndis(checked)
                res.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                refresh()
            }
        }

        // Charging & Thermal
        binding.switchChargeCutoff.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            val cfg = chargeEngine.loadConfig().copy(cutoffEnabled = checked, manualMode = ChargingConfig.MODE_AUTO)
            chargeEngine.saveConfig(cfg)
            GuardForegroundService.syncRunning(context)
            scope.launch { chargeEngine.evaluateAndApply(); refresh() }
        }
        binding.switchThermalGuard.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            chargeEngine.saveConfig(chargeEngine.loadConfig().copy(thermalGuardEnabled = checked))
            GuardForegroundService.syncRunning(context)
            scope.launch { chargeEngine.evaluateAndApply(); refresh() }
        }
        binding.btnChargeThresholds.setOnClickListener { showChargeThresholdsDialog() }
        binding.btnChargeReset.setOnClickListener {
            scope.launch {
                val ok = chargeEngine.restoreDefaultsNow()
                GuardForegroundService.syncRunning(context)
                Toast.makeText(
                    context,
                    if (ok) R.string.tw_charge_reset_ok else R.string.tw_charge_reset_fail,
                    Toast.LENGTH_SHORT
                ).show()
                refresh()
            }
        }

        // Telegram Bot (0 ms instant UI feedback)
        binding.switchTgEnabled.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            if (checked && !tgPrefs.isConfigured()) {
                updatingUi = true
                binding.switchTgEnabled.isChecked = false
                updatingUi = false
                showTelegramConfigDialog()
                return@setOnCheckedChangeListener
            }
            tgPrefs.setEnabled(checked)
            if (checked) {
                TelegramBotService.start(context)
            } else {
                TelegramBotService.stop(context)
            }
            renderTelegramCard()
        }
        binding.btnTgConfig.setOnClickListener { showTelegramConfigDialog() }
        binding.btnTgMode.setOnClickListener {
            val next = if (tgPrefs.getMode() == TelegramSecurePrefs.MODE_PUSH_ONLY) {
                TelegramSecurePrefs.MODE_TWO_WAY
            } else {
                TelegramSecurePrefs.MODE_PUSH_ONLY
            }
            tgPrefs.setMode(next)
            renderTelegramCard()
            if (tgPrefs.isEnabled()) TelegramBotService.start(context)
        }
        binding.btnTgLog.setOnClickListener {
            val raw = tgAudit.readTail(40)
            val display = if (raw.isBlank() || raw == "(no audit entries)") {
                context.getString(R.string.tw_tg_log_empty)
            } else raw
            AlertDialog.Builder(context)
                .setTitle(R.string.tw_btn_tg_log)
                .setMessage(display)
                .setNeutralButton(R.string.tw_tg_log_clear) { _, _ ->
                    tgAudit.clear()
                    Toast.makeText(context, R.string.tw_tg_log_cleared, Toast.LENGTH_SHORT).show()
                }
                .setPositiveButton(R.string.action_close, null)
                .show()
        }

        // Screen & Power
        binding.btnScreenSleep.setOnClickListener {
            scope.launch { withContext(Dispatchers.IO) { RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("223"), 4000) } }
        }
        binding.btnRestartHome.setOnClickListener { confirmPower("restart_home", R.string.tw_btn_restart_home) }
        binding.btnRestartSysui.setOnClickListener { confirmPower("restart_sysui", R.string.tw_btn_restart_sysui) }
        binding.btnReboot.setOnClickListener { confirmPower("reboot", R.string.tw_btn_reboot) }
        binding.btnShutdown.setOnClickListener { confirmPower("shutdown", R.string.tw_btn_shutdown) }

        // ADB Wi-Fi
        binding.switchAdbWifi.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            scope.launch {
                withContext(Dispatchers.IO) {
                    RootBridge.exec(StructuredCommands.CMD_ADB_WIFI_SET, arrayOf(if (isChecked) "1" else "0"), 6000)
                }
                delay(500)
                refresh()
            }
        }
    }

    private fun applyCategoryFilter(chips: Map<TweaksFilter, TextView>) {
        chips.forEach { (f, tv) ->
            val active = f == selectedFilter
            tv.setBackgroundResource(if (active) R.drawable.bg_oneui_chip_active else R.drawable.bg_oneui_chip)
            tv.setTextColor(ContextCompat.getColor(context, if (active) R.color.oneui_accent else R.color.oneui_text_primary))
        }
        binding.groupTwNet.visibility = if (selectedFilter == TweaksFilter.ALL || selectedFilter == TweaksFilter.NET) View.VISIBLE else View.GONE
        binding.groupTwPower.visibility = if (selectedFilter == TweaksFilter.ALL || selectedFilter == TweaksFilter.POWER) View.VISIBLE else View.GONE
        binding.groupTwTg.visibility = if (selectedFilter == TweaksFilter.ALL || selectedFilter == TweaksFilter.TG) View.VISIBLE else View.GONE
        binding.groupTwSys.visibility = if (selectedFilter == TweaksFilter.ALL || selectedFilter == TweaksFilter.SYS) View.VISIBLE else View.GONE
    }

    private fun showDohConfigDialog() {
        scope.launch {
            val cfg = DohAdblockController.loadConfig(context)
            val privateDns = DohAdblockController.readSystemPrivateDns(context)
            val detectedNextDnsId = DohConfig.extractNextDnsIdFromPrivateDns(privateDns).orEmpty()

            val banner = context.getString(R.string.dialog_current_doh, cfg.shortLabel(), cfg.resolveUrl())
            val form = OneUiInputBuilder.createForm(context, banner)
            val dp = context.resources.displayMetrics.density

            val rg = RadioGroup(context).apply {
                orientation = RadioGroup.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            val radioIds = mutableMapOf<DohPreset, Int>()
            DohPreset.entries.forEach { preset ->
                val rb = RadioButton(context).apply {
                    id = View.generateViewId()
                    text = preset.displayName
                    setTextColor(ContextCompat.getColor(context, R.color.oneui_text_primary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    isChecked = preset == cfg.preset
                }
                radioIds[preset] = rb.id
                rg.addView(rb)
            }
            form.addView(rg)

            val etNextDns = OneUiInputBuilder.addField(
                form = form,
                label = context.getString(R.string.tw_doh_hint_nextdns),
                hint = detectedNextDnsId.ifEmpty { "54ffe5" },
                initialValue = cfg.nextDnsId.ifEmpty { detectedNextDnsId },
                inputType = InputType.TYPE_CLASS_TEXT
            )
            val etCustom = OneUiInputBuilder.addField(
                form = form,
                label = context.getString(R.string.tw_doh_hint_custom),
                hint = "https://dns.example.com/dns-query",
                initialValue = cfg.customUrl,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            )

            fun updateFieldVisibility(selected: DohPreset) {
                etNextDns.visibility = if (selected == DohPreset.NEXTDNS) View.VISIBLE else View.GONE
                etCustom.visibility = if (selected == DohPreset.CUSTOM) View.VISIBLE else View.GONE
                // Toggle label views right above each field
                val nextIdx = form.indexOfChild(etNextDns)
                if (nextIdx > 0) form.getChildAt(nextIdx - 1).visibility = etNextDns.visibility
                val customIdx = form.indexOfChild(etCustom)
                if (customIdx > 0) form.getChildAt(customIdx - 1).visibility = etCustom.visibility
            }
            updateFieldVisibility(cfg.preset)
            rg.setOnCheckedChangeListener { _, checkedId ->
                val chosen = radioIds.entries.firstOrNull { it.value == checkedId }?.key ?: DohPreset.ADGUARD
                updateFieldVisibility(chosen)
            }

            AlertDialog.Builder(context)
                .setTitle(R.string.tw_doh_dialog_title)
                .setView(form)
                .setPositiveButton(R.string.action_save) { _, _ ->
                    val chosen = radioIds.entries.firstOrNull { it.value == rg.checkedRadioButtonId }?.key ?: DohPreset.ADGUARD
                    val nextId = etNextDns.text?.toString()?.trim().orEmpty()
                    val customUrl = etCustom.text?.toString()?.trim().orEmpty()

                    if (chosen == DohPreset.NEXTDNS && !DohConfig.NEXTDNS_ID_REGEX.matches(nextId)) {
                        Toast.makeText(context, R.string.tw_doh_invalid_nextdns, Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    if (chosen == DohPreset.CUSTOM && !DohConfig.isValidDohUrl(customUrl)) {
                        Toast.makeText(context, R.string.tw_doh_invalid_url, Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }

                    val updated = cfg.copy(preset = chosen, nextDnsId = nextId, customUrl = customUrl)
                    DohAdblockController.saveConfig(context, updated)
                    if (updated.enabled) {
                        GuardForegroundService.reloadState(context)
                    }
                    Toast.makeText(context, context.getString(R.string.tw_doh_saved, updated.shortLabel()), Toast.LENGTH_SHORT).show()
                    scope.launch { refresh() }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun showChargeThresholdsDialog() {
        val cfg = chargeEngine.loadConfig()
        val banner = context.getString(R.string.dialog_current_charge, cfg.stopPct, cfg.resumePct)
        val form = OneUiInputBuilder.createForm(context, banner)
        val etStop = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.tw_charge_hint_stop),
            hint = "80",
            initialValue = cfg.stopPct.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        val etResume = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.tw_charge_hint_resume),
            hint = "60",
            initialValue = cfg.resumePct.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        AlertDialog.Builder(context)
            .setTitle(R.string.tw_charge_thresholds_title)
            .setView(form)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val stop = etStop.text?.toString()?.toIntOrNull() ?: return@setPositiveButton
                val resume = etResume.text?.toString()?.toIntOrNull() ?: return@setPositiveButton
                chargeEngine.saveConfig(cfg.copy(stopPct = stop, resumePct = resume))
                scope.launch { chargeEngine.evaluateAndApply(); refresh() }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showTelegramConfigDialog() {
        val curToken = tgPrefs.getBotToken()
        val curChat = tgPrefs.getAllowedChatId()
        val tokenLabel = context.getString(if (curToken.isNotEmpty()) R.string.dialog_val_saved else R.string.dialog_val_unset)
        val chatLabel = curChat.ifEmpty { context.getString(R.string.dialog_val_unset) }
        val banner = context.getString(R.string.dialog_current_tg, tokenLabel, chatLabel)
        val form = OneUiInputBuilder.createForm(context, banner)
        val etToken = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.tw_tg_hint_token),
            hint = "123456:ABC…",
            initialValue = curToken,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        val etChat = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.tw_tg_hint_chat),
            hint = "987654321",
            initialValue = curChat,
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        )

        val dp = context.resources.displayMetrics.density
        val alertsHeader = TextView(context).apply {
            text = context.getString(R.string.tw_tg_alerts_header)
            setTextColor(ContextCompat.getColor(context, R.color.oneui_text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val cbSms = CheckBox(context).apply {
            text = context.getString(R.string.tw_tg_alert_sms)
            setTextColor(ContextCompat.getColor(context, R.color.oneui_text_primary))
            isChecked = tgPrefs.isAlertEnabled(TelegramSecurePrefs.ALERT_SMS, true)
        }
        val cbBatt = CheckBox(context).apply {
            text = context.getString(R.string.tw_tg_alert_battery)
            setTextColor(ContextCompat.getColor(context, R.color.oneui_text_primary))
            isChecked = tgPrefs.isAlertEnabled(TelegramSecurePrefs.ALERT_BATTERY, true)
        }
        val cbBoot = CheckBox(context).apply {
            text = context.getString(R.string.tw_tg_alert_boot)
            setTextColor(ContextCompat.getColor(context, R.color.oneui_text_primary))
            isChecked = tgPrefs.isAlertEnabled(TelegramSecurePrefs.ALERT_BOOT, true)
        }
        form.addView(alertsHeader)
        form.addView(cbSms)
        form.addView(cbBatt)
        form.addView(cbBoot)

        AlertDialog.Builder(context)
            .setTitle(R.string.tw_tg_dialog_title)
            .setView(form)
            .setPositiveButton(R.string.action_save) { _, _ ->
                tgPrefs.setBotToken(etToken.text?.toString().orEmpty())
                tgPrefs.setAllowedChatId(etChat.text?.toString().orEmpty())
                tgPrefs.setAlertEnabled(TelegramSecurePrefs.ALERT_SMS, cbSms.isChecked)
                tgPrefs.setAlertEnabled(TelegramSecurePrefs.ALERT_BATTERY, cbBatt.isChecked)
                tgPrefs.setAlertEnabled(TelegramSecurePrefs.ALERT_BOOT, cbBoot.isChecked)
                Toast.makeText(context, R.string.tw_tg_saved, Toast.LENGTH_SHORT).show()
                scope.launch { refresh() }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmPower(actionKey: String, titleRes: Int) {
        val label = context.getString(titleRes)
        AlertDialog.Builder(context)
            .setTitle(label)
            .setMessage(context.getString(R.string.tw_confirm_power, label))
            .setPositiveButton(R.string.action_ok) { _, _ ->
                scope.launch {
                    if (actionKey == "reboot" || actionKey == "shutdown") {
                        TelegramBotService.notifyPowerActionSync(context, isReboot = (actionKey == "reboot"))
                    }
                    withContext(Dispatchers.IO) { RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf(actionKey), 6000) }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    suspend fun refresh(forceGeo: Boolean = false) {
        val geoCached = withContext(Dispatchers.IO) {
            NetworkGeoRepository.getCachedOrTriggerRefresh(force = forceGeo) { updated ->
                scope.launch(Dispatchers.Main) { renderGeoCard(updated) }
            }
        }
        renderGeoCard(geoCached)
        val s = withContext(Dispatchers.IO) { loadSnapshot() }
        render(s)
    }

    private fun renderGeoCard(geo: NetworkIpGeoInfo) {
        val v4 = geo.publicIpv4 ?: geo.localIpv4 ?: "--"
        val v6 = geo.effectiveIpv6() ?: "--"
        binding.tvTwNetIps.text = "IPv4: $v4\nIPv6: $v6"
        binding.tvTwNetGeo.text = "GeoIP: ${geo.formatGeoCompact() ?: "--"}"
    }

    private suspend fun loadSnapshot(): TweaksSnapshot {
        val ips = readIps()
        val dohCfg = DohAdblockController.loadConfig(context)
        val dohStats = DohAdblockController.getStats()
        val privateDns = DohAdblockController.readSystemPrivateDns(context)
        val cSnap = chargeEngine.readSnapshot()
        val cCfg = chargeEngine.loadConfig()
        val usbState = usbCtrl.currentUsbState().ifBlank { "--" }
        val adbPort = RootBridge.exec(StructuredCommands.CMD_GETPROP, arrayOf("service.adb.tcp.port"), 3000)?.stdout?.trim().orEmpty()
        val adbOn = adbPort == "5555"
        val wifiIp = ips["wlan0"] ?: ips["swlan0"]

        return TweaksSnapshot(
            dohCfg = dohCfg,
            dohStats = dohStats,
            privateDns = privateDns,
            chargeSnap = cSnap,
            chargeCfg = cCfg,
            usbState = usbState,
            adbWifiOn = adbOn,
            adbWifiAddr = if (adbOn) "${wifiIp ?: "0.0.0.0"}:5555" else null,
            modules = loadKsuModules()
        )
    }

    private fun render(s: TweaksSnapshot) {
        updatingUi = true
        try {
            // DoH AdBlock
            binding.switchAdblock.isChecked = s.dohCfg.enabled
            binding.switchAdblockDot.isChecked = s.dohCfg.blockDot853
            val pdnsPart = if (!s.privateDns.isNullOrBlank()) {
                context.getString(R.string.tw_adblock_pdns_kept, s.privateDns)
            } else {
                context.getString(R.string.tw_adblock_pdns_none)
            }
            binding.tvAdblockNote.text = if (s.dohCfg.enabled) {
                context.getString(
                    R.string.tw_adblock_running_fmt,
                    s.dohCfg.shortLabel(),
                    s.dohStats.totalQueries,
                    s.dohStats.blockedCount,
                    s.dohStats.cacheHits,
                    pdnsPart
                )
            } else {
                context.getString(R.string.tw_adblock_idle_fmt, s.dohCfg.shortLabel(), pdnsPart)
            }
            if (s.dohCfg.enabled && !s.dohStats.lastError.isNullOrBlank()) {
                binding.tvAdblockWarn.visibility = View.VISIBLE
                binding.tvAdblockWarn.text = context.getString(
                    R.string.tw_adblock_fallback_warn,
                    s.dohStats.lastError,
                    s.dohStats.fallbackCount
                )
            } else {
                binding.tvAdblockWarn.visibility = View.GONE
            }

            // USB Tethering
            binding.switchAutoUsb.isChecked = usbCtrl.isAutoRndisEnabled()
            binding.tvUsbState.text = context.getString(R.string.tw_usb_sub, s.usbState)

            // Charging & Thermal
            binding.tvChargeStatus.text = "Pin ${s.chargeSnap.soc ?: "--"}% · ${s.chargeSnap.status}"
            binding.tvChargeTemps.text = "Batt ${s.chargeSnap.battTempC ?: "--"}°C · IC ${s.chargeSnap.chgTempC ?: "--"}°C"
            binding.tvChargeBadge.text = context.getString(
                if (s.chargeSnap.slateModeActive) R.string.tw_charge_slate_paused else R.string.tw_charge_slate_on
            )
            binding.tvChargeBadge.setBackgroundResource(if (s.chargeSnap.slateModeActive) R.drawable.bg_badge_warn else R.drawable.bg_badge_ok)
            binding.tvChargeBadge.setTextColor(
                ContextCompat.getColor(context, if (s.chargeSnap.slateModeActive) R.color.oneui_warning_text else R.color.signal_excellent)
            )
            binding.tvCutoffTitle.text = context.getString(R.string.tw_cutoff_title, s.chargeCfg.stopPct, s.chargeCfg.resumePct)
            binding.tvStoreModeWarn.visibility = if (s.chargeSnap.storeModeLatchedWarning) View.VISIBLE else View.GONE
            binding.switchChargeCutoff.isChecked = s.chargeCfg.cutoffEnabled
            binding.switchThermalGuard.isChecked = s.chargeCfg.thermalGuardEnabled

            // Telegram Bot
            renderTelegramCard()

            // ADB Wi-Fi
            binding.switchAdbWifi.isChecked = s.adbWifiOn
            binding.tvAdbWifiAddr.text = s.adbWifiAddr ?: context.getString(R.string.tw_adb_wifi_off)
            binding.tvAdbWifiAddr.setTextColor(
                ContextCompat.getColor(context, if (s.adbWifiOn) R.color.oneui_accent else R.color.oneui_text_secondary)
            )
            renderModules(s.modules)
        } finally {
            updatingUi = false
        }
    }

    private fun renderTelegramCard() {
        val prev = updatingUi
        updatingUi = true
        try {
            val enabled = tgPrefs.isEnabled()
            val modeLabel = context.getString(
                if (tgPrefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) R.string.tw_tg_mode_two_way else R.string.tw_tg_mode_push
            )
            binding.switchTgEnabled.isChecked = enabled
            binding.tvTgStatus.text = if (enabled) context.getString(R.string.tw_tg_active, modeLabel) else context.getString(R.string.tw_tg_disabled)
            binding.btnTgMode.text = modeLabel
        } finally {
            updatingUi = prev
        }
    }

    private fun loadKsuModules(): List<KsuModuleInfo> {
        val api = RootBridge.api ?: return emptyList()
        val dirs = runCatching { api.listDir("/data/adb/modules") }.getOrDefault(emptyList()).filter { it.isDir }
        return dirs.mapNotNull { entry ->
            val propText = RootBridge.readSysNode("${entry.path}/module.prop")
            if (propText.isBlank()) return@mapNotNull null
            val map = propText.lineSequence().mapNotNull { line ->
                val eq = line.indexOf('=')
                if (eq > 0) line.substring(0, eq).trim() to line.substring(eq + 1).trim() else null
            }.toMap()
            val disabled = runCatching { api.statEntry("${entry.path}/disable") != null }.getOrDefault(false)
            KsuModuleInfo(map["id"] ?: entry.name, map["name"] ?: entry.name, map["version"] ?: "", entry.path, disabled)
        }
    }

    private fun renderModules(modules: List<KsuModuleInfo>) {
        val c = binding.ksuModulesContainer
        c.removeAllViews()
        val dp = context.resources.displayMetrics.density
        val textPrimary = ContextCompat.getColor(context, R.color.oneui_text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.oneui_text_secondary)
        val divider = ContextCompat.getColor(context, R.color.oneui_divider)
        if (modules.isEmpty()) {
            c.addView(TextView(context).apply { text = "--"; setTextColor(textSecondary); setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt()) })
            return
        }
        modules.forEachIndexed { i, mod ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt()) }
            val left = LinearLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                orientation = LinearLayout.VERTICAL
                setOnClickListener { showModuleLog(mod) }
            }
            left.addView(TextView(context).apply { text = mod.name; setTextColor(textPrimary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            left.addView(TextView(context).apply { text = "${mod.id} · ${mod.version}"; setTextColor(textSecondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f) })
            val sw = MaterialSwitch(context, null, com.google.android.material.R.attr.materialSwitchStyle).apply {
                isChecked = !mod.disabled
                setOnClickListener {
                    val wantEnable = isChecked
                    if (!wantEnable && mod.id in criticalModules) {
                        isChecked = true
                        AlertDialog.Builder(context)
                            .setTitle(mod.name)
                            .setMessage(context.getString(R.string.tw_modules_critical_warn, mod.id))
                            .setPositiveButton(R.string.action_ok) { _, _ -> toggleModule(mod, false) }
                            .setNegativeButton(R.string.action_cancel, null)
                            .show()
                    } else toggleModule(mod, wantEnable)
                }
            }
            row.addView(left); row.addView(sw); c.addView(row)
            if (i < modules.lastIndex) c.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1)); setBackgroundColor(divider) })
        }
    }

    private fun toggleModule(mod: KsuModuleInfo, enable: Boolean) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val disableFlag = "${mod.path}/disable"
                if (enable) RootBridge.api?.deleteRecursive(disableFlag)
                else RootBridge.fsManager?.getFile(disableFlag)?.newOutputStream()?.use { it.write(ByteArray(0)) }
            }
            Toast.makeText(context, context.getString(R.string.tw_modules_toggle_done, mod.id), Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun showModuleLog(mod: KsuModuleInfo) {
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                val hit = listOf("${mod.path}/service.log", "${mod.path}/run.log", "/data/adb/scr01_sms_receive_state/run.log")
                    .firstOrNull { p -> (p != "/data/adb/scr01_sms_receive_state/run.log" || mod.id == "scr01_sms_receive") && RootBridge.readSysNode(p).isNotBlank() }
                if (hit != null) RootBridge.readSysNode(hit).lineSequence().toList().takeLast(60).joinToString("\n")
                else context.getString(R.string.tw_modules_no_log)
            }
            AlertDialog.Builder(context).setTitle("${mod.id} log").setMessage(content).setPositiveButton(R.string.action_close, null).show()
        }
    }

    private fun readIps(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ipv4 = iface.inetAddresses.toList().firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }?.hostAddress ?: continue
                map[iface.name] = ipv4
            }
        }
        return map
    }

    private data class KsuModuleInfo(val id: String, val name: String, val version: String, val path: String, val disabled: Boolean)
    private data class TweaksSnapshot(
        val dohCfg: DohConfig,
        val dohStats: DohRuntimeStats,
        val privateDns: String?,
        val chargeSnap: ChargingSnapshot,
        val chargeCfg: ChargingConfig,
        val usbState: String,
        val adbWifiOn: Boolean,
        val adbWifiAddr: String?,
        val modules: List<KsuModuleInfo>
    )

    companion object {
        const val NETTOOL_PKG = "com.scr01.nettool"
    }
}
