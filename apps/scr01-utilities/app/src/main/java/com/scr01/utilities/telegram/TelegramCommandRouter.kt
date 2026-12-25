package com.scr01.utilities.telegram

import android.content.Context
import android.telephony.TelephonyManager
import com.scr01.utilities.files.FileOpResult
import com.scr01.utilities.files.RootFileEngine
import com.scr01.utilities.hardware.HardwareParsers
import com.scr01.utilities.hardware.HardwareRepository
import com.scr01.utilities.hardware.HardwareTab
import com.scr01.utilities.net.NetworkGeoRepository
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import com.scr01.utilities.service.GuardForegroundService
import com.scr01.utilities.sms.SmsRepository
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.DohAdblockController
import com.scr01.utilities.tweaks.TtlStatusReader
import com.scr01.utilities.tweaks.UsbTetheringController
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelegramCommandRouter(
    private val context: Context,
    private val api: TelegramApiClient,
    private val prefs: TelegramSecurePrefs,
    private val audit: TelegramAuditLogger,
    private val confirmStore: TelegramConfirmStore = TelegramConfirmStore()
) {
    private val appCtx = context.applicationContext
    private val clockFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private fun isVietnamese(): Boolean {
        val lang = appCtx.getSharedPreferences("scr01_utilities_prefs", Context.MODE_PRIVATE)
            .getString("lang_code", "system")
        return when (lang) {
            "vi" -> true
            "en" -> false
            else -> Locale.getDefault().language == "vi"
        }
    }

    private fun esc(s: String): String = TelegramApiClient.escapeHtml(s)
    private fun stamp(): String = clockFmt.format(Date())

    suspend fun registerBotCommands() {
        val vi = isVietnamese()
        val cmds = if (vi) listOf(
            "menu" to "Bảng điều khiển chính (nút bấm)",
            "status" to "Trạng thái nhanh của máy",
            "hw" to "Thông số phần cứng & nhiệt độ",
            "thermal" to "Pin, dòng sạc & nhiệt IC",
            "net" to "Xem mạng, IP & TTL (chỉ đọc)",
            "adblock" to "Bật/tắt chặn quảng cáo DoH",
            "sms" to "Xem tin nhắn SMS gần đây",
            "send" to "Gửi SMS (/send <nội_dung> <số>)",
            "charge" to "Điều khiển sạc (on|off|auto)",
            "usb" to "USB Tethering (rndis|default)",
            "adb" to "Bật/tắt ADB qua Wi-Fi",
            "wake" to "Bật sáng màn hình",
            "sleep" to "Tắt màn hình",
            "modules" to "Danh sách module KernelSU",
            "help" to "Hướng dẫn sử dụng chi tiết"
        ) else listOf(
            "menu" to "Interactive control panel",
            "status" to "Quick device status",
            "hw" to "Hardware & live clocks",
            "thermal" to "Battery, current & temps",
            "net" to "Network, IPs & TTL (read-only)",
            "adblock" to "Toggle DoH AdBlock (on|off|status)",
            "sms" to "Recent SMS threads",
            "send" to "Send SMS (/send <text> <number>)",
            "charge" to "Charging mode (on|off|auto)",
            "usb" to "USB Tethering (rndis|default)",
            "adb" to "ADB over Wi-Fi (on|off)",
            "wake" to "Wake screen",
            "sleep" to "Turn screen off",
            "modules" to "KernelSU modules list",
            "help" to "Detailed command guide"
        )
        api.setMyCommands(cmds)
    }

    suspend fun handleUpdate(update: JSONObject) {
        val allowed = prefs.getAllowedChatId()
        if (allowed.isEmpty()) return

        // Handle Inline Keyboard callback instantly
        update.optJSONObject("callback_query")?.let { cb ->
            val msgObj = cb.optJSONObject("message")
            val fromChatId = msgObj?.optJSONObject("chat")?.optLong("id")?.toString().orEmpty()
            if (fromChatId != allowed) return // silent drop
            val cbId = cb.optString("id")
            val msgId = msgObj?.optLong("message_id", -1L) ?: -1L
            val data = cb.optString("data")
            val vi = isVietnamese()

            when {
                data.startsWith("confirm:") -> {
                    api.answerCallback(cbId, if (vi) "⏳ Đang thực hiện…" else "⏳ Executing…")
                    val pending = confirmStore.consume(data.removePrefix("confirm:"))
                    val text = if (pending == null) {
                        if (vi) "⌛ <i>Xác nhận đã hết hạn hoặc không hợp lệ.</i>" else "⌛ <i>Confirmation expired or invalid.</i>"
                    } else {
                        audit.log("CONFIRM_EXEC", pending.description)
                        pending.action()
                    }
                    if (text.isNotEmpty()) {
                        if (msgId > 0) api.editMessageText(allowed, msgId, text, null)
                        else api.sendMessage(allowed, text)
                    }
                }
                data.startsWith("cancel:") -> {
                    api.answerCallback(cbId, if (vi) "Đã hủy" else "Cancelled")
                    confirmStore.cancel(data.removePrefix("cancel:"))
                    val text = if (vi) "❌ <i>Đã hủy thao tác.</i>" else "❌ <i>Action cancelled.</i>"
                    if (msgId > 0) api.editMessageText(allowed, msgId, text, null)
                    else api.sendMessage(allowed, text)
                }
                data.startsWith("dash:") -> {
                    api.answerCallback(cbId)
                    val target = data.removePrefix("dash:")
                    handleDashboardView(allowed, msgId, target, vi)
                }
                data.startsWith("quick:") -> {
                    val cmd = data.removePrefix("quick:")
                    handleQuickAction(allowed, cbId, msgId, cmd, vi)
                }
                else -> api.answerCallback(cbId)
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
                api.sendMessage(allowed, "⛔ <b>Không đủ dung lượng</b> (/data trống &lt; 1 GB).")
                return
            }
            destDir.mkdirs()
            val target = File(destDir, safeName)
            audit.log("UPLOAD", safeName)
            api.sendChatAction(allowed, "upload_document")
            api.downloadTelegramFile(fileId, target).onSuccess { bytes ->
                api.sendMessage(
                    allowed,
                    "✅ <b>Đã lưu tệp</b> (${HardwareParsers.formatBytes(bytes)})\n<code>${esc(target.absolutePath)}</code>"
                )
            }.onFailure {
                api.sendMessage(allowed, "❌ <b>Tải lên thất bại:</b> ${esc(it.message ?: "unknown")}")
            }
            return
        }

        val text = msg.optString("text").trim()
        if (text.isNotEmpty()) {
            dispatchCommand(allowed, text)
        }
    }

    private suspend fun handleDashboardView(chatId: String, msgId: Long, target: String, vi: Boolean) {
        val (html, kb) = when (target) {
            "menu" -> buildMenuContent(vi) to TelegramApiClient.buildMainMenuKeyboard(vi)
            "status" -> buildStatusContent(vi) to TelegramApiClient.buildSubPageKeyboard("status", vi)
            "hw" -> {
                if (msgId > 0) api.editMessageText(chatId, msgId, if (vi) "⏳ <i>Đang đọc thông số phần cứng…</i>" else "⏳ <i>Reading hardware telemetry…</i>")
                buildHwContent(vi) to TelegramApiClient.buildSubPageKeyboard("hw", vi)
            }
            "thermal" -> {
                val extra = listOf(
                    (if (vi) "⏸ Ngắt sạc" else "⏸ Pause") to "quick:/charge off",
                    (if (vi) "▶️ Tự động" else "▶️ Auto") to "quick:/charge auto"
                )
                buildThermalContent(vi) to TelegramApiClient.buildSubPageKeyboard("thermal", vi, extra)
            }
            "net" -> {
                if (msgId > 0) api.editMessageText(chatId, msgId, if (vi) "⏳ <i>Đang đọc mạng, IP &amp; GeoIP…</i>" else "⏳ <i>Reading network, IP &amp; GeoIP…</i>")
                buildNetContent(vi, forceGeo = msgId > 0) to TelegramApiClient.buildSubPageKeyboard("net", vi)
            }
            "adblock" -> {
                val enabled = DohAdblockController.isEnabledFast(appCtx)
                val extra = listOf(
                    (if (enabled) (if (vi) "🔴 Tắt AdBlock" else "🔴 Disable") else (if (vi) "🟢 Bật AdBlock" else "🟢 Enable"))
                        to if (enabled) "quick:/adblock off" else "quick:/adblock on"
                )
                buildAdblockContent(vi) to TelegramApiClient.buildSubPageKeyboard("adblock", vi, extra)
            }
            "sms" -> {
                if (msgId > 0) api.editMessageText(chatId, msgId, if (vi) "⏳ <i>Đang tải SMS…</i>" else "⏳ <i>Loading SMS…</i>")
                buildSmsContent(vi) to TelegramApiClient.buildSubPageKeyboard("sms", vi)
            }
            "help" -> buildHelpContent(vi) to TelegramApiClient.buildSubPageKeyboard("help", vi)
            else -> buildMenuContent(vi) to TelegramApiClient.buildMainMenuKeyboard(vi)
        }
        if (msgId > 0) {
            api.editMessageText(chatId, msgId, html, kb)
        } else {
            api.sendMessage(chatId, html, kb)
        }
    }

    private suspend fun handleQuickAction(chatId: String, cbId: String, msgId: Long, cmd: String, vi: Boolean) {
        when (cmd) {
            "/wake" -> {
                audit.log("SCREEN_WAKE")
                RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("224"), 4000)
                val toast = if (vi) "✅ Đã bật màn hình" else "✅ Screen woken"
                api.answerCallback(cbId, toast)
                if (msgId > 0) {
                    val foot = if (vi) "✅ <i>Đã thực hiện: Bật sáng màn hình · ${stamp()}</i>" else "✅ <i>Done: Screen woken · ${stamp()}</i>"
                    api.editMessageText(chatId, msgId, "${buildMenuContent(vi)}\n$foot", TelegramApiClient.buildMainMenuKeyboard(vi))
                }
            }
            "/sleep" -> {
                audit.log("SCREEN_SLEEP")
                RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("223"), 4000)
                val toast = if (vi) "✅ Đã tắt màn hình" else "✅ Screen turned off"
                api.answerCallback(cbId, toast)
                if (msgId > 0) {
                    val foot = if (vi) "✅ <i>Đã thực hiện: Tắt màn hình · ${stamp()}</i>" else "✅ <i>Done: Screen off · ${stamp()}</i>"
                    api.editMessageText(chatId, msgId, "${buildMenuContent(vi)}\n$foot", TelegramApiClient.buildMainMenuKeyboard(vi))
                }
            }
            "/adblock on", "/adblock off" -> {
                val enable = cmd.endsWith("on")
                audit.log(if (enable) "ADBLOCK_ON" else "ADBLOCK_OFF")
                toggleAdblock(enable)
                delay(350)
                val toast = if (enable) {
                    if (vi) "✅ Đã bật DoH AdBlock" else "✅ DoH AdBlock ON"
                } else {
                    if (vi) "✅ Đã tắt DoH AdBlock" else "✅ DoH AdBlock OFF"
                }
                api.answerCallback(cbId, toast)
                val extra = listOf(
                    (if (enable) (if (vi) "🔴 Tắt AdBlock" else "🔴 Disable") else (if (vi) "🟢 Bật AdBlock" else "🟢 Enable"))
                        to if (enable) "quick:/adblock off" else "quick:/adblock on"
                )
                val banner = if (enable) {
                    if (vi) "\n✅ <i>Đã bật AdBlock DoH · ${stamp()}</i>" else "\n✅ <i>AdBlock DoH enabled · ${stamp()}</i>"
                } else {
                    if (vi) "\n✅ <i>Đã tắt AdBlock DoH · ${stamp()}</i>" else "\n✅ <i>AdBlock DoH disabled · ${stamp()}</i>"
                }
                if (msgId > 0) {
                    api.editMessageText(chatId, msgId, buildAdblockContent(vi) + banner, TelegramApiClient.buildSubPageKeyboard("adblock", vi, extra))
                } else {
                    handleDashboardView(chatId, msgId, "adblock", vi)
                }
            }
            "/charge off" -> {
                api.answerCallback(cbId)
                askConfirm(chatId, if (vi) "Tạm ngắt sạc pin ngay?" else "Pause charging now?", vi) {
                    val ok = ChargingThermalEngine(appCtx).setManualPause(true)
                    GuardForegroundService.syncRunning(appCtx)
                    if (ok) (if (vi) "⏸ <b>Đã tạm ngắt sạc.</b>" else "⏸ <b>Charging paused.</b>")
                    else (if (vi) "⛔ Bị từ chối (pin &lt; 20% hoặc lỗi Root)." else "⛔ Rejected (battery &lt; 20% or Root error).")
                }
            }
            "/charge auto" -> {
                api.answerCallback(cbId)
                askConfirm(chatId, if (vi) "Chuyển sạc về chế độ Tự động?" else "Switch charging to Auto mode?", vi) {
                    ChargingThermalEngine(appCtx).setAutoMode()
                    GuardForegroundService.syncRunning(appCtx)
                    if (vi) "▶️ <b>Đã bật sạc tự động.</b>" else "▶️ <b>Auto charging active.</b>"
                }
            }
            else -> api.answerCallback(cbId)
        }
    }

    private suspend fun dispatchCommand(chatId: String, raw: String) {
        val parts = raw.trim().split(Regex("\\s+"))
        val cmd = parts.firstOrNull()?.lowercase(Locale.US)?.substringBefore('@') ?: return
        val vi = isVietnamese()

        // Hard-banned free-shell commands
        if (cmd in BANNED_COMMANDS) {
            audit.log("BLOCKED_CMD", cmd)
            api.sendMessage(chatId, if (vi) "⛔ <b>Bị cấm:</b> thực thi shell thô đã bị vô hiệu hóa." else "⛔ <b>Forbidden:</b> raw shell execution is disabled.")
            return
        }

        // Politely redirect removed commands
        if (cmd in REMOVED_COMMANDS) {
            val hint = when (cmd) {
                "/ttl", "/mobile", "/reconnect" -> if (vi) "Hãy dùng ứng dụng <b>SCR01 NetTool</b>." else "Use <b>SCR01 NetTool</b> instead."
                "/data", "/wifi", "/clients", "/rename", "/trust", "/block", "/unblock" -> if (vi) "Hãy quản lý trong <b>MHSHome</b>." else "Manage this in <b>MHSHome</b>."
                else -> ""
            }
            api.sendMessage(
                chatId,
                if (vi) "ℹ️ Lệnh <code>${esc(cmd)}</code> đã được gỡ để tối ưu máy.\n$hint Gõ /help để xem danh sách lệnh hiện có."
                else "ℹ️ <code>${esc(cmd)}</code> was removed to keep SCR01 lightweight.\n$hint Send /help for available commands."
            )
            return
        }

        when (cmd) {
            "/menu", "/start" -> api.sendMessage(chatId, buildMenuContent(vi), TelegramApiClient.buildMainMenuKeyboard(vi))
            "/help" -> api.sendMessage(chatId, buildHelpContent(vi), TelegramApiClient.buildSubPageKeyboard("help", vi))
            "/status" -> {
                api.sendChatAction(chatId)
                api.sendMessage(chatId, buildStatusContent(vi), TelegramApiClient.buildSubPageKeyboard("status", vi))
            }
            "/hw" -> {
                api.sendChatAction(chatId)
                api.sendMessage(chatId, buildHwContent(vi), TelegramApiClient.buildSubPageKeyboard("hw", vi))
            }
            "/net" -> {
                api.sendChatAction(chatId)
                api.sendMessage(chatId, buildNetContent(vi), TelegramApiClient.buildSubPageKeyboard("net", vi))
            }
            "/thermal" -> {
                api.sendChatAction(chatId)
                val extra = listOf(
                    (if (vi) "⏸ Ngắt sạc" else "⏸ Pause") to "quick:/charge off",
                    (if (vi) "▶️ Tự động" else "▶️ Auto") to "quick:/charge auto"
                )
                api.sendMessage(chatId, buildThermalContent(vi), TelegramApiClient.buildSubPageKeyboard("thermal", vi, extra))
            }
            "/sms" -> {
                api.sendChatAction(chatId)
                api.sendMessage(chatId, buildSmsContent(vi), TelegramApiClient.buildSubPageKeyboard("sms", vi))
            }
            "/send" -> {
                val parsed = parseSendArgs(raw)
                if (parsed == null) {
                    api.sendMessage(
                        chatId,
                        if (vi) "📝 <b>Cú pháp gửi SMS:</b>\n<code>/send &lt;nội_dung&gt; &lt;số_điện_thoại&gt;</code>\n\nVí dụ:\n• <code>/send DATA 888</code>\n• <code>/send KTTK 191</code>\n• <code>/send Xin chao 0912345678</code>"
                        else "📝 <b>SMS Syntax:</b>\n<code>/send &lt;message&gt; &lt;number&gt;</code>\n\nExamples:\n• <code>/send DATA 888</code>\n• <code>/send Hello +84912345678</code>"
                    )
                    return
                }
                val (body, number) = parsed
                askConfirm(
                    chatId,
                    if (vi) "Gửi SMS tới <b>${esc(number)}</b>?\n<pre>${esc(body)}</pre>"
                    else "Send SMS to <b>${esc(number)}</b>?\n<pre>${esc(body)}</pre>",
                    vi
                ) {
                    val r = SmsRepository(appCtx).sendSms(number, body)
                    if (r.isSuccess) {
                        if (vi) "✅ <b>Đã gửi SMS</b> tới <b>${esc(number)}</b>\n<code>${esc(body)}</code>\n<i>${stamp()}</i>"
                        else "✅ <b>SMS sent</b> to <b>${esc(number)}</b>\n<code>${esc(body)}</code>\n<i>${stamp()}</i>"
                    } else {
                        if (vi) "❌ <b>Gửi thất bại:</b> ${esc(r.exceptionOrNull()?.message ?: "")}"
                        else "❌ <b>Failed:</b> ${esc(r.exceptionOrNull()?.message ?: "")}"
                    }
                }
            }
            "/adblock" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                when (arg) {
                    null, "status" -> {
                        val enabled = DohAdblockController.isEnabledFast(appCtx)
                        val extra = listOf(
                            (if (enabled) (if (vi) "🔴 Tắt AdBlock" else "🔴 Disable") else (if (vi) "🟢 Bật AdBlock" else "🟢 Enable"))
                                to if (enabled) "quick:/adblock off" else "quick:/adblock on"
                        )
                        api.sendMessage(chatId, buildAdblockContent(vi), TelegramApiClient.buildSubPageKeyboard("adblock", vi, extra))
                    }
                    "on" -> {
                        audit.log("ADBLOCK_ON")
                        toggleAdblock(true)
                        delay(350)
                        val banner = if (vi) "\n✅ <i>Đã thực hiện: Bật AdBlock DoH · ${stamp()}</i>" else "\n✅ <i>Done: AdBlock DoH ON · ${stamp()}</i>"
                        api.sendMessage(chatId, buildAdblockContent(vi) + banner, TelegramApiClient.buildSubPageKeyboard("adblock", vi))
                    }
                    "off" -> {
                        audit.log("ADBLOCK_OFF")
                        toggleAdblock(false)
                        delay(250)
                        val banner = if (vi) "\n✅ <i>Đã thực hiện: Tắt AdBlock DoH · ${stamp()}</i>" else "\n✅ <i>Done: AdBlock DoH OFF · ${stamp()}</i>"
                        api.sendMessage(chatId, buildAdblockContent(vi) + banner, TelegramApiClient.buildSubPageKeyboard("adblock", vi))
                    }
                    else -> api.sendMessage(chatId, "Cú pháp: <code>/adblock on|off|status</code>")
                }
            }
            "/charge" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                if (arg !in setOf("on", "off", "auto")) {
                    api.sendMessage(chatId, "Cú pháp: <code>/charge on|off|auto</code>")
                    return
                }
                askConfirm(
                    chatId,
                    if (vi) "Đổi chế độ sạc sang <b>${arg!!.uppercase(Locale.US)}</b>?" else "Set charging mode to <b>${arg!!.uppercase(Locale.US)}</b>?",
                    vi
                ) {
                    val ce = ChargingThermalEngine(appCtx)
                    val ok = when (arg) {
                        "on" -> ce.setManualPause(false)
                        "off" -> ce.setManualPause(true)
                        else -> ce.setAutoMode()
                    }
                    GuardForegroundService.syncRunning(appCtx)
                    if (ok) (if (vi) "✅ <b>OK</b> — đã đặt chế độ sạc: <b>$arg</b> · <i>${stamp()}</i>" else "✅ <b>OK</b> — charging mode: <b>$arg</b> · <i>${stamp()}</i>")
                    else (if (vi) "⛔ Bị từ chối (pin &lt; 20% hoặc lỗi Root)." else "⛔ Rejected (check &lt;20% fail-safe or Root).")
                }
            }
            "/usb" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                val ctrl = UsbTetheringController(appCtx)
                when (arg) {
                    "rndis" -> {
                        audit.log("USB_RNDIS")
                        api.sendMessage(chatId, ctrl.setRndis(true).fold({ "✅ <b>OK</b> — USB: <code>${esc(it)}</code> · <i>${stamp()}</i>" }, { "❌ ${esc(it.message ?: "")}" }))
                    }
                    "default" -> {
                        audit.log("USB_DEFAULT")
                        api.sendMessage(chatId, ctrl.setRndis(false).fold({ "✅ <b>OK</b> — USB: <code>${esc(it)}</code> · <i>${stamp()}</i>" }, { "❌ ${esc(it.message ?: "")}" }))
                    }
                    else -> api.sendMessage(chatId, "Cú pháp: <code>/usb rndis|default</code>")
                }
            }
            "/adb" -> {
                val arg = parts.getOrNull(1)?.lowercase(Locale.US)
                when (arg) {
                    "on" -> {
                        audit.log("ADB_WIFI_ON")
                        RootBridge.exec(StructuredCommands.CMD_ADB_WIFI_SET, arrayOf("1"), 5000)
                        val ips = readIps()
                        val ip = ips["wlan0"] ?: ips["swlan0"] ?: "0.0.0.0"
                        api.sendMessage(chatId, "✅ <b>OK</b> — ADB Wi-Fi: <b>BẬT</b>\n<code>adb connect $ip:5555</code>\n<i>${stamp()}</i>")
                    }
                    "off" -> {
                        audit.log("ADB_WIFI_OFF")
                        RootBridge.exec(StructuredCommands.CMD_ADB_WIFI_SET, arrayOf("0"), 5000)
                        api.sendMessage(chatId, "✅ <b>OK</b> — ADB Wi-Fi: <b>TẮT</b> · <i>${stamp()}</i>")
                    }
                    else -> api.sendMessage(chatId, "Cú pháp: <code>/adb on|off</code>")
                }
            }
            "/modules" -> {
                val dirs = RootBridge.api?.listDir("/data/adb/modules")?.filter { it.isDir }.orEmpty()
                val text = if (dirs.isEmpty()) {
                    if (vi) "<i>Không tìm thấy module nào.</i>" else "<i>No modules found.</i>"
                } else {
                    val body = dirs.joinToString("\n") {
                        val dis = RootBridge.api?.statEntry("${it.path}/disable") != null
                        val icon = if (dis) "⚪" else "🟢"
                        "$icon <code>${esc(it.name)}</code> — ${if (dis) "OFF" else "ON"}"
                    }
                    "🧩 <b>KernelSU Modules</b>\n\n$body\n\n<i>Dùng: /mod enable|disable &lt;id&gt;</i>"
                }
                api.sendMessage(chatId, text)
            }
            "/mod" -> {
                val action = parts.getOrNull(1)?.lowercase(Locale.US)
                val modId = parts.getOrNull(2).orEmpty()
                if (action !in setOf("enable", "disable") || !modId.matches(Regex("^[a-zA-Z0-9._-]+$"))) {
                    api.sendMessage(chatId, "Cú pháp: <code>/mod enable|disable &lt;module_id&gt;</code>")
                    return
                }
                val disableFlag = "/data/adb/modules/$modId/disable"
                if (action == "disable") {
                    askConfirm(chatId, if (vi) "Tắt module <code>${esc(modId)}</code>? (Cần khởi động lại)" else "Disable module <code>${esc(modId)}</code>? (Reboot required)", vi) {
                        val fs = RootBridge.fsManager ?: return@askConfirm "❌ Root NIO unavailable."
                        fs.getFile(disableFlag).newOutputStream().use { it.write(ByteArray(0)) }
                        if (vi) "⚪ Đã tắt <code>${esc(modId)}</code>. Khởi động lại để áp dụng." else "⚪ Disabled <code>${esc(modId)}</code>. Reboot to apply."
                    }
                } else {
                    audit.log("MOD_ENABLE", modId)
                    RootBridge.api?.deleteRecursive(disableFlag)
                    api.sendMessage(chatId, if (vi) "🟢 Đã bật <code>${esc(modId)}</code>. Khởi động lại để áp dụng." else "🟢 Enabled <code>${esc(modId)}</code>. Reboot to apply.")
                }
            }
            "/ls" -> {
                val path = PathSafetyGuard.normalize(parts.getOrNull(1) ?: "/sdcard")
                when (val res = RootFileEngine().listDirectory(path)) {
                    is FileOpResult.Ok -> {
                        val rows = res.value.take(35).joinToString("\n") {
                            "${if (it.isDir) "📁" else "📄"} ${esc(it.name)} (${HardwareParsers.formatBytes(it.size)})"
                        }
                        api.sendMessage(chatId, "📂 <b>${esc(path)}</b>\n<pre>${rows.ifEmpty { "(empty)" }}</pre>")
                    }
                    is FileOpResult.Err -> api.sendMessage(chatId, "❌ ${esc(res.message)}")
                }
            }
            "/get" -> {
                val path = PathSafetyGuard.normalize(parts.drop(1).joinToString(" "))
                if (path.isEmpty() || PathSafetyGuard.isHardBlockedForWrite(path)) {
                    api.sendMessage(chatId, "⛔ Đường dẫn bị chặn hoặc không hợp lệ.")
                    return
                }
                val f = File(path)
                if (!f.exists() || !f.canRead() || f.isDirectory) {
                    api.sendMessage(chatId, "❌ Không thể đọc tệp trực tiếp hoặc đây là thư mục.")
                    return
                }
                if (f.length() > TelegramApiClient.MAX_FILE_BYTES) {
                    api.sendMessage(chatId, "❌ Tệp vượt giới hạn 20 MB.")
                    return
                }
                audit.log("GET_FILE", path)
                api.sendChatAction(chatId, "upload_document")
                api.sendDocument(chatId, f, path).onFailure {
                    api.sendMessage(chatId, "❌ ${esc(it.message ?: "")}")
                }
            }
            "/log" -> {
                val tail = esc(audit.readTail(25))
                api.sendMessage(chatId, "📜 <b>Nhật ký Bot</b>\n<pre>$tail</pre>")
            }
            "/wake" -> {
                audit.log("SCREEN_WAKE")
                RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("224"), 4000)
                api.sendMessage(chatId, if (vi) "✅ <b>OK</b> — đã bật sáng màn hình · <i>${stamp()}</i>" else "✅ <b>OK</b> — screen woken · <i>${stamp()}</i>")
            }
            "/sleep" -> {
                audit.log("SCREEN_SLEEP")
                RootBridge.exec(StructuredCommands.CMD_INPUT_KEYEVENT, arrayOf("223"), 4000)
                api.sendMessage(chatId, if (vi) "✅ <b>OK</b> — đã tắt màn hình · <i>${stamp()}</i>" else "✅ <b>OK</b> — screen turned off · <i>${stamp()}</i>")
            }
            "/restart" -> {
                if (parts.getOrNull(1)?.lowercase(Locale.US) == "ui") {
                    askConfirm(chatId, if (vi) "Khởi động lại SystemUI?" else "Restart SystemUI?", vi) {
                        RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf("restart_sysui"), 5000)
                        if (vi) "✅ <b>OK</b> — đang khởi động lại SystemUI… · <i>${stamp()}</i>" else "✅ <b>OK</b> — restarting SystemUI… · <i>${stamp()}</i>"
                    }
                } else {
                    api.sendMessage(chatId, "Cú pháp: <code>/restart ui</code>")
                }
            }
            "/reboot" -> askConfirm(chatId, if (vi) "Khởi động lại máy SCR01?" else "Reboot SCR01?", vi) {
                TelegramBotService.markPowerNotifiedNow()
                api.sendMessage(
                    chatId,
                    if (vi) "🔄 <b>OK — SCR01 đang khởi động lại…</b>\n<i>${stamp()}</i>"
                    else "🔄 <b>OK — SCR01 is rebooting…</b>\n<i>${stamp()}</i>"
                )
                delay(300L)
                RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf("reboot"), 5000)
                ""
            }
            "/shutdown" -> askConfirm(chatId, if (vi) "Tắt nguồn máy SCR01?" else "Shut down SCR01?", vi) {
                TelegramBotService.markPowerNotifiedNow()
                api.sendMessage(
                    chatId,
                    if (vi) "⏻ <b>OK — SCR01 đang tắt nguồn…</b>\n<i>${stamp()}</i>"
                    else "⏻ <b>OK — SCR01 is shutting down…</b>\n<i>${stamp()}</i>"
                )
                delay(300L)
                RootBridge.exec(StructuredCommands.CMD_POWER_ACTION, arrayOf("shutdown"), 5000)
                ""
            }
            else -> api.sendMessage(
                chatId,
                if (vi) "❓ Lệnh không tồn tại. Gõ /menu hoặc /help." else "❓ Unknown command. Send /menu or /help."
            )
        }
    }

    private fun toggleAdblock(enable: Boolean) {
        val cfg = DohAdblockController.loadConfig(appCtx).copy(enabled = enable)
        DohAdblockController.saveConfig(appCtx, cfg)
        GuardForegroundService.reloadState(appCtx)
    }

    private fun buildMenuContent(vi: Boolean): String = if (vi) {
        "<b>🎛 SCR01 Utilities — Bảng điều khiển</b>\n" +
            "Chọn nút bên dưới để xem nhanh (cập nhật tại chỗ, không spam chat) hoặc gõ /help để xem toàn bộ cú pháp.\n" +
            "<i>Cập nhật: ${stamp()}</i>"
    } else {
        "<b>🎛 SCR01 Utilities — Control Panel</b>\n" +
            "Tap a button below for instant in-place updates, or send /help for all commands.\n" +
            "<i>Updated: ${stamp()}</i>"
    }

    private suspend fun buildStatusContent(vi: Boolean): String {
        val cSnap = ChargingThermalEngine(appCtx).readSnapshot()
        val dohCfg = DohAdblockController.loadConfig(appCtx)
        val dohStats = DohAdblockController.getStats()
        val memMap = HardwareParsers.parseMemInfoKb(RootBridge.readSysNode("/proc/meminfo"))
        val ramFree = HardwareParsers.formatBytes((memMap["MemAvailable"] ?: 0L) * 1024L)
        val ramTot = HardwareParsers.formatBytes((memMap["MemTotal"] ?: 0L) * 1024L)
        val uptime = HardwareParsers.formatUptime(RootBridge.readSysNode("/proc/uptime"))
        val ttlSysctl = RootBridge.readSysNode("/proc/sys/net/ipv4/ip_default_ttl").ifBlank { "--" }
        val rootStr = if (RootBridge.isConnected()) "OK (uid=0)" else "WAITING"
        val chgState = if (cSnap.slateModeActive) (if (vi) "TẠM NGẮT" else "PAUSED") else cSnap.status
        val dohStr = if (dohCfg.enabled) "ON (${dohCfg.shortLabel()}, ${dohStats.blockedCount} blk)" else "OFF"

        return buildString {
            append(if (vi) "📊 <b>Trạng thái SCR01</b>\n" else "📊 <b>SCR01 Status</b>\n")
            append("<pre>")
            append("Root    : $rootStr\n")
            append("Uptime  : $uptime\n")
            append("RAM     : $ramFree / $ramTot\n")
            append("Pin     : ${cSnap.soc ?: "--"}% ($chgState)\n")
            append("Nhiệt   : Pin ${cSnap.battTempC ?: "--"}°C | IC ${cSnap.chgTempC ?: "--"}°C\n")
            append("AdBlock : $dohStr\n")
            append("TTL     : sysctl=$ttlSysctl")
            append("</pre>")
            append("\n<i>${stamp()}</i>")
        }
    }

    private suspend fun buildHwContent(vi: Boolean): String {
        val repo = HardwareRepository(appCtx)
        val ov = repo.readSnapshot(HardwareTab.OVERVIEW).cardsByTab[HardwareTab.OVERVIEW]?.firstOrNull()
        val soc = repo.readSnapshot(HardwareTab.SOC_GPU).cardsByTab[HardwareTab.SOC_GPU]?.firstOrNull()
        return buildString {
            append(if (vi) "🌡 <b>Phần cứng trực tiếp</b>\n" else "🌡 <b>Live Hardware</b>\n")
            append("<pre>")
            ov?.rows?.forEach { append("${it.label}: ${it.value}\n") }
            soc?.rows?.forEach { append("${it.label}: ${it.value}\n") }
            append("</pre>")
            append("\n<i>${stamp()}</i>")
        }
    }

    private suspend fun buildThermalContent(vi: Boolean): String {
        val ce = ChargingThermalEngine(appCtx)
        val cfg = ce.loadConfig()
        val snap = ce.readSnapshot()
        return buildString {
            append(if (vi) "🔋 <b>Pin & Bảo vệ Nhiệt</b>\n" else "🔋 <b>Battery & Thermal</b>\n")
            append("<pre>")
            append("Mức pin : ${snap.soc ?: "--"}% (${snap.status})\n")
            append("Dòng    : ${snap.currentMa?.let { String.format(Locale.US, "%.0f mA", it) } ?: "--"}\n")
            append("Nhiệt   : Pin ${snap.battTempC ?: "--"}°C | IC ${snap.chgTempC ?: "--"}°C\n")
            append("Ngắt sạc: ${if (snap.slateModeActive) "ON (paused)" else "OFF"}\n")
            append("Auto    : ${if (cfg.cutoffEnabled) "${cfg.stopPct}%/${cfg.resumePct}%" else "OFF"} | Thermal=${if (cfg.thermalGuardEnabled) "ON" else "OFF"}\n")
            append("Lý do   : ${snap.lastReason}")
            append("</pre>")
            append("\n<i>${stamp()}</i>")
        }
    }

    private suspend fun buildNetContent(vi: Boolean, forceGeo: Boolean = false): String {
        val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val op = runCatching { tm.networkOperatorName }.getOrDefault("--").ifBlank { "--" }
        val ips = readIps()
        val geo = NetworkGeoRepository.fetchOrCached(force = forceGeo)
        val ttl = TtlStatusReader.read()
        val pdns = DohAdblockController.readSystemPrivateDns(appCtx) ?: "--"
        val dohCfg = DohAdblockController.loadConfig(appCtx)
        return buildString {
            append(if (vi) "📶 <b>Mạng, IP &amp; GeoIP</b>\n" else "📶 <b>Network, IP &amp; GeoIP</b>\n")
            append("<pre>")
            append("Nhà mạng : $op\n")
            append("Pub IPv4 : ${geo.publicIpv4 ?: "--"}\n")
            append("Pub IPv6 : ${geo.effectiveIpv6() ?: "--"}\n")
            append("ISP/ASN  : ${geo.formatIspAsn() ?: "--"}\n")
            append("GeoIP    : ${geo.formatLocation() ?: "--"}\n")
            append("rmnet0   : ${ips["rmnet0"] ?: "--"}\n")
            append("rmnet1   : ${ips["rmnet1"] ?: "--"}\n")
            append("swlan0   : ${ips["swlan0"] ?: "--"}\n")
            append("TTL      : ${ttl.detailLabel}\n")
            append("PriDNS   : $pdns\n")
            append("DoH      : ${if (dohCfg.enabled) dohCfg.shortLabel() else "OFF"}")
            append("</pre>")
            append("\n<i>${if (vi) "Chỉnh TTL trong SCR01 NetTool · " else "Change TTL in SCR01 NetTool · "}${stamp()}</i>")
        }
    }

    private suspend fun buildAdblockContent(vi: Boolean): String {
        val cfg = DohAdblockController.loadConfig(appCtx)
        val st = DohAdblockController.getStats()
        val pdns = DohAdblockController.readSystemPrivateDns(appCtx) ?: "--"
        return buildString {
            append("🛡️ <b>AdBlock DoH</b>\n")
            append("<pre>")
            if (vi) {
                append("Trạng thái: ${if (cfg.enabled) "ON" else "OFF"}\n")
                append("Máy chủ   : ${cfg.shortLabel()}\n")
                append("URL       : ${cfg.resolveUrl()}\n")
                append("Chặn 853  : ${if (cfg.blockDot853) "ON" else "OFF"}\n")
                append("Truy vấn  : ${st.totalQueries} | Chặn: ${st.blockedCount} | Cache: ${st.cacheHits}\n")
                append("Dự phòng  : ${st.fallbackCount}\n")
                append("PriDNS gốc: $pdns")
            } else {
                append("Status    : ${if (cfg.enabled) "ON" else "OFF"}\n")
                append("Server    : ${cfg.shortLabel()}\n")
                append("URL       : ${cfg.resolveUrl()}\n")
                append("Block 853 : ${if (cfg.blockDot853) "ON" else "OFF"}\n")
                append("Queries   : ${st.totalQueries} | Blocked: ${st.blockedCount} | Cache: ${st.cacheHits}\n")
                append("Fallbacks : ${st.fallbackCount}\n")
                append("Sys PriDNS: $pdns")
            }
            append("</pre>")
            if (!st.lastError.isNullOrBlank()) {
                append("\n⚠️ <i>Fallback: ${esc(st.lastError)}</i>")
            }
            append("\n<i>${stamp()}</i>")
        }
    }

    private suspend fun buildSmsContent(vi: Boolean): String {
        val threads = SmsRepository(appCtx).loadThreads().take(8)
        if (threads.isEmpty()) {
            return if (vi) "💬 <b>Tin nhắn SMS</b>\n<i>Chưa có tin nhắn nào.</i>\n<i>${stamp()}</i>"
            else "💬 <b>SMS Messages</b>\n<i>No messages.</i>\n<i>${stamp()}</i>"
        }
        val body = threads.joinToString("\n\n") {
            "👤 <b>${esc(it.address)}</b>\n<code>${esc(it.snippet.take(120))}</code>"
        }
        return "💬 <b>${if (vi) "Tin nhắn gần đây" else "Recent SMS"}</b>\n\n$body\n\n<i>${if (vi) "Gửi: /send &lt;nội_dung&gt; &lt;số&gt; · " else "Send: /send &lt;text&gt; &lt;number&gt; · "}${stamp()}</i>"
    }

    private fun buildHelpContent(vi: Boolean): String = if (vi) {
        """
        <b>❓ Hướng dẫn SCR01 Bot</b>

        <b>📌 Xem nhanh (chỉ đọc)</b>
        • /menu — Bảng điều khiển nút bấm
        • /status — Trạng thái nhanh (RAM, pin, AdBlock, TTL)
        • /hw — Xung nhịp &amp; tải CPU/GPU
        • /thermal — Pin, dòng sạc &amp; nhiệt IC
        • /net — Nhà mạng, IP &amp; TTL (chỉ đọc)
        • /sms — 8 cuộc trò chuyện mới nhất
        • /modules — Trạng thái module KernelSU
        • /ls <code>&lt;đường_dẫn&gt;</code> — Duyệt thư mục
        • /get <code>&lt;tệp&gt;</code> — Tải tệp về (≤ 20 MB)
        • /log — Xem nhật ký thao tác

        <b>⚡ Điều khiển ngay</b>
        • /adblock <code>on|off|status</code> — Chặn quảng cáo DoH
        • /usb <code>rndis|default</code> — USB Tethering
        • /adb <code>on|off</code> — ADB qua Wi-Fi (5555)
        • /wake · /sleep — Bật / tắt màn hình

        <b>🔐 Có xác nhận 2 bước</b>
        • /send <code>&lt;nội_dung&gt; &lt;số&gt;</code> — Gửi SMS
          <i>Ví dụ:</i> <code>/send DATA 888</code>
        • /charge <code>on|off|auto</code> — Chế độ sạc
        • /mod <code>enable|disable &lt;id&gt;</code> — Bật/tắt module
        • /restart ui — Khởi động lại SystemUI
        • /reboot · /shutdown — Nguồn thiết bị

        <i>Gửi file thẳng vào chat để lưu vào /sdcard/Download/SCR01_Telegram/</i>
        """.trimIndent()
    } else {
        """
        <b>❓ SCR01 Bot Guide</b>

        <b>📌 Read-only</b>
        • /menu — Interactive dashboard
        • /status — Fast overview (RAM, battery, AdBlock, TTL)
        • /hw — Live clocks &amp; load
        • /thermal — Battery, current &amp; IC temps
        • /net — Operator, IPs &amp; TTL (read-only)
        • /sms — Latest 8 SMS threads
        • /modules — KernelSU modules
        • /ls <code>&lt;path&gt;</code> — List folder
        • /get <code>&lt;file&gt;</code> — Download file (≤ 20 MB)
        • /log — Audit log

        <b>⚡ Instant controls</b>
        • /adblock <code>on|off|status</code> — DoH AdBlock
        • /usb <code>rndis|default</code> — USB Tethering
        • /adb <code>on|off</code> — ADB over Wi-Fi (5555)
        • /wake · /sleep — Screen on/off

        <b>🔐 2-step confirmed</b>
        • /send <code>&lt;text&gt; &lt;number&gt;</code> — Send SMS
          <i>Example:</i> <code>/send DATA 888</code>
        • /charge <code>on|off|auto</code> — Charging mode
        • /mod <code>enable|disable &lt;id&gt;</code> — Module toggle
        • /restart ui — Restart SystemUI
        • /reboot · /shutdown — Power actions
        """.trimIndent()
    }

    private fun readIps(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ipv4 = iface.inetAddresses.toList()
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress ?: continue
                map[iface.name] = ipv4
            }
        }
        return map
    }

    private fun askConfirm(chatId: String, htmlDesc: String, vi: Boolean, action: suspend () -> String) {
        val pending = confirmStore.create(htmlDesc, action = action)
        val header = if (vi) "⚠️ <b>Xác nhận thao tác</b>\n" else "⚠️ <b>Confirm action</b>\n"
        api.sendMessage(chatId, "$header$htmlDesc", TelegramApiClient.buildConfirmKeyboard(pending.nonce, vi))
    }

    companion object {
        val BANNED_COMMANDS = setOf("/sh", "/shell", "/exec", "/bash", "/su", "/cmd")
        val REMOVED_COMMANDS = setOf(
            "/data", "/wifi", "/clients", "/ttl", "/mobile", "/reconnect",
            "/rename", "/trust", "/block", "/unblock"
        )
        private val PHONE_REGEX = Regex("^\\+?[0-9*#]{3,20}$")

        /**
         * Parses `/send <message body> <number>`, e.g. `/send DATA 888` -> ("DATA" to "888").
         * Returns null if missing body or trailing token is not a valid phone/short-code number.
         */
        fun parseSendArgs(raw: String): Pair<String, String>? {
            val trimmed = raw.trim()
            val firstSpace = trimmed.indexOfFirst { it.isWhitespace() }
            if (firstSpace < 0) return null
            val args = trimmed.substring(firstSpace).trim()
            val lastSpace = args.indexOfLast { it.isWhitespace() }
            if (lastSpace <= 0) return null
            val body = args.substring(0, lastSpace).trim()
            val number = args.substring(lastSpace).trim()
            if (body.isEmpty() || !PHONE_REGEX.matches(number)) return null
            return body to number
        }

        fun sanitizeFilename(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('.')
            return base.ifEmpty { "upload.bin" }.take(80)
        }
    }
}
