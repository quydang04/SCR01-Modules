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
import com.scr01.utilities.signal.CellUiModel
import com.scr01.utilities.signal.RfFrequencyResolver
import com.scr01.utilities.signal.SignalMapper
import com.scr01.utilities.signal.SignalTelemetryEngine
import com.scr01.utilities.sms.SmsRepository
import com.scr01.utilities.tweaks.CarrierPlanRepository
import com.scr01.utilities.tweaks.ChargingThermalEngine
import com.scr01.utilities.tweaks.DataUsageEngine
import com.scr01.utilities.tweaks.DohAdblockController
import com.scr01.utilities.tweaks.SoftApController
import com.scr01.utilities.tweaks.SoftApSnapshot
import com.scr01.utilities.tweaks.TtlStatusReader
import com.scr01.utilities.tweaks.UsbTetheringController
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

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
            "signal" to "Đo sóng 4G/5G chi tiết",
            "wifi" to "Quản lý Wi-Fi Hotspot & thiết bị",
            "clients" to "Danh sách thiết bị đang kết nối",
            "data" to "Xem Data Usage (đồng bộ MHSHome)",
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
            "signal" to "Detailed 4G/5G signal telemetry",
            "wifi" to "Wi-Fi Hotspot & clients",
            "clients" to "Connected Wi-Fi clients",
            "data" to "Data Usage (synced with MHSHome)",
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
                        audit.log("CONFIRM_EXEC", pending.description, persist = true)
                        pending.action()
                    }
                    if (text.isNotEmpty()) {
                        val replyKb = pending?.returnTarget?.let { TelegramApiClient.buildSubPageKeyboard(it, vi) }
                        if (msgId > 0) api.editMessageText(allowed, msgId, text, replyKb)
                        else api.sendMessage(allowed, text, replyKb)
                    }
                }
                data.startsWith("cancel:") -> {
                    api.answerCallback(cbId, if (vi) "Đã hủy" else "Cancelled")
                    val cancelled = confirmStore.cancelAndGet(data.removePrefix("cancel:"))
                    if (cancelled?.returnTarget != null && msgId > 0) {
                        handleDashboardView(allowed, msgId, cancelled.returnTarget, vi)
                    } else {
                        val text = if (vi) "❌ <i>Đã hủy thao tác.</i>" else "❌ <i>Action cancelled.</i>"
                        if (msgId > 0) api.editMessageText(allowed, msgId, text, null)
                        else api.sendMessage(allowed, text)
                    }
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
            audit.log("UPLOAD", safeName, persist = true)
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
            "signal" -> buildSignalView(vi)
            "signal_nbr" -> buildSignalNeighborsView(vi)
            "wifi" -> buildWifiView(vi)
            "clients" -> buildClientsView(vi)
            "data" -> buildDataView(vi)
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
                askConfirm(
                    chatId,
                    if (vi) "Tạm ngắt sạc pin ngay?" else "Pause charging now?",
                    vi,
                    editMsgId = msgId,
                    returnTarget = "thermal"
                ) {
                    val ok = ChargingThermalEngine(appCtx).setManualPause(true)
                    GuardForegroundService.syncRunning(appCtx)
                    if (ok) (if (vi) "⏸ <b>Đã tạm ngắt sạc.</b>" else "⏸ <b>Charging paused.</b>")
                    else (if (vi) "⛔ Bị từ chối (pin &lt; 20% hoặc lỗi Root)." else "⛔ Rejected (battery &lt; 20% or Root error).")
                }
            }
            "/charge auto" -> {
                api.answerCallback(cbId)
                askConfirm(
                    chatId,
                    if (vi) "Chuyển sạc về chế độ Tự động?" else "Switch charging to Auto mode?",
                    vi,
                    editMsgId = msgId,
                    returnTarget = "thermal"
                ) {
                    ChargingThermalEngine(appCtx).setAutoMode()
                    GuardForegroundService.syncRunning(appCtx)
                    if (vi) "▶️ <b>Đã bật sạc tự động.</b>" else "▶️ <b>Auto charging active.</b>"
                }
            }
            "data:query_plan" -> {
                val profile = CarrierPlanRepository.detectCarrierProfile(appCtx)
                if (profile == null) {
                    api.answerCallback(cbId, if (vi) "Chưa nhận diện được SIM nhà mạng VN" else "Unsupported carrier SIM")
                    return
                }
                audit.log("CARRIER_DATA_QUERY", "${profile.keyword}->${profile.shortcode}")
                api.answerCallback(cbId, "📩 ${profile.keyword} → ${profile.shortcode}")
                if (msgId > 0) {
                    api.editMessageText(
                        chatId,
                        msgId,
                        if (vi) "⏳ <i>Đã gửi <code>${esc(profile.keyword)}</code> tới <b>${esc(profile.shortcode)}</b> (${esc(profile.carrierName)}), đang chờ SMS phản hồi…</i>"
                        else "⏳ <i>Sent <code>${esc(profile.keyword)}</code> to <b>${esc(profile.shortcode)}</b> (${esc(profile.carrierName)}), waiting for reply…</i>"
                    )
                }
                val res = CarrierPlanRepository.queryAndWaitForReply(appCtx, profile)
                val note = res.fold(
                    onSuccess = { reply ->
                        if (reply != null) {
                            if (vi) "\n✅ <i>Đã cập nhật từ SMS mới nhất · ${stamp()}</i>"
                            else "\n✅ <i>Updated from latest SMS · ${stamp()}</i>"
                        } else {
                            if (vi) "\n⌛ <i>Chưa thấy SMS phản hồi (kiểm tra lại /sms hoặc bấm Làm mới sau ít giây).</i>"
                            else "\n⌛ <i>No reply yet (check /sms or tap Refresh shortly).</i>"
                        }
                    },
                    onFailure = { err ->
                        "\n❌ <i>${esc(err.message ?: "SMS send failed")}</i>"
                    }
                )
                val (html, kb) = buildDataView(vi)
                if (msgId > 0) api.editMessageText(chatId, msgId, html + note, kb)
                else api.sendMessage(chatId, html + note, kb)
            }
            "wifi:pass_show" -> {
                audit.log("WIFI_VIEW_PASS")
                val res = SoftApController.readPassphrase()
                res.onSuccess { pass ->
                    api.answerCallback(cbId, if (vi) "Chạm vào mật khẩu để hiện" else "Tap password to reveal")
                    if (msgId > 0) {
                        val (html, kb) = buildWifiView(vi, revealedPass = pass)
                        api.editMessageText(chatId, msgId, html, kb)
                    } else {
                        api.sendMessage(
                            chatId,
                            "🔑 <tg-spoiler><code>${esc(pass)}</code></tg-spoiler>"
                        )
                    }
                }.onFailure {
                    api.answerCallback(cbId, if (vi) "Không đọc được mật khẩu" else "Failed to read password")
                }
            }
            "wifi:toggle" -> {
                api.answerCallback(cbId)
                val currentlyOn = SoftApController.readSnapshot().state.active
                val targetOn = !currentlyOn
                askConfirm(
                    chatId,
                    if (targetOn) {
                        if (vi) "Bật phát Wi-Fi Hotspot (swlan0)?" else "Turn ON Wi-Fi Hotspot (swlan0)?"
                    } else {
                        if (vi) "Tắt phát Wi-Fi Hotspot? (Các thiết bị đang kết nối sẽ bị ngắt)" else "Turn OFF Wi-Fi Hotspot? (Connected clients will disconnect)"
                    },
                    vi,
                    editMsgId = msgId,
                    returnTarget = "wifi"
                ) {
                    SoftApController.setEnabled(targetOn).fold(
                        {
                            if (targetOn) (if (vi) "🟢 <b>Đã bật Wi-Fi Hotspot.</b> · <i>${stamp()}</i>" else "🟢 <b>Wi-Fi Hotspot ON.</b> · <i>${stamp()}</i>")
                            else (if (vi) "🔴 <b>Đã tắt Wi-Fi Hotspot.</b> · <i>${stamp()}</i>" else "🔴 <b>Wi-Fi Hotspot OFF.</b> · <i>${stamp()}</i>")
                        },
                        { "❌ ${esc(it.message ?: "Toggle failed")}" }
                    )
                }
            }
            "wifi:band:2.4", "wifi:band:5" -> {
                api.answerCallback(cbId)
                val to5 = cmd.endsWith(":5")
                val label = if (to5) "5 GHz" else "2.4 GHz"
                askConfirm(
                    chatId,
                    if (vi) "Chuyển băng tần Wi-Fi Hotspot sang <b>$label</b>?\n<i>(Tự nạp lại tại chỗ nếu đang phát)</i>"
                    else "Switch Wi-Fi Hotspot band to <b>$label</b>?\n<i>(Reloads in-place if active)</i>",
                    vi,
                    editMsgId = msgId,
                    returnTarget = "wifi"
                ) {
                    SoftApController.setBand(to5).fold(
                        {
                            val note = formatSoftApUpdateOutcome(it, vi)
                            if (vi) "✅ <b>Đã chuyển băng tần sang $label</b>$note · <i>${stamp()}</i>"
                            else "✅ <b>Band switched to $label</b>$note · <i>${stamp()}</i>"
                        },
                        { "❌ ${esc(it.message ?: "Band switch failed")}" }
                    )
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
            audit.log("BLOCKED_CMD", cmd, persist = true)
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
            "/signal" -> {
                api.sendChatAction(chatId)
                val sub = parts.getOrNull(1)?.lowercase(Locale.US)
                val (html, kb) = if (sub == "nbr" || sub == "neighbors") buildSignalNeighborsView(vi) else buildSignalView(vi)
                api.sendMessage(chatId, html, kb)
            }
            "/wifi" -> handleWifiCommand(chatId, raw, parts, vi)
            "/clients" -> {
                api.sendChatAction(chatId)
                val (html, kb) = buildClientsView(vi)
                api.sendMessage(chatId, html, kb)
            }
            "/data" -> {
                api.sendChatAction(chatId)
                val (html, kb) = buildDataView(vi)
                api.sendMessage(chatId, html, kb)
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
                audit.log("GET_FILE", path, persist = true)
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

    private suspend fun buildStatusContent(vi: Boolean): String = coroutineScope {
        val signalJob = async { runCatching { SignalTelemetryEngine(appCtx).readFastSummary() }.getOrDefault("--") }
        val dataJob = async { runCatching { DataUsageEngine(appCtx).readSnapshot(includeLiveSpeed = false) }.getOrNull() }
        val planJob = async { runCatching { CarrierPlanRepository.readLatestPlanFromInbox(appCtx) }.getOrNull() }
        val wifiJob = async { runCatching { SoftApController.readFastSummary() }.getOrDefault("--") }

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

        val sigStr = signalJob.await()
        val dataSnap = dataJob.await()
        val dataStr = if (dataSnap != null) {
            "${DataUsageEngine.formatDecimalBytes(dataSnap.cycleBytes)} / ${DataUsageEngine.formatDecimalBytes(dataSnap.cycleLimitBytes)} (${String.format(Locale.US, "%.1f", dataSnap.cyclePct)}%)"
        } else "--"
        val planInfo = planJob.await()
        val planLine = if (planInfo != null && !planInfo.noActivePlan) {
            buildList {
                planInfo.planName?.let { add(it) }
                planInfo.remainingLabel?.let { add(it.substringBefore(" (")) }
                CarrierPlanRepository.formatShortExpiry(planInfo)?.let { add("HSD $it") }
            }.joinToString(" · ").takeIf { it.isNotEmpty() }
        } else null
        val wifiStr = wifiJob.await()

        buildString {
            append(if (vi) "📊 <b>Trạng thái SCR01</b>\n" else "📊 <b>SCR01 Status</b>\n")
            append("<pre>")
            append("Root    : $rootStr · Up $uptime\n")
            append("RAM     : $ramFree / $ramTot\n")
            append("Pin     : ${cSnap.soc ?: "--"}% ($chgState) · ${cSnap.battTempC ?: "--"}°/${cSnap.chgTempC ?: "--"}°C\n")
            append((if (vi) "Sóng    : " else "Signal  : ") + "$sigStr\n")
            append("Data    : $dataStr\n")
            if (planLine != null) append((if (vi) "Gói     : " else "Plan    : ") + "$planLine\n")
            append("Wi-Fi   : $wifiStr\n")
            append("AdBlock : $dohStr\n")
            append("TTL     : sysctl=$ttlSysctl")
            append("</pre>\n<i>${stamp()}</i>")
        }
    }

    private suspend fun buildSignalView(vi: Boolean): Pair<String, JSONObject> {
        val snap = SignalTelemetryEngine(appCtx).readSnapshot(includeLiveSpeed = true)
        val extraRows = mutableListOf<List<Pair<String, String>>>()
        val nbrCount = snap.neighborCells.size + snap.secondaryCells.size
        if (nbrCount > 0) {
            extraRows.add(
                listOf((if (vi) "📶 Cell lân cận ($nbrCount)" else "📶 Neighbors ($nbrCount)") to "dash:signal_nbr")
            )
        }
        val opShort = buildString {
            append(snap.operatorName)
            snap.plmn?.let { append(" ($it)") }
            if (snap.isRoaming) append(" [R]")
        }
        val html = buildString {
            append("📡 <b>${if (vi) "Đo sóng" else "Signal"} — ${esc(snap.networkModeBadge)}</b> · ${esc(opShort)}\n")
            append("<pre>")
            val caParts = buildList {
                if (snap.caBands.isNotEmpty()) add(snap.caBands.joinToString("+"))
                snap.totalBandwidthMhz?.let { add(it) }
            }
            if (caParts.isNotEmpty()) append("CA / BW : ${caParts.joinToString(" · ")}\n")
            append(
                (if (vi) "Tốc độ  : " else "Speed   : ") +
                    "↓ ${RfFrequencyResolver.formatSpeed(snap.rxBytesPerSec)} · ↑ ${RfFrequencyResolver.formatSpeed(snap.txBytesPerSec)}"
            )
            snap.primaryCell?.let { p ->
                append("\n")
                append(formatCellBlock(p, snap.vendorMatchSummary))
            } ?: append(if (vi) "\n(Không có dữ liệu cell chính)" else "\n(No primary cell data)")
            snap.nrSecondaryCell?.let { nr ->
                append("\n")
                append(formatCellBlock(nr, null))
            }
            append("</pre>")
            if (snap.fromRootFallback) {
                append(
                    if (vi) "\n<i>⚠️ Location tắt (đọc qua Root).</i>"
                    else "\n<i>⚠️ Location OFF (Root fallback).</i>"
                )
            }
            append("\n<i>${stamp()}</i>")
        }
        return html to TelegramApiClient.buildSubPageKeyboardRows("signal", vi, extraRows)
    }

    private fun formatCellBlock(c: CellUiModel, vendor: String?): String = buildString {
        val role = when {
            c.isPrimary -> "PCC"
            c.isSecondary -> "SCC"
            else -> "NBR"
        }
        append("── ${c.techDetailLabel} ($role) · ${c.bandLabel} ──\n")
        val rfParts = buildList {
            c.frequencyMhz?.let { RfFrequencyResolver.formatFrequencyMhz(it)?.let { f -> add(f) } }
            c.bandwidthMhz?.let { add(it) }
            c.duplexMode?.let { add(it) }
        }
        if (rfParts.isNotEmpty()) append("RF      : ${rfParts.joinToString(" · ")}\n")
        val sigParts = buildList {
            c.rsrp?.let { add("RSRP ${it.roundToInt()}${SignalMapper.qualityEmoji(c.quality)}") }
            c.rsrq?.let { add("RSRQ ${it.roundToInt()}${SignalMapper.qualityEmoji(c.rsrqQuality)}") }
            c.sinr?.let { add("SINR ${it.roundToInt()}${SignalMapper.qualityEmoji(c.sinrQuality)}") }
        }
        if (sigParts.isNotEmpty()) append("Sóng    : ${sigParts.joinToString(" | ")}\n")
        val extraSig = buildList {
            c.rssi?.let { add("RSSI $it") }
            c.cqi?.let { add("CQI $it") }
            c.ta?.let { ta ->
                val dist = RfFrequencyResolver.formatDistance(c.estimatedDistanceMeters)
                add(if (dist != null) "TA $ta ($dist)" else "TA $ta")
            }
        }
        if (extraSig.isNotEmpty()) append("Chi tiết: ${extraSig.joinToString(" | ")}\n")
        val idParts = buildList {
            c.pci?.let { add("PCI $it") }
            c.arfcn?.let { add((if (c.rat == "NR") "ARFCN " else "EARFCN ") + it) }
            c.tacLac?.let { add("TAC $it") }
        }
        if (idParts.isNotEmpty()) append("Cell    : ${idParts.joinToString(" | ")}\n")
        c.cellIdLabel?.let { append("eNB/CID : $it\n") }
        if (!vendor.isNullOrBlank()) append("Vendor  : $vendor\n")
        if (endsWith('\n')) deleteCharAt(length - 1)
    }

    private suspend fun buildSignalNeighborsView(vi: Boolean): Pair<String, JSONObject> {
        val snap = SignalTelemetryEngine(appCtx).readSnapshot(includeLiveSpeed = false)
        val rows = buildList {
            snap.secondaryCells.forEach { add(it) }
            snap.neighborCells.forEach { add(it) }
        }
        val html = buildString {
            append(if (vi) "📶 <b>Cell phụ &amp; lân cận (${rows.size})</b>\n" else "📶 <b>Secondary &amp; Neighbor Cells (${rows.size})</b>\n")
            if (rows.isEmpty()) {
                append(if (vi) "<i>Không có cell lân cận nào.</i>" else "<i>No neighbor cells detected.</i>")
            } else {
                append("<pre>")
                rows.take(18).forEach { c ->
                    val rsrp = c.rsrp?.roundToInt()?.toString() ?: "--"
                    val rsrq = c.rsrq?.roundToInt()?.toString() ?: "--"
                    val sinr = c.sinr?.roundToInt()?.toString() ?: "--"
                    val pci = c.pci?.toString() ?: "--"
                    val arfcn = c.arfcn?.toString() ?: "--"
                    append("${SignalMapper.qualityEmoji(c.quality)} [${c.connectionRole}] ${c.rat} ${c.bandLabel} PCI:$pci\n")
                    append("   RSRP:$rsrp RSRQ:$rsrq SINR:$sinr ARFCN:$arfcn\n")
                }
                if (rows.size > 18) append("... +${rows.size - 18} more")
                append("</pre>")
            }
            append("\n<i>${stamp()}</i>")
        }
        val extra = listOf(listOf((if (vi) "⬅️ Quay lại Đo sóng" else "⬅️ Back to Signal") to "dash:signal"))
        return html to TelegramApiClient.buildSubPageKeyboardRows("signal_nbr", vi, extra)
    }

    private suspend fun buildWifiView(vi: Boolean, revealedPass: String? = null): Pair<String, JSONObject> {
        val snap = SoftApController.readSnapshot()
        val s = snap.state
        val html = formatWifiSummaryHtml(snap, vi, revealedPass)
        val toggleLabel = if (s.active) {
            if (vi) "🔴 Tắt" else "🔴 OFF"
        } else {
            if (vi) "🟢 Bật" else "🟢 ON"
        }
        val passBtn = if (revealedPass != null) {
            (if (vi) "🙈 Ẩn MK" else "🙈 Hide pass") to "dash:wifi"
        } else {
            (if (vi) "👁 Xem MK" else "👁 Show pass") to "quick:wifi:pass_show"
        }
        val extraRows = listOf(
            listOf(
                passBtn,
                (if (vi) "👥 Clients (${snap.clients.size})" else "👥 Clients (${snap.clients.size})") to "dash:clients"
            ),
            listOf(
                toggleLabel to "quick:wifi:toggle",
                (if (s.bandCode == 1) "• 2.4G •" else "2.4G") to "quick:wifi:band:2.4",
                (if (s.bandCode == 2) "• 5G •" else "5G") to "quick:wifi:band:5"
            )
        )
        return html to TelegramApiClient.buildSubPageKeyboardRows("wifi", vi, extraRows)
    }

    private fun formatWifiSummaryHtml(snap: SoftApSnapshot, vi: Boolean, revealedPass: String? = null): String {
        val s = snap.state
        return buildString {
            append("📶 <b>Wi-Fi Hotspot</b>\n")
            append("<pre>")
            val stateStr = if (s.active) "ON (swlan0)" else "OFF"
            val chStr = buildList {
                s.channel?.let { add("CH $it") }
                s.freqMhz?.let { add("$it MHz") }
            }.joinToString(" · ")
            val bandFull = if (chStr.isNotEmpty()) "${s.bandLabel} ($chStr)" else s.bandLabel
            val maxStr = s.maxClients?.let { "/$it" }.orEmpty()
            append("TT   : $stateStr\n")
            append("SSID : ${esc(s.ssid)}\n")
            append("Band : $bandFull\n")
            append("Sec  : ${s.security}${if (s.hidden) " (Hidden)" else ""} · ${snap.clients.size}$maxStr thiết bị")
            if (snap.clients.isNotEmpty()) {
                append("\n── ${if (vi) "Đang kết nối" else "Connected"} ──\n")
                snap.clients.take(15).forEachIndexed { idx, c ->
                    val ip = c.ip ?: "--"
                    val sig = c.signalDbm?.let { "${it}dBm" } ?: "--"
                    append("${idx + 1}. $ip · ${c.mac} · $sig\n")
                }
                if (snap.clients.size > 15) append("... +${snap.clients.size - 15}")
                if (endsWith('\n')) deleteCharAt(length - 1)
            }
            append("</pre>")
            if (revealedPass != null) {
                append("\n🔑 <b>${if (vi) "Mật khẩu" else "Password"}:</b> <tg-spoiler><code>${esc(revealedPass)}</code></tg-spoiler>")
            }
            append("\n<i>${if (vi) "Đổi: /wifi ssid|pass|config" else "Edit: /wifi ssid|pass|config"} · ${stamp()}</i>")
        }
    }

    private suspend fun buildClientsView(vi: Boolean): Pair<String, JSONObject> {
        val snap = SoftApController.readSnapshot()
        val html = buildString {
            append(if (vi) "👥 <b>Thiết bị đang kết nối (${snap.clients.size})</b>\n" else "👥 <b>Connected Clients (${snap.clients.size})</b>\n")
            if (snap.clients.isEmpty()) {
                append(if (vi) "<i>Chưa có thiết bị nào kết nối vào swlan0.</i>" else "<i>No clients connected on swlan0.</i>")
            } else {
                append("<pre>")
                snap.clients.take(20).forEachIndexed { idx, c ->
                    val ip = c.ip ?: "--"
                    val sig = c.signalDbm?.let { "$it dBm" } ?: "--"
                    val rx = c.rxBytes?.let { HardwareParsers.formatBytes(it) } ?: "--"
                    val tx = c.txBytes?.let { HardwareParsers.formatBytes(it) } ?: "--"
                    val dur = SoftApController.formatDuration(c.connectedSec)
                    append("${idx + 1}. $ip (${c.mac})\n")
                    if (!c.hostname.isNullOrBlank()) append("   Name: ${esc(c.hostname)}\n")
                    append("   RSSI:$sig · ↓$tx ↑$rx · $dur\n")
                }
                if (snap.clients.size > 20) append("... +${snap.clients.size - 20} more\n")
                append("</pre>")
            }
            append("\n<i>${stamp()}</i>")
        }
        val extra = listOf(listOf((if (vi) "⬅️ Quay lại Wi-Fi" else "⬅️ Back to Wi-Fi") to "dash:wifi"))
        return html to TelegramApiClient.buildSubPageKeyboardRows("clients", vi, extra)
    }

    private suspend fun handleWifiCommand(chatId: String, raw: String, parts: List<String>, vi: Boolean) {
        val sub = parts.getOrNull(1)?.lowercase(Locale.US)
        when (sub) {
            null, "status" -> {
                api.sendChatAction(chatId)
                val (html, kb) = buildWifiView(vi)
                api.sendMessage(chatId, html, kb)
            }
            "on", "off" -> {
                val enable = sub == "on"
                askConfirm(
                    chatId,
                    if (enable) {
                        if (vi) "Bật phát Wi-Fi Hotspot (swlan0)?" else "Turn ON Wi-Fi Hotspot (swlan0)?"
                    } else {
                        if (vi) "Tắt phát Wi-Fi Hotspot? (Các thiết bị đang kết nối sẽ bị ngắt)" else "Turn OFF Wi-Fi Hotspot? (Connected clients will disconnect)"
                    },
                    vi
                ) {
                    SoftApController.setEnabled(enable).fold(
                        {
                            if (enable) (if (vi) "🟢 <b>Đã bật Wi-Fi Hotspot.</b> · <i>${stamp()}</i>" else "🟢 <b>Wi-Fi Hotspot ON.</b> · <i>${stamp()}</i>")
                            else (if (vi) "🔴 <b>Đã tắt Wi-Fi Hotspot.</b> · <i>${stamp()}</i>" else "🔴 <b>Wi-Fi Hotspot OFF.</b> · <i>${stamp()}</i>")
                        },
                        { "❌ ${esc(it.message ?: "Toggle failed")}" }
                    )
                }
            }
            "band" -> {
                val b = parts.getOrNull(2)?.lowercase(Locale.US)
                val to5 = when (b) {
                    "2.4", "2.4ghz", "2" -> false
                    "5", "5ghz" -> true
                    else -> {
                        api.sendMessage(chatId, if (vi) "Cú pháp: <code>/wifi band 2.4|5</code>" else "Syntax: <code>/wifi band 2.4|5</code>")
                        return
                    }
                }
                val label = if (to5) "5 GHz" else "2.4 GHz"
                askConfirm(
                    chatId,
                    if (vi) "Chuyển băng tần Wi-Fi Hotspot sang <b>$label</b>?" else "Switch Wi-Fi Hotspot band to <b>$label</b>?",
                    vi
                ) {
                    SoftApController.setBand(to5).fold(
                        {
                            val note = formatSoftApUpdateOutcome(it, vi)
                            if (vi) "✅ <b>Đã chuyển sang $label</b>$note · <i>${stamp()}</i>"
                            else "✅ <b>Switched to $label</b>$note · <i>${stamp()}</i>"
                        },
                        { "❌ ${esc(it.message ?: "Band switch failed")}" }
                    )
                }
            }
            "ssid" -> {
                val newSsid = extractAfterSubcommand(raw, 2)
                if (newSsid.isEmpty() || !SoftApController.isValidSsid(newSsid)) {
                    api.sendMessage(
                        chatId,
                        if (vi) "Cú pháp: <code>/wifi ssid &lt;tên_mới&gt;</code> (1–32 byte UTF-8)"
                        else "Syntax: <code>/wifi ssid &lt;new_name&gt;</code> (1–32 UTF-8 bytes)"
                    )
                    return
                }
                askConfirm(
                    chatId,
                    if (vi) "Đổi tên Wi-Fi (SSID) thành <b>${esc(newSsid)}</b>?\n<i>(Giữ nguyên mật khẩu &amp; băng tần)</i>"
                    else "Change Wi-Fi SSID to <b>${esc(newSsid)}</b>?\n<i>(Preserves password &amp; band)</i>",
                    vi
                ) {
                    SoftApController.updateConfig(newSsid = newSsid, newPassphrase = null).fold(
                        {
                            val note = formatSoftApUpdateOutcome(it, vi)
                            if (vi) "✅ <b>Đã đổi SSID:</b> <code>${esc(newSsid)}</code>$note · <i>${stamp()}</i>"
                            else "✅ <b>SSID updated:</b> <code>${esc(newSsid)}</code>$note · <i>${stamp()}</i>"
                        },
                        { "❌ ${esc(it.message ?: "Update failed")}" }
                    )
                }
            }
            "pass" -> {
                val newPass = extractAfterSubcommand(raw, 2)
                if (!SoftApController.isValidPassphrase(newPass)) {
                    api.sendMessage(
                        chatId,
                        if (vi) "Cú pháp: <code>/wifi pass &lt;mật_khẩu_mới&gt;</code> (8–63 ký tự ASCII)"
                        else "Syntax: <code>/wifi pass &lt;new_password&gt;</code> (8–63 printable ASCII chars)"
                    )
                    return
                }
                val masked = "•••• (${newPass.length} ${if (vi) "ký tự" else "chars"})"
                askConfirm(
                    chatId,
                    if (vi) "Đổi mật khẩu Wi-Fi thành <b>$masked</b>?\n<i>(Giữ nguyên SSID &amp; băng tần)</i>"
                    else "Change Wi-Fi password to <b>$masked</b>?\n<i>(Preserves SSID &amp; band)</i>",
                    vi
                ) {
                    // NEVER log passphrase in audit log!
                    SoftApController.updateConfig(newSsid = null, newPassphrase = newPass).fold(
                        {
                            val note = formatSoftApUpdateOutcome(it, vi)
                            if (vi) "✅ <b>Đã đổi mật khẩu Wi-Fi</b> ($masked)$note · <i>${stamp()}</i>"
                            else "✅ <b>Wi-Fi password updated</b> ($masked)$note · <i>${stamp()}</i>"
                        },
                        { "❌ ${esc(it.message ?: "Update failed")}" }
                    )
                }
            }
            "config" -> {
                val parsed = parseWifiConfigArgs(raw)
                if (parsed == null) {
                    api.sendMessage(
                        chatId,
                        if (vi) "Cú pháp: <code>/wifi config &lt;SSID&gt; &lt;mật_khẩu&gt;</code>\n<i>(Mật khẩu 8–63 ký tự, không khoảng trắng; nếu SSID có dấu cách hãy dùng /wifi ssid rồi /wifi pass)</i>"
                        else "Syntax: <code>/wifi config &lt;SSID&gt; &lt;password&gt;</code>\n<i>(Use /wifi ssid and /wifi pass separately if password contains spaces)</i>"
                    )
                    return
                }
                val (newSsid, newPass) = parsed
                val masked = "•••• (${newPass.length} ${if (vi) "ký tự" else "chars"})"
                askConfirm(
                    chatId,
                    if (vi) "Đổi Wi-Fi thành:\n• SSID: <b>${esc(newSsid)}</b>\n• Pass: <b>$masked</b>\n<i>(Giữ nguyên băng tần)</i>"
                    else "Update Wi-Fi config:\n• SSID: <b>${esc(newSsid)}</b>\n• Pass: <b>$masked</b>\n<i>(Preserves band)</i>",
                    vi
                ) {
                    // NEVER log passphrase in audit log!
                    SoftApController.updateConfig(newSsid = newSsid, newPassphrase = newPass).fold(
                        {
                            val note = formatSoftApUpdateOutcome(it, vi)
                            if (vi) "✅ <b>Đã cập nhật Wi-Fi:</b> <code>${esc(newSsid)}</code> ($masked)$note · <i>${stamp()}</i>"
                            else "✅ <b>Wi-Fi updated:</b> <code>${esc(newSsid)}</code> ($masked)$note · <i>${stamp()}</i>"
                        },
                        { "❌ ${esc(it.message ?: "Update failed")}" }
                    )
                }
            }
            else -> api.sendMessage(
                chatId,
                if (vi) "Cú pháp:\n• <code>/wifi</code> — xem trạng thái\n• <code>/wifi on|off</code>\n• <code>/wifi band 2.4|5</code>\n• <code>/wifi ssid &lt;tên&gt;</code>\n• <code>/wifi pass &lt;mật_khẩu&gt;</code>\n• <code>/wifi config &lt;SSID&gt; &lt;pass&gt;</code>"
                else "Syntax:\n• <code>/wifi</code> — status\n• <code>/wifi on|off</code>\n• <code>/wifi band 2.4|5</code>\n• <code>/wifi ssid &lt;name&gt;</code>\n• <code>/wifi pass &lt;password&gt;</code>\n• <code>/wifi config &lt;SSID&gt; &lt;pass&gt;</code>"
            )
        }
    }

    private fun formatSoftApUpdateOutcome(code: String, vi: Boolean): String = when (code) {
        "updated_restarted" -> if (vi) " (đã khởi động lại Hotspot)" else " (Hotspot restarted)"
        "updated_restart_failed" -> if (vi) " (đã lưu, hãy bật lại Hotspot thủ công)" else " (saved, please re-enable Hotspot manually)"
        else -> ""
    }

    private suspend fun buildDataView(vi: Boolean): Pair<String, JSONObject> = coroutineScope {
        val snapJob = async { DataUsageEngine(appCtx).readSnapshot(includeLiveSpeed = true) }
        val profile = CarrierPlanRepository.detectCarrierProfile(appCtx)
        val planJob = async { CarrierPlanRepository.readLatestPlanFromInbox(appCtx, profile) }

        val snap = snapJob.await()
        val plan = planJob.await()

        val today = DataUsageEngine.formatDecimalBytes(snap.todayBytes)
        val d3 = DataUsageEngine.formatDecimalBytes(snap.threeDayBytes)
        val d3Max = DataUsageEngine.formatDecimalBytes(snap.threeDayLimitBytes)
        val cyc = DataUsageEngine.formatDecimalBytes(snap.cycleBytes)
        val cycMax = DataUsageEngine.formatDecimalBytes(snap.cycleLimitBytes)
        val rx = RfFrequencyResolver.formatSpeed(snap.rxBytesPerSec)
        val tx = RfFrequencyResolver.formatSpeed(snap.txBytesPerSec)
        val syncNote = if (snap.syncedFromMhs) {
            if (vi) "Đồng bộ MHSHome" else "Synced MHSHome"
        } else {
            if (vi) "Hạn mức mặc định" else "Default limits"
        }

        val html = buildString {
            append("📈 <b>Data Usage</b>\n<pre>")
            append((if (vi) "Hôm nay : " else "Today   : ") + "$today\n")
            append((if (vi) "3 ngày  : " else "3 days  : ") + "$d3 / $d3Max (${String.format(Locale.US, "%.1f", snap.threeDayPct)}%) [${snap.threeDayLabel}]\n")
            append((if (vi) "Chu kỳ  : " else "Cycle   : ") + "$cyc / $cycMax (${String.format(Locale.US, "%.1f", snap.cyclePct)}%) [${snap.cycleLabel}]\n")
            append((if (vi) "Tốc độ  : " else "Speed   : ") + "↓ $rx · ↑ $tx")
            append("\n────────────────────────\n")
            when {
                plan == null -> {
                    append(if (vi) "Gói     : (chưa có SMS tra cứu)" else "Plan    : (no carrier SMS yet)")
                }
                plan.noActivePlan -> {
                    append((if (vi) "Gói     : " else "Plan    : ") + "${plan.carrierName} — ${if (vi) "Không có gói" else "None"}\n")
                    append("SMS lúc : ${CarrierPlanRepository.formatSmsStamp(plan.smsDateMs)}")
                }
                else -> {
                    val countdown = CarrierPlanRepository.formatExpiryCountdown(plan.expiryEpochMs, isVi = vi)
                    val title = plan.planName?.let { "$it (${plan.carrierName})" } ?: "${plan.carrierName} (${plan.shortcode})"
                    append((if (vi) "Gói     : " else "Plan    : ") + "$title\n")
                    plan.remainingLabel?.let { append((if (vi) "Còn lại : " else "Left    : ") + "$it\n") }
                    plan.expiryText?.let {
                        append((if (vi) "Hết hạn : " else "Expires : ") + it)
                        if (countdown.isNotEmpty()) append(" ($countdown)")
                        append("\n")
                    }
                    append("SMS lúc : ${CarrierPlanRepository.formatSmsStamp(plan.smsDateMs)}")
                }
            }
            append("</pre>\n<i>$syncNote · ${stamp()}</i>")
        }

        val extra = if (profile != null) {
            listOf(
                listOf(
                    (if (vi) "📩 Tra gói (${profile.keyword} → ${profile.shortcode})"
                    else "📩 Check plan (${profile.keyword} → ${profile.shortcode})") to "quick:data:query_plan"
                )
            )
        } else {
            emptyList()
        }
        html to TelegramApiClient.buildSubPageKeyboardRows("data", vi, extra)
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
        • /status — Trạng thái nhanh (RAM, pin, sóng, data, Wi-Fi)
        • /signal — Đo sóng 4G/5G chi tiết (<code>/signal nbr</code>: cell lân cận)
        • /data — Data Usage (hôm nay, 3 ngày, chu kỳ tháng)
        • /clients — Chi tiết thiết bị đang kết nối Wi-Fi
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
        • /wifi <code>on|off|band 2.4|5</code> — Bật/tắt &amp; băng tần
        • /wifi ssid <code>&lt;tên_mới&gt;</code> — Đổi SSID (có dấu cách OK)
        • /wifi pass <code>&lt;mật_khẩu&gt;</code> — Đổi mật khẩu (ẩn)
        • /wifi config <code>&lt;SSID&gt; &lt;pass&gt;</code> — Đổi cả hai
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
        • /status — Fast overview (RAM, battery, signal, data, Wi-Fi)
        • /signal — Detailed 4G/5G telemetry (<code>/signal nbr</code>: neighbors)
        • /data — Data Usage (today, 3-day, monthly cycle)
        • /clients — Connected Wi-Fi clients detail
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
        • /wifi <code>on|off|band 2.4|5</code> — Hotspot &amp; band
        • /wifi ssid <code>&lt;new_name&gt;</code> — Change SSID
        • /wifi pass <code>&lt;new_pass&gt;</code> — Change password (masked)
        • /wifi config <code>&lt;SSID&gt; &lt;pass&gt;</code> — Change both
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

    private fun askConfirm(
        chatId: String,
        htmlDesc: String,
        vi: Boolean,
        editMsgId: Long = -1L,
        returnTarget: String? = null,
        action: suspend () -> String
    ) {
        val pending = confirmStore.create(htmlDesc, returnTarget = returnTarget, action = action)
        val header = if (vi) "⚠️ <b>Xác nhận</b>\n" else "⚠️ <b>Confirm</b>\n"
        val kb = TelegramApiClient.buildConfirmKeyboard(pending.nonce, vi)
        if (editMsgId > 0) {
            api.editMessageText(chatId, editMsgId, "$header$htmlDesc", kb)
        } else {
            api.sendMessage(chatId, "$header$htmlDesc", kb)
        }
    }

    companion object {
        val BANNED_COMMANDS = setOf("/sh", "/shell", "/exec", "/bash", "/su", "/cmd")
        val REMOVED_COMMANDS = setOf(
            "/ttl", "/mobile", "/reconnect",
            "/rename", "/trust", "/block", "/unblock"
        )
        private val PHONE_REGEX = Regex("^\\+?[0-9*#]{3,20}$")

        /** Extracts substring after skipping `skipTokens` whitespace-separated tokens (preserves spaces inside remainder). */
        internal fun extractAfterSubcommand(raw: String, skipTokens: Int): String {
            var idx = 0
            val s = raw.trim()
            var skipped = 0
            while (skipped < skipTokens && idx < s.length) {
                while (idx < s.length && s[idx].isWhitespace()) idx++
                while (idx < s.length && !s[idx].isWhitespace()) idx++
                skipped++
            }
            while (idx < s.length && s[idx].isWhitespace()) idx++
            return s.substring(idx).trim()
        }

        /** Parses `/wifi config <SSID> <password>` (supports spaces inside SSID; trailing token is password). */
        internal fun parseWifiConfigArgs(raw: String): Pair<String, String>? {
            val rest = extractAfterSubcommand(raw, 2)
            val lastSpace = rest.indexOfLast { it.isWhitespace() }
            if (lastSpace <= 0) return null
            val ssid = rest.substring(0, lastSpace).trim()
            val pass = rest.substring(lastSpace).trim()
            if (!SoftApController.isValidSsid(ssid) || !SoftApController.isValidPassphrase(pass)) return null
            return ssid to pass
        }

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
