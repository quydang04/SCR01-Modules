package com.scr01.utilities.tweaks

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.telephony.TelephonyManager
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.scr01.utilities.R
import com.scr01.utilities.databinding.PageTweaksBinding
import com.scr01.utilities.hardware.HardwareParsers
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
import java.util.Locale

class TweaksPageController(
    private val context: Context,
    private val binding: PageTweaksBinding,
    private val scope: LifecycleCoroutineScope
) {
    private enum class TweaksFilter { ALL, NET, POWER, TG, SYS }

    private var updatingUi = false
    private var selectedFilter = TweaksFilter.ALL
    private val criticalModules = setOf("meta-overlayfs", "scr01_scroot_menu")
    private val dataEngine = DataUsageEngine(context)
    private val chargeEngine = ChargingThermalEngine(context)
    private val clientRegistry = ClientRegistryStore(context)
    private val usbCtrl = UsbTetheringController(context)
    private val tgPrefs = TelegramSecurePrefs(context)
    private val tgAudit = TelegramAuditLogger(context)

    init {
        // Quick Category Filter Chips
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

        // TTL IPC
        binding.btnTtlOff.setOnClickListener { sendTtlCommand(false, 64) }
        binding.btnTtl64.setOnClickListener { sendTtlCommand(true, 64) }
        binding.btnTtl65.setOnClickListener { sendTtlCommand(true, 65) }
        binding.btnTtl128.setOnClickListener { sendTtlCommand(true, 128) }
        binding.btnOpenNettool.setOnClickListener {
            context.packageManager.getLaunchIntentForPackage(NETTOOL_PKG)?.let { context.startActivity(it) }
                ?: Toast.makeText(context, R.string.tw_ttl_nettool_missing, Toast.LENGTH_SHORT).show()
        }
        binding.btnSafeReconnect.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle(R.string.tw_reconnect_confirm_title)
                .setMessage(R.string.tw_reconnect_confirm_body)
                .setPositiveButton(R.string.action_ok) { _, _ ->
                    scope.launch {
                        SoftApController.safeReconnect(10)
                        Toast.makeText(context, R.string.tw_reconnect_toast, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }

        // Data Usage
        binding.btnDataConfig.setOnClickListener { showDataLimitDialog() }

        // SoftAP & Firewall
        binding.btnSoftapConfig.setOnClickListener { showSoftApDialog() }
        binding.btnUnblockAll.setOnClickListener {
            scope.launch {
                HotspotFirewallEngine.flushAll()
                Toast.makeText(context, R.string.tw_unblock_all_done, Toast.LENGTH_SHORT).show()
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

        // Telegram Bot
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
            GuardForegroundService.syncRunning(context)
            scope.launch { refresh() }
        }
        binding.btnTgConfig.setOnClickListener { showTelegramConfigDialog() }
        binding.btnTgMode.setOnClickListener {
            val next = if (tgPrefs.getMode() == TelegramSecurePrefs.MODE_PUSH_ONLY) {
                TelegramSecurePrefs.MODE_TWO_WAY
            } else {
                TelegramSecurePrefs.MODE_PUSH_ONLY
            }
            tgPrefs.setMode(next)
            if (tgPrefs.isEnabled()) TelegramBotService.start(context)
            scope.launch { refresh() }
        }
        binding.btnTgLog.setOnClickListener {
            val raw = tgAudit.readTail(40)
            val display = if (raw.isBlank() || raw == "(no audit entries)") {
                context.getString(R.string.tw_tg_log_empty)
            } else raw
            AlertDialog.Builder(context)
                .setTitle(R.string.tw_btn_tg_log)
                .setMessage(display)
                .setPositiveButton(R.string.action_close, null)
                .show()
        }

        // Auto USB & AdBlock
        binding.switchAutoUsb.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            usbCtrl.setAutoRndisEnabled(checked)
            scope.launch {
                val res = usbCtrl.setRndis(checked)
                res.onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                refresh()
            }
        }
        binding.switchAdblock.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            scope.launch {
                val msg = if (checked) {
                    AdblockModuleController.updateAndEnable(true)
                        .fold({ context.getString(R.string.tw_adblock_on, it) }, { context.getString(R.string.files_error, it.message ?: "") })
                } else {
                    AdblockModuleController.disable()
                        .fold({ context.getString(R.string.tw_adblock_off) }, { context.getString(R.string.files_error, it.message ?: "") })
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                refresh()
            }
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

    private fun showDataLimitDialog() {
        val cfg = dataEngine.loadConfig()
        val gbStr = String.format(Locale.US, "%.0f", cfg.limitGb)
        val banner = context.getString(R.string.dialog_current_data, gbStr, cfg.resetDay)
        val form = OneUiInputBuilder.createForm(context, banner)
        val etGb = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.tw_data_hint_gb),
            hint = "150",
            initialValue = gbStr,
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val etDay = OneUiInputBuilder.addField(
            form = form,
            label = context.getString(R.string.tw_data_hint_day),
            hint = "1",
            initialValue = cfg.resetDay.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        AlertDialog.Builder(context)
            .setTitle(R.string.tw_data_dialog_title)
            .setView(form)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val gb = etGb.text?.toString()?.toDoubleOrNull() ?: return@setPositiveButton
                val day = etDay.text?.toString()?.toIntOrNull()?.coerceIn(1, 28) ?: return@setPositiveButton
                dataEngine.saveConfig(cfg.copy(limitGb = gb, resetDay = day))
                scope.launch {
                    dataEngine.syncLimitToMhsHome(gb)
                    refresh()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showSoftApDialog() {
        scope.launch {
            val st = SoftApController.readState()
            val curPass = withContext(Dispatchers.IO) { SoftApController.readCurrentPassphrase(context) }
            val curSsid = st.ssid.takeIf { it != "--" }.orEmpty()
            val banner = context.getString(R.string.dialog_current_softap, st.ssid, st.bandLabel)
            val form = OneUiInputBuilder.createForm(context, banner)
            val etSsid = OneUiInputBuilder.addField(
                form = form,
                label = context.getString(R.string.tw_softap_hint_ssid),
                hint = "Galaxy_5GMW",
                initialValue = curSsid,
                inputType = InputType.TYPE_CLASS_TEXT
            )
            val etPass = OneUiInputBuilder.addField(
                form = form,
                label = context.getString(R.string.tw_softap_hint_pass),
                hint = "••••••••",
                initialValue = curPass,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
            AlertDialog.Builder(context)
                .setTitle(R.string.tw_softap_dialog_title)
                .setView(form)
                .setPositiveButton(R.string.action_save) { _, _ ->
                    val res = SoftApController.updateSsidAndPassword(context, etSsid.text.toString(), etPass.text.toString())
                    Toast.makeText(context, res.fold({ it }, { it.message ?: "Failed" }), Toast.LENGTH_LONG).show()
                    scope.launch { refresh() }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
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
        AlertDialog.Builder(context)
            .setTitle(R.string.tw_tg_dialog_title)
            .setView(form)
            .setPositiveButton(R.string.action_save) { _, _ ->
                tgPrefs.setBotToken(etToken.text?.toString().orEmpty())
                tgPrefs.setAllowedChatId(etChat.text?.toString().orEmpty())
                Toast.makeText(context, R.string.tw_tg_saved, Toast.LENGTH_SHORT).show()
                scope.launch { refresh() }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun sendTtlCommand(enabled: Boolean, ttl: Int) {
        val installed = runCatching { context.packageManager.getPackageInfo(NETTOOL_PKG, 0) }.isSuccess
        if (!installed) {
            Toast.makeText(context, R.string.tw_ttl_nettool_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(ACTION_SET_TTL).apply {
            setPackage(NETTOOL_PKG)
            putExtra("enabled", enabled)
            putExtra("ttl_value", ttl)
            putExtra("silent", true)
        }
        context.sendBroadcast(intent)
        Toast.makeText(
            context,
            context.getString(R.string.tw_ttl_ipc_sent, if (enabled) "$ttl" else context.getString(R.string.tw_ttl_off)),
            Toast.LENGTH_SHORT
        ).show()
        scope.launch {
            delay(1_500L)
            refresh()
            delay(2_000L)
            refresh()
        }
    }

    private fun confirmPower(actionKey: String, titleRes: Int) {
        val label = context.getString(titleRes)
        AlertDialog.Builder(context)
            .setTitle(label)
            .setMessage(context.getString(R.string.tw_confirm_power, label))
            .setPositiveButton(R.string.action_ok) { _, _ ->
                scope.launch { withContext(Dispatchers.IO) { RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf(actionKey), 6000) } }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    suspend fun refresh() {
        val s = withContext(Dispatchers.IO) { loadSnapshot() }
        render(s)
    }

    private suspend fun loadSnapshot(): TweaksSnapshot {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val op = runCatching { tm.networkOperatorName }.getOrDefault("").ifBlank { "--" }
        val plmn = runCatching { tm.networkOperator }.getOrDefault("").ifBlank { "--" }
        val ips = readIps()
        val ttlStatus = TtlStatusReader.read()
        val dSnap = dataEngine.readSnapshot()
        val apState = SoftApController.readState()
        val blocked = HotspotFirewallEngine.listBlockedMacs()
        clientRegistry.reload()
        val staRaw = RootBridge.exec(StructuredCommands.CMD_HOSTAPD_ALL_STA, timeoutMs = 4000)?.stdout.orEmpty()
        val neighRaw = RootBridge.exec(StructuredCommands.CMD_IP_NEIGH_SWLAN0, timeoutMs = 3000)?.stdout.orEmpty()
        val macToIp = mutableMapOf<String, String>()
        neighRaw.lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            val ip = parts.getOrNull(0) ?: return@forEach
            val llIdx = parts.indexOf("lladdr")
            if (llIdx >= 0 && llIdx + 1 < parts.size) {
                val mac = parts[llIdx + 1].lowercase(Locale.US)
                if (!ip.startsWith("fe80")) macToIp[mac] = ip
            }
        }
        val clients = HardwareParsers.parseHostapdAllSta(staRaw).map { m ->
            val mac = m["mac"].orEmpty()
            HotspotClient(
                mac = mac,
                alias = clientRegistry.displayName(mac),
                trusted = clientRegistry.isTrusted(mac),
                blocked = mac in blocked,
                ip = macToIp[mac] ?: "--",
                rssi = m["signal"] ?: "--"
            )
        }
        val cSnap = chargeEngine.readSnapshot()
        val cCfg = chargeEngine.loadConfig()
        val usbState = usbCtrl.currentUsbState().ifBlank { "--" }
        val adblockOn = AdblockModuleController.isEnabled()
        val adblockNote = AdblockModuleController.privateDnsNote(context)
        val adbPort = RootBridge.exec(StructuredCommands.CMD_GETPROP, arrayOf("service.adb.tcp.port"), 3000)?.stdout?.trim().orEmpty()
        val adbOn = adbPort == "5555"
        val wifiIp = ips["wlan0"] ?: ips["swlan0"]

        return TweaksSnapshot(
            netSummary = "$op ($plmn) · rmnet0 ${ips["rmnet0"] ?: "--"}",
            ttlDesc = ttlStatus.detailLabel,
            ttlActive = ttlStatus.active,
            sysctlTtl = ttlStatus.sysctl.toIntOrNull(),
            dataSnap = dSnap,
            hotspotSummary = "SSID: ${apState.ssid} · ${apState.bandLabel} · swlan0 ${ips["swlan0"] ?: "--"}",
            clients = clients,
            chargeSnap = cSnap,
            chargeCfg = cCfg,
            usbState = usbState,
            adblockOn = adblockOn,
            adblockNote = adblockNote,
            adbWifiOn = adbOn,
            adbWifiAddr = if (adbOn) "${wifiIp ?: "0.0.0.0"}:5555" else null,
            modules = loadKsuModules()
        )
    }

    private fun render(s: TweaksSnapshot) {
        updatingUi = true
        try {
            binding.tvTwNetSummary.text = s.netSummary
            binding.tvTwTtlStatus.text = "TTL: ${s.ttlDesc}"
            binding.tvTwTtlBadge.text = if (s.ttlActive) "ON · ${s.sysctlTtl ?: "--"}" else context.getString(R.string.tw_ttl_off).uppercase(Locale.US)
            binding.tvTwTtlBadge.setBackgroundResource(if (s.ttlActive) R.drawable.bg_badge_ok else R.drawable.bg_oneui_chip)
            binding.tvTwTtlBadge.setTextColor(
                ContextCompat.getColor(context, if (s.ttlActive) R.color.signal_excellent else R.color.oneui_text_secondary)
            )
            styleTtlChip(binding.btnTtlOff, !s.ttlActive)
            styleTtlChip(binding.btnTtl64, s.ttlActive && s.sysctlTtl == 64)
            styleTtlChip(binding.btnTtl65, s.ttlActive && s.sysctlTtl == 65)
            styleTtlChip(binding.btnTtl128, s.ttlActive && s.sysctlTtl == 128)

            binding.tvDataCycle.text = context.getString(
                R.string.tw_data_cycle_fmt,
                s.dataSnap.cycleKey,
                HardwareParsers.formatBytes(s.dataSnap.cycleBytes),
                HardwareParsers.formatBytes(s.dataSnap.limitBytes),
                String.format(Locale.US, "%.1f%%", s.dataSnap.usagePct)
            )
            binding.pbDataUsage.progress = s.dataSnap.usagePct.toInt().coerceIn(0, 100)
            binding.tvDataTodayVal.text = HardwareParsers.formatBytes(s.dataSnap.todayBytes)
            binding.tvDataSpeedVal.text = "↓${HardwareParsers.formatBytes(s.dataSnap.rxBytesPerSec)}/s  ↑${HardwareParsers.formatBytes(s.dataSnap.txBytesPerSec)}/s"

            binding.tvHotspotInfo.text = s.hotspotSummary
            binding.tvClientsHeader.text = context.getString(R.string.tw_clients_header, s.clients.size)
            binding.tvClientsEmpty.visibility = if (s.clients.isEmpty()) View.VISIBLE else View.GONE
            renderClients(s.clients)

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

            val modeLabel = context.getString(
                if (tgPrefs.getMode() == TelegramSecurePrefs.MODE_TWO_WAY) R.string.tw_tg_mode_two_way else R.string.tw_tg_mode_push
            )
            binding.switchTgEnabled.isChecked = tgPrefs.isEnabled()
            binding.tvTgStatus.text = if (tgPrefs.isEnabled()) context.getString(R.string.tw_tg_active, modeLabel) else context.getString(R.string.tw_tg_disabled)
            binding.btnTgMode.text = modeLabel

            binding.switchAutoUsb.isChecked = usbCtrl.isAutoRndisEnabled()
            binding.tvUsbState.text = context.getString(R.string.tw_usb_sub, s.usbState)
            binding.switchAdblock.isChecked = s.adblockOn
            binding.tvAdblockNote.text = s.adblockNote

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

    private fun renderClients(clients: List<HotspotClient>) {
        val c = binding.clientsContainer
        c.removeAllViews()
        val dp = context.resources.displayMetrics.density
        val textPrimary = ContextCompat.getColor(context, R.color.oneui_text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.oneui_text_secondary)
        val divider = ContextCompat.getColor(context, R.color.oneui_divider)

        clients.forEachIndexed { i, cl ->
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
                setOnClickListener { showClientActionsDialog(cl) }
            }
            val tags = buildString {
                if (cl.trusted) append(" · ${context.getString(R.string.tw_client_trusted)}")
                if (cl.blocked) append(" · ${context.getString(R.string.tw_client_blocked)}")
            }
            box.addView(TextView(context).apply {
                text = "${cl.alias}$tags"
                setTextColor(if (cl.blocked) ContextCompat.getColor(context, R.color.oneui_error_text) else textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            box.addView(TextView(context).apply {
                text = "${cl.ip} · ${cl.mac} · RSSI ${cl.rssi} dBm"
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                fontFeatureSettings = "tnum"
            })
            c.addView(box)
            if (i < clients.lastIndex) {
                c.addView(View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1))
                    setBackgroundColor(divider)
                })
            }
        }
    }

    private fun showClientActionsDialog(cl: HotspotClient) {
        val trustLabel = context.getString(if (cl.trusted) R.string.tw_client_untrust else R.string.tw_client_mark_trust)
        val blockLabel = context.getString(if (cl.blocked) R.string.tw_client_unblock else R.string.tw_client_block)
        val opts = arrayOf(context.getString(R.string.tw_client_rename), trustLabel, blockLabel)
        AlertDialog.Builder(context)
            .setTitle(cl.alias)
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> {
                        val curName = if (cl.alias == cl.mac) context.getString(R.string.dialog_val_unset) else cl.alias
                        val banner = context.getString(R.string.dialog_current_client, cl.mac, curName)
                        val form = OneUiInputBuilder.createForm(context, banner)
                        val et = OneUiInputBuilder.addField(
                            form = form,
                            label = context.getString(R.string.tw_client_rename_hint),
                            hint = context.getString(R.string.tw_client_rename_hint),
                            initialValue = if (cl.alias == cl.mac) "" else cl.alias
                        )
                        AlertDialog.Builder(context)
                            .setTitle(R.string.tw_client_rename)
                            .setView(form)
                            .setPositiveButton(R.string.action_save) { _, _ ->
                                clientRegistry.setAlias(cl.mac, et.text?.toString().orEmpty())
                                scope.launch { refresh() }
                            }
                            .setNegativeButton(R.string.action_cancel, null)
                            .show()
                    }
                    1 -> {
                        clientRegistry.setTrusted(cl.mac, !cl.trusted)
                        scope.launch { refresh() }
                    }
                    2 -> scope.launch {
                        if (cl.blocked) HotspotFirewallEngine.unblockMac(cl.mac)
                        else HotspotFirewallEngine.blockMac(cl.mac)
                        refresh()
                    }
                }
            }
            .show()
    }

    private fun styleTtlChip(tv: TextView, active: Boolean) {
        tv.setBackgroundResource(if (active) R.drawable.bg_oneui_chip_active else R.drawable.bg_oneui_chip)
        tv.setTextColor(ContextCompat.getColor(context, if (active) R.color.oneui_accent else R.color.oneui_text_primary))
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

    private data class HotspotClient(val mac: String, val alias: String, val trusted: Boolean, val blocked: Boolean, val ip: String, val rssi: String)
    private data class KsuModuleInfo(val id: String, val name: String, val version: String, val path: String, val disabled: Boolean)
    private data class TweaksSnapshot(
        val netSummary: String,
        val ttlDesc: String,
        val ttlActive: Boolean,
        val sysctlTtl: Int?,
        val dataSnap: DataUsageSnapshot,
        val hotspotSummary: String,
        val clients: List<HotspotClient>,
        val chargeSnap: ChargingSnapshot,
        val chargeCfg: ChargingConfig,
        val usbState: String,
        val adblockOn: Boolean,
        val adblockNote: String,
        val adbWifiOn: Boolean,
        val adbWifiAddr: String?,
        val modules: List<KsuModuleInfo>
    )

    companion object {
        const val NETTOOL_PKG = "com.scr01.nettool"
        const val ACTION_SET_TTL = "com.scr01.nettool.ACTION_SET_TTL"
    }
}
