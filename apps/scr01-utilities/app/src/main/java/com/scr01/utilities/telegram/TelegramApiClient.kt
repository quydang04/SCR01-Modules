package com.scr01.utilities.telegram

import com.scr01.utilities.net.SharedHttpClients
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TelegramApiClient(private val tokenProvider: () -> String) {

    private val shortClient = SharedHttpClients.telegramApiClient
    private val pollClient = SharedHttpClients.telegramPollClient

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val octetType = "application/octet-stream".toMediaType()

    @Volatile
    private var activePollCall: okhttp3.Call? = null

    fun cancelActivePoll() {
        activePollCall?.cancel()
        activePollCall = null
    }

    private fun baseUrl(): String {
        val tok = tokenProvider()
        require(tok.isNotEmpty()) { "Bot token empty" }
        return "https://api.telegram.org/bot$tok"
    }

    private fun fileBaseUrl(): String {
        val tok = tokenProvider()
        require(tok.isNotEmpty()) { "Bot token empty" }
        return "https://api.telegram.org/file/bot$tok"
    }

    private fun executeWithSingleRetry(req: Request): Response {
        return try {
            shortClient.newCall(req).execute()
        } catch (first: IOException) {
            SharedHttpClients.evictTelegramConnections()
            shortClient.newCall(req).execute()
        }
    }

    fun getUpdates(offset: Long, timeoutSec: Int = 20): Result<JSONArray> = runCatching {
        val url = "${baseUrl()}/getUpdates?timeout=$timeoutSec&offset=$offset&allowed_updates=%5B%22message%22,%22callback_query%22%5D"
        val req = Request.Builder().url(url).get().build()
        val call = pollClient.newCall(req)
        activePollCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string().orEmpty())
                if (!json.optBoolean("ok", false)) error("API error")
                json.optJSONArray("result") ?: JSONArray()
            }
        } finally {
            if (activePollCall === call) activePollCall = null
        }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Network error")) }

    fun sendMessage(
        chatId: String,
        text: String,
        replyMarkup: JSONObject? = null,
        parseMode: String? = "HTML"
    ): Result<Long?> = runCatching {
        val payload = JSONObject()
            .put("chat_id", chatId)
            .put("text", text.take(4000))
            .put("disable_web_page_preview", true)
        if (!parseMode.isNullOrBlank()) payload.put("parse_mode", parseMode)
        if (replyMarkup != null) payload.put("reply_markup", replyMarkup)
        val req = Request.Builder()
            .url("${baseUrl()}/sendMessage")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        executeWithSingleRetry(req).use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            JSONObject(bodyStr).optJSONObject("result")?.optLong("message_id")
        }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Send failed")) }

    suspend fun sendMessageFast(
        chatId: String,
        text: String,
        callTimeoutMs: Long = 1_400L,
        parseMode: String? = "HTML"
    ): Result<Long?> = runCatching {
        val payload = JSONObject()
            .put("chat_id", chatId)
            .put("text", text.take(4000))
            .put("disable_web_page_preview", true)
        if (!parseMode.isNullOrBlank()) payload.put("parse_mode", parseMode)
        val req = Request.Builder()
            .url("${baseUrl()}/sendMessage")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        val call = SharedHttpClients.newFastTelegramClient(callTimeoutMs).newCall(req)
        suspendCancellableCoroutine<Long?> { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { resp ->
                            val bodyStr = resp.body?.string().orEmpty()
                            if (!resp.isSuccessful) {
                                if (cont.isActive) cont.resumeWithException(IllegalStateException("HTTP ${resp.code}"))
                                return
                            }
                            val msgId = JSONObject(bodyStr).optJSONObject("result")?.optLong("message_id")
                            if (cont.isActive) cont.resume(msgId)
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            })
        }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Fast send failed")) }

    fun editMessageText(
        chatId: String,
        messageId: Long,
        text: String,
        replyMarkup: JSONObject? = null,
        parseMode: String? = "HTML"
    ): Result<Boolean> = runCatching {
        val payload = JSONObject()
            .put("chat_id", chatId)
            .put("message_id", messageId)
            .put("text", text.take(4000))
            .put("disable_web_page_preview", true)
        if (!parseMode.isNullOrBlank()) payload.put("parse_mode", parseMode)
        if (replyMarkup != null) payload.put("reply_markup", replyMarkup)
        val req = Request.Builder()
            .url("${baseUrl()}/editMessageText")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        executeWithSingleRetry(req).use { resp ->
            if (resp.isSuccessful) return@use true
            val bodyStr = resp.body?.string().orEmpty()
            // Treat unchanged text gracefully when user taps Refresh quickly
            if (resp.code == 400 && bodyStr.contains("message is not modified", ignoreCase = true)) {
                return@use true
            }
            false
        }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Edit failed")) }

    fun sendChatAction(chatId: String, action: String = "typing"): Result<Boolean> = runCatching {
        val payload = JSONObject()
            .put("chat_id", chatId)
            .put("action", action)
        val req = Request.Builder()
            .url("${baseUrl()}/sendChatAction")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        shortClient.newCall(req).execute().use { resp -> resp.isSuccessful }
    }

    fun setMyCommands(commands: List<Pair<String, String>>): Result<Boolean> = runCatching {
        val arr = JSONArray()
        commands.forEach { (cmd, desc) ->
            arr.put(JSONObject().put("command", cmd).put("description", desc.take(256)))
        }
        val payload = JSONObject().put("commands", arr)
        val req = Request.Builder()
            .url("${baseUrl()}/setMyCommands")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        shortClient.newCall(req).execute().use { resp -> resp.isSuccessful }
    }

    fun answerCallback(callbackId: String, text: String = ""): Result<Boolean> = runCatching {
        val payload = JSONObject().put("callback_query_id", callbackId)
        if (text.isNotEmpty()) payload.put("text", text.take(180))
        val req = Request.Builder()
            .url("${baseUrl()}/answerCallbackQuery")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        executeWithSingleRetry(req).use { resp -> resp.isSuccessful }
    }

    fun sendDocument(chatId: String, file: File, caption: String = ""): Result<Boolean> = runCatching {
        if (!file.exists() || file.length() > MAX_FILE_BYTES) error("File missing or > 20 MB")
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId)
            .addFormDataPart("caption", caption.take(500))
            .addFormDataPart("document", file.name, file.asRequestBody(octetType))
            .build()
        val req = Request.Builder()
            .url("${baseUrl()}/sendDocument")
            .post(body)
            .build()
        shortClient.newCall(req).execute().use { resp -> resp.isSuccessful }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Upload failed")) }

    fun downloadTelegramFile(fileId: String, targetFile: File): Result<Long> = runCatching {
        val infoReq = Request.Builder().url("${baseUrl()}/getFile?file_id=$fileId").get().build()
        val remotePath = shortClient.newCall(infoReq).execute().use { resp ->
            if (!resp.isSuccessful) error("getFile HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            json.getJSONObject("result").getString("file_path")
        }
        val dlReq = Request.Builder().url("${fileBaseUrl()}/$remotePath").get().build()
        shortClient.newCall(dlReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Download HTTP ${resp.code}")
            val body = resp.body ?: error("Empty body")
            var written = 0L
            body.byteStream().use { input ->
                targetFile.outputStream().use { output ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        written += n
                        if (written > MAX_FILE_BYTES) {
                            targetFile.delete()
                            error("File exceeds 20 MB limit")
                        }
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            written
        }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Download failed")) }

    companion object {
        const val MAX_FILE_BYTES = 20L * 1024L * 1024L

        fun escapeHtml(input: String): String = input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

        fun buildConfirmKeyboard(nonce: String, isVi: Boolean = true): JSONObject {
            val confirmBtn = JSONObject()
                .put("text", if (isVi) "✅ Đồng ý" else "✅ Confirm")
                .put("callback_data", "confirm:$nonce")
            val cancelBtn = JSONObject()
                .put("text", if (isVi) "❌ Hủy" else "❌ Cancel")
                .put("callback_data", "cancel:$nonce")
            return JSONObject().put("inline_keyboard", JSONArray().put(JSONArray().put(confirmBtn).put(cancelBtn)))
        }

        fun buildMainMenuKeyboard(isVi: Boolean = true): JSONObject {
            val rows = JSONArray()
                .put(JSONArray()
                    .put(JSONObject().put("text", if (isVi) "📊 Trạng thái" else "📊 Status").put("callback_data", "dash:status"))
                    .put(JSONObject().put("text", if (isVi) "📡 Đo sóng" else "📡 Signal").put("callback_data", "dash:signal")))
                .put(JSONArray()
                    .put(JSONObject().put("text", if (isVi) "📶 Wi-Fi" else "📶 Wi-Fi").put("callback_data", "dash:wifi"))
                    .put(JSONObject().put("text", if (isVi) "📈 Data Usage" else "📈 Data Usage").put("callback_data", "dash:data")))
                .put(JSONArray()
                    .put(JSONObject().put("text", if (isVi) "🌐 Mạng & TTL" else "🌐 Net & TTL").put("callback_data", "dash:net"))
                    .put(JSONObject().put("text", if (isVi) "🌡 Phần cứng" else "🌡 Hardware").put("callback_data", "dash:hw")))
                .put(JSONArray()
                    .put(JSONObject().put("text", if (isVi) "🔋 Pin & Nhiệt" else "🔋 Battery").put("callback_data", "dash:thermal"))
                    .put(JSONObject().put("text", if (isVi) "🛡️ AdBlock DoH" else "🛡️ AdBlock DoH").put("callback_data", "dash:adblock")))
                .put(JSONArray()
                    .put(JSONObject().put("text", if (isVi) "💬 Tin nhắn SMS" else "💬 SMS").put("callback_data", "dash:sms"))
                    .put(JSONObject().put("text", if (isVi) "❓ Hướng dẫn" else "❓ Help").put("callback_data", "dash:help")))
                .put(JSONArray()
                    .put(JSONObject().put("text", if (isVi) "☀️ Bật màn hình" else "☀️ Wake").put("callback_data", "quick:/wake"))
                    .put(JSONObject().put("text", if (isVi) "🌙 Tắt màn hình" else "🌙 Sleep").put("callback_data", "quick:/sleep")))
            return JSONObject().put("inline_keyboard", rows)
        }

        fun buildSubPageKeyboard(
            refreshTarget: String,
            isVi: Boolean = true,
            extraRow: List<Pair<String, String>> = emptyList()
        ): JSONObject = buildSubPageKeyboardRows(
            refreshTarget = refreshTarget,
            isVi = isVi,
            extraRows = if (extraRow.isEmpty()) emptyList() else listOf(extraRow)
        )

        fun buildSubPageKeyboardRows(
            refreshTarget: String,
            isVi: Boolean = true,
            extraRows: List<List<Pair<String, String>>> = emptyList()
        ): JSONObject {
            val rows = JSONArray()
            extraRows.forEach { rowItems ->
                if (rowItems.isEmpty()) return@forEach
                val extra = JSONArray()
                rowItems.forEach { (label, cbData) ->
                    extra.put(JSONObject().put("text", label).put("callback_data", cbData))
                }
                rows.put(extra)
            }
            rows.put(JSONArray()
                .put(JSONObject().put("text", if (isVi) "🔄 Làm mới" else "🔄 Refresh").put("callback_data", "dash:$refreshTarget"))
                .put(JSONObject().put("text", if (isVi) "⬅️ Menu chính" else "⬅️ Menu").put("callback_data", "dash:menu")))
            return JSONObject().put("inline_keyboard", rows)
        }
    }
}
