package com.scr01.utilities.telegram

import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.scr01.utilities.files.RootFileEngine
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.hardware.HardwareRepository
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.service.GuardForegroundService
import com.scr01.utilities.sms.SmsRepository
import com.scr01.utilities.tweaks.AdblockModuleController
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.ClientRegistryStore
import com.scr01.utilities.tweaks.DataUsageEngine
import com.scr01.utilities.tweaks.HotspotFirewallEngine
import com.scr01.utilities.tweaks.SoftApController
import com.scr01.utilities.tweaks.TtlStatusReader
import com.scr01.utilities.tweaks.TweaksPageController
import com.scr01.utilities.tweaks.UsbTetheringController
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.util.Locale

class TelegramCommandRouter(
    private val context: Context,
    private val api: TelegramApiClient,
    private val prefs: TelegramSecurePrefs,
    private val audit: TelegramAuditLogger,
    private val confirmStore: TelegramConfirmStore = TelegramConfirmStore()
) {
    private val appCtx = context.applicationContext

    suspend fun handleUpdate(update: JSONObject) {
        val allowed = prefs.getAllowedChatId()
        if (allowed.isEmpty()) return

        // Handle Inline Keyboard callback
        update.optJSONObject("callback_query")?.let { cb ->
            val fromChatId = cb.optJSONObject("message")?.optJSONObject("chat")?.optLong("id")?.toString().orEmpty()
            if (fromChatId != allowed) return // silent drop
            val cbId = cb.optString("id")
            val data = cb.optString("data")
            api.answerCallback(cbId, "OK")
            when {
                data.startsWith("confirm:") -> {
                    val nonce = data.removePrefix("confirm:")
                    val pending = confirmStore.consume(nonce)
                    if (pending == null) {
                        api.sendMessage(allowed, "Confirmation expired or invalid.")
                    } else {
                        audit.log("CONFIRM_EXEC", pending.description)
                        val result = pending.action()
                        api.sendMessage(allowed, result)
                    }
                }
                data.startsWith("cancel:") -> {
                    confirmStore.cancel(data.removePrefix("cancel:"))
                    api.sendMessage(allowed, "Cancelled.")
                }
                data.startsWith("cmd:") -> {
                    dispatchCommand(allowed, data.removePrefix("cmd:"))
                }
            }
            return
        }

        val msg = update.optJSONObject("message") ?: return
        val chatId = msg.optJSONObject("chat")?.optLong("id")?.toString().orEmpty()
        if (chatId != allowed) return // silent drop — zero leakage!

        // Handle Document Upload -> /sdcard/Download/SCR01_Telegram/
        msg.optJSONObject("document")?.let { doc ->
            val fileId = doc.optString("file_id")
            val rawName = doc.optString("file_name", "upload.bin")
            val safeName = sanitizeFilename(rawName)
            val destDir = File("/sdcard/Download/SCR01_Telegram")
            if (!PathSafetyGuard.hasEnoughDataSpace(TelegramApiClient.MAX_FILE_BYTES)) {
                api.sendMessage(allowed, "Blocked: < 1 GB free on /data.")
                return
            }
            destDir.mkdirs()
            val target = File(destDir, safeName)
            audit.log("UPLOAD", safeName)
            val res = api.downloadTelegramFile(fileId, target)
            res.onSuccess { bytes ->
                api.sendMessage(allowed, "Saved ${HardwareParsers.formatBytes(bytes)} → ${target.absolutePath}")
            }.onFailure {
                api.sendMessage(allowed, "Upload failed: ${it.message}")
            }
            return
        }

        val text = msg.optString("text").trim()
        if (text.isNotEmpty()) {
            dispatchCommand(allowed, text)
        }
    }

    private suspend fun dispatchCommand(chatId: String, raw: String) {
        val parts = raw.trim().split(Regex("\\s+"))
        val cmd = parts.firstOrNull()?.lowercase(Locale.US)?.substringBefore('@') ?: return

        // Hard-banned free-shell commands
        if (cmd in BANNED_COMMANDS) {
            audit.log("BLOCKED_CMD", cmd)
            api.sendMessage(chatId, "Forbidden: raw shell execution is permanently disabled for safety.")
            return
        }

        when (cmd) {
            "/menu", "/start" -> {
                api.sendMessage(
                    chatId,
                    "SCR01 Utilities Control Panel\n\nRead: /status /hw /net /wifi /clients /data /sms /modules /ls <path> /get <file> /log\nControl: /ttl /send /data limit /wifi on|off|config /mobile on|off /reconnect /rename /trust /block /unblock /charge /thermal /adblock /usb /adb /mod /wake /sleep /restart ui /reboot",
                    TelegramApiClient.buildMainMenuKeyboard()
                )
            }
            "/status" -> {
                val cSnap = ChargingThermalEngine(appCtx).readSnapshot()
                val dSnap = DataUsageEngine(appCtx).readSnapshot()
                val ttl = RootBridge.readSysNode("/proc/sys/net/ipv4/ip_default_ttl").ifBlank { "--" }
                val rootStr = if (RootBridge.isConnected()) "OK (uid=0)" else "WAITING"
                api.sendMessage(
                    chatId,
                    "SCR01 Status\nRoot: $rootStr\nBattery: ${cSnap.soc ?: "--"}% (${cSnap.status})\nTemp: batt=${cSnap.battTempC ?: "--"}°C chg=${cSnap.chgTempC ?: "--"}°C\nData Cycle: ${HardwareParsers.formatBytes(dSnap.cycleBytes)} / ${HardwareParsers.formatBytes(dSnap.limitBytes)}\nTTL sysctl: $ttl"
                )
            }
            "/hw" -> {
                val snap = HardwareRepository(appCtx).readSnapshot()
                val lines = snap.cardsByTab.values.flatten().take(3).flatMap { c ->
                    listOf("[${c.title}]") + c.rows.take(8).map { "${it.label}: ${it.value}" }
                }
                api.sendMessage(chatId, lines.joinToString("\n"))
            }
            "/net" -> {
                val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                val op = runCatching { tm.networkOperatorName }.getOrDefault("--")
                val ttlStatus = TtlStatusReader.read()
                api.sendMessage(chatId, "Network\nOperator: $op\nTTL: ${ttlStatus.detailLabel}")
            }
            "/wifi" -> handleWifi(chatId, parts)
            "/clients" -> {
                val sta = RootBridge.exec(StructuredCommands.CMD_HOSTAPD_ALL_STA, timeoutMs = 4000)?.stdout.orEmpty()
                val reg = ClientRegistryStore(appCtx)
                val blocked = HotspotFirewallEngine.listBlockedMacs()
                val list = HardwareParsers.parseHostapdAllSta(sta)
                if (list.isEmpty()) {
                    api.sendMessage(chatId, "No connected clients on swlan0.")
                } else {
                    val body = list.joinToString("\n") { m ->
                        val mac = m["mac"].orEmpty()
                        val flag = buildString {
                            if (reg.isTrusted(mac)) append(" [T]")
                            if (mac in blocked) append(" [BLOCKED]")
                        }
                        "• ${reg.displayName(mac)} ($mac) RSSI ${m["signal"] ?: "--"}$flag"
                    }
                    api.sendMessage(chatId, "Clients (${list.size}):\n$body")
                }
            }
            "/data" -> handleData(chatId, parts)
            "/sms" -> {
                val threads = SmsRepository(appCtx).loadThreads().take(8)
                if (threads.isEmpty()) api.sendMessage(chatId, "No SMS messages.")
                else api.sendMessage(chatId, threads.joinToString("\n\n") { "${it.address}: ${it.snippet.take(120)}" })
            }
            "/send" -> {
                if (parts.size < 3) {
                    api.sendMessage(chatId, "Usage: /send <number> <message>")
                    return
                }
                val num = parts[1]
                val body = parts.drop(2).joinToString(" ")
                askConfirm(chatId, "Send SMS to $num:\n$body") {
                    val r = SmsRepository(appCtx).sendSms(num, body)
                    if (r.isSuccess) "SMS sent to $num." else "SMS failed: ${r.exceptionOrNull()?.message}"
                }
            }
            "/ttl" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                val spec = when (arg) {
                    "off" -> false to 64
                    "64" -> true to 64
                    "65" -> true to 65
                    "128" -> true to 128
                    else -> {
                        api.sendMessage(chatId, "Usage: /ttl <64|65|128|off>")
                        return
                    }
                }
                askConfirm(chatId, "Set TTL to ${arg.uppercase(Locale.US)}?") {
                    val intent = Intent(TweaksPageController.ACTION_SET_TTL).apply {
                        setPackage(TweaksPageController.NETTOOL_PKG)
                        putExtra("enabled", spec.first)
                        putExtra("ttl_value", spec.second)
                        putExtra("silent", true)
                    }
                    appCtx.sendBroadcast(intent)
                    delay(2_200L)
                    val verified = TtlStatusReader.read()
                    "TTL applied ($arg) → ${verified.detailLabel}"
                }
            }
            "/mobile" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                when (arg) {
                    "on" -> {
                        audit.log("MOBILE_ON")
                        api.sendMessage(chatId, if (SoftApController.setMobileData(true)) "Mobile data ON." else "Failed.")
                    }
                    "off" -> askConfirm(chatId, "Turn OFF mobile data? (May cut Telegram access!)") {
                        if (SoftApController.setMobileData(false)) "Mobile data OFF." else "Failed."
                    }
                    else -> api.sendMessage(chatId, "Usage: /mobile on|off")
                }
            }
            "/reconnect" -> askConfirm(chatId, "Reconnect mobile data? (Auto re-enables after 10s failsafe)") {
                SoftApController.safeReconnect(10)
                "Reconnecting mobile data (auto ON in 10s)."
            }
            "/rename" -> {
                if (parts.size < 3) { api.sendMessage(chatId, "Usage: /rename <MAC> <alias>"); return }
                val mac = parts[1]
                val alias = parts.drop(2).joinToString(" ")
                val ok = ClientRegistryStore(appCtx).setAlias(mac, alias)
                audit.log("RENAME_MAC", "$mac -> $alias")
                api.sendMessage(chatId, if (ok) "Renamed $mac → $alias" else "Invalid MAC.")
            }
            "/trust" -> {
                val mac = parts.getOrNull(1).orEmpty()
                val ok = ClientRegistryStore(appCtx).setTrusted(mac, true)
                audit.log("TRUST_MAC", mac)
                api.sendMessage(chatId, if (ok) "Trusted $mac" else "Invalid MAC.")
            }
            "/block" -> {
                val mac = parts.getOrNull(1).orEmpty()
                askConfirm(chatId, "Block client $mac on SCR01_BLOCK?") {
                    if (HotspotFirewallEngine.blockMac(mac)) "Blocked $mac." else "Block failed (invalid MAC or root error)."
                }
            }
            "/unblock" -> {
                val mac = parts.getOrNull(1).orEmpty()
                audit.log("UNBLOCK_MAC", mac)
                api.sendMessage(chatId, if (HotspotFirewallEngine.unblockMac(mac)) "Unblocked $mac." else "Failed.")
            }
            "/charge" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                if (arg !in setOf("on", "off", "auto")) { api.sendMessage(chatId, "Usage: /charge on|off|auto"); return }
                askConfirm(chatId, "Set charging mode to $arg?") {
                    val ce = ChargingThermalEngine(appCtx)
                    val ok = when (arg) {
                        "on" -> ce.setManualPause(false)
                        "off" -> ce.setManualPause(true)
                        else -> ce.setAutoMode()
                    }
                    GuardForegroundService.syncRunning(appCtx)
                    if (ok) "Charging mode set to $arg." else "Rejected (check <20% fail-safe or root)."
                }
            }
            "/thermal" -> {
                val snap = ChargingThermalEngine(appCtx).readSnapshot()
                api.sendMessage(chatId, "Thermal\nBattery: ${snap.battTempC ?: "--"}°C\nCharger IC: ${snap.chgTempC ?: "--"}°C\nSlate paused: ${snap.slateModeActive}\nLast: ${snap.lastReason}")
            }
            "/adblock" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                when (arg) {
                    "on" -> {
                        audit.log("ADBLOCK_ON")
                        val r = AdblockModuleController.updateAndEnable(true)
                        api.sendMessage(chatId, r.fold({ "AdBlock ON ($it rules)." }, { "Failed: ${it.message}" }))
                    }
                    "off" -> {
                        audit.log("ADBLOCK_OFF")
                        val r = AdblockModuleController.disable()
                        api.sendMessage(chatId, r.fold({ "AdBlock OFF." }, { "Failed: ${it.message}" }))
                    }
                    else -> api.sendMessage(chatId, "Usage: /adblock on|off")
                }
            }
            "/usb" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                val ctrl = UsbTetheringController(appCtx)
                when (arg) {
                    "rndis" -> {
                        audit.log("USB_RNDIS")
                        api.sendMessage(chatId, ctrl.setRndis(true).fold({ "USB: $it" }, { "Failed: ${it.message}" }))
                    }
                    "default" -> {
                        audit.log("USB_DEFAULT")
                        api.sendMessage(chatId, ctrl.setRndis(false).fold({ "USB: $it" }, { "Failed: ${it.message}" }))
                    }
                    else -> api.sendMessage(chatId, "Usage: /usb rndis|default")
                }
            }
            "/adb" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                when (arg) {
                    "on" -> {
                        audit.log("ADB_WIFI_ON")
                        RootBridge.exec(StructuredCommands.CMD_ADB_WIFI_SET, arrayOf("1"), 5000)
                        api.sendMessage(chatId, "ADB over Wi-Fi ON (port 5555).")
                    }
                    "off" -> {
                        audit.log("ADB_WIFI_OFF")
                        RootBridge.exec(StructuredCommands.CMD_ADB_WIFI_SET, arrayOf("0"), 5000)
                        api.sendMessage(chatId, "ADB over Wi-Fi OFF.")
                    }
                    else -> api.sendMessage(chatId, "Usage: /adb on|off")
                }
            }
            "/modules" -> {
                val dirs = RootBridge.api?.listDir("/data/adb/modules")?.filter { it.isDir }.orEmpty()
                val lines = dirs.map {
                    val dis = RootBridge.api?.statEntry("${it.path}/disable") != null
                    "• ${it.name}: ${if (dis) "DISABLED" else "ENABLED"}"
                }
                api.sendMessage(chatId, if (lines.isEmpty()) "No modules found." else lines.joinToString("\n"))
            }
            "/mod" -> {
                val action = parts.getOrNull(1)?.lowercase(Locale.US)
                val modId = parts.getOrNull(2).orEmpty()
                if (action !in setOf("enable", "disable") || !modId.matches(Regex("^[a-zA-Z0-9._-]+$"))) {
                    api.sendMessage(chatId, "Usage: /mod enable|disable <module_id>")
                    return
                }
                val disableFlag = "/data/adb/modules/$modId/disable"
                if (action == "disable") {
                    askConfirm(chatId, "Disable module $modId? (Reboot required)") {
                        val fs = RootBridge.fsManager ?: return@askConfirm "Root NIO unavailable."
                        fs.getFile(disableFlag).newOutputStream().use { it.write(ByteArray(0)) }
                        "Disabled $modId. Reboot to apply."
                    }
                } else {
                    audit.log("MOD_ENABLE", modId)
                    RootBridge.api?.deleteRecursive(disableFlag)
                    api.sendMessage(chatId, "Enabled $modId. Reboot to apply.")
                }
            }
            "/ls" -> {
                val path = PathSafetyGuard.normalize(parts.getOrNull(1) ?: "/sdcard")
                val res = RootFileEngine().listDirectory(path)
                when (res) {
                    is com.scr01.utilities.files.FileOpResult.Ok -> {
                        val text = res.value.take(40).joinToString("\n") {
                            "${if (it.isDir) "[D]" else "[F]"} ${it.name} (${HardwareParsers.formatBytes(it.size)})"
                        }
                        api.sendMessage(chatId, "$path:\n$text".ifEmpty { "(empty)" })
                    }
                    is com.scr01.utilities.files.FileOpResult.Err -> api.sendMessage(chatId, "Error: ${res.message}")
                }
            }
            "/get" -> {
                val path = PathSafetyGuard.normalize(parts.drop(1).joinToString(" "))
                if (path.isEmpty() || PathSafetyGuard.isHardBlockedForWrite(path)) {
                    api.sendMessage(chatId, "Blocked or invalid path.")
                    return
                }
                val f = File(path)
                if (!f.exists() || !f.canRead() || f.isDirectory) {
                    api.sendMessage(chatId, "File unreadable directly or is a directory.")
                    return
                }
                if (f.length() > TelegramApiClient.MAX_FILE_BYTES) {
                    api.sendMessage(chatId, "File exceeds 20 MB limit.")
                    return
                }
                audit.log("GET_FILE", path)
                api.sendDocument(chatId, f, path).onFailure {
                    api.sendMessage(chatId, "Failed: ${it.message}")
                }
            }
            "/log" -> api.sendMessage(chatId, audit.readTail(25))
            "/wake" -> {
                audit.log("SCREEN_WAKE")
                RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("224"), 4000)
                api.sendMessage(chatId, "Screen woken (KEYCODE_WAKEUP).")
            }
            "/sleep" -> {
                audit.log("SCREEN_SLEEP")
                RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("223"), 4000)
                api.sendMessage(chatId, "Screen turned off (KEYCODE_SLEEP).")
            }
            "/restart" -> {
                if (parts.getOrNull(1)?.lowercase(Locale.US) == "ui") {
                    askConfirm(chatId, "Restart SystemUI?") {
                        RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf("restart_sysui"), 5000)
                        "Restarting SystemUI."
                    }
                } else {
                    api.sendMessage(chatId, "Usage: /restart ui")
                }
            }
            "/reboot" -> askConfirm(chatId, "Reboot SCR01?") {
                RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf("reboot"), 5000)
                "Rebooting…"
            }
            else -> api.sendMessage(chatId, "Unknown command. Send /menu.")
        }
    }

    private suspend fun handleWifi(chatId: String, parts: List<String>) {
        when (parts.getOrNull(1)?.lowercase(Locale.US)) {
            null -> {
                val st = SoftApController.readState()
                api.sendMessage(chatId, "SoftAP (swlan0)\nActive: ${st.active}\nSSID: ${st.ssid}\nBand: ${st.bandLabel}")
            }
            "config" -> {
                if (parts.size < 4) { api.sendMessage(chatId, "Usage: /wifi config <SSID> <passphrase>"); return }
                val ssid = parts[2]
                val pass = parts.drop(3).joinToString(" ")
                askConfirm(chatId, "Change Hotspot SSID to '$ssid'? (Preserves band/channel)") {
                    SoftApController.updateSsidAndPassword(appCtx, ssid, pass)
                        .fold({ it }, { "Failed: ${it.message}" })
                }
            }
            else -> api.sendMessage(chatId, "Use /wifi or /wifi config <SSID> <pass>.")
        }
    }

    private suspend fun handleData(chatId: String, parts: List<String>) {
        val engine = DataUsageEngine(appCtx)
        if (parts.getOrNull(1)?.lowercase(Locale.US) == "limit" && parts.size >= 4) {
            val gb = parts[2].toDoubleOrNull()
            val day = parts[3].toIntOrNull()
            if (gb == null || day == null || gb < 1 || day !in 1..28) {
                api.sendMessage(chatId, "Usage: /data limit <GB> <reset_day 1..28>")
                return
            }
            engine.saveConfig(engine.loadConfig().copy(limitGb = gb, resetDay = day))
            engine.syncLimitToMhsHome(gb)
            audit.log("DATA_LIMIT", "$gb GB reset day $day")
            api.sendMessage(chatId, "Updated limit: $gb GB, reset day $day.")
            return
        }
        val s = engine.readSnapshot()
        api.sendMessage(
            chatId,
            "Data Usage (${s.cycleKey})\nToday: ${HardwareParsers.formatBytes(s.todayBytes)}\nCycle: ${HardwareParsers.formatBytes(s.cycleBytes)} / ${HardwareParsers.formatBytes(s.limitBytes)} (${"%.1f".format(s.usagePct)}%)\nSpeed: ↓${HardwareParsers.formatBytes(s.rxBytesPerSec)}/s ↑${HardwareParsers.formatBytes(s.txBytesPerSec)}/s"
        )
    }

    private fun askConfirm(chatId: String, desc: String, action: suspend () -> String) {
        val pending = confirmStore.create(desc, action = action)
        api.sendMessage(chatId, "⚠️ Confirm action:\n$desc", TelegramApiClient.buildConfirmKeyboard(pending.nonce))
    }

    companion object {
        val BANNED_COMMANDS = setOf("/sh", "/shell", "/exec", "/bash", "/su", "/cmd")

        fun sanitizeFilename(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('.')
            return base.ifEmpty { "upload.bin" }.take(80)
        }
    }
}
