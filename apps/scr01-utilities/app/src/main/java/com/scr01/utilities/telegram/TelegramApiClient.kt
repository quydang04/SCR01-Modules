package com.scr01.utilities.telegram

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class TelegramApiClient(private val tokenProvider: () -> String) {

    private val shortClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val pollClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val octetType = "application/octet-stream".toMediaType()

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

    fun getUpdates(offset: Long, timeoutSec: Int = 30): Result<JSONArray> = runCatching {
        val url = "${baseUrl()}/getUpdates?timeout=$timeoutSec&offset=$offset"
        val req = Request.Builder().url(url).get().build()
        pollClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            if (!json.optBoolean("ok", false)) error("API error")
            json.optJSONArray("result") ?: JSONArray()
        }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Network error")) }

    fun sendMessage(chatId: String, text: String, replyMarkup: JSONObject? = null): Result<Boolean> = runCatching {
        val payload = JSONObject()
            .put("chat_id", chatId)
            .put("text", text.take(4000))
        if (replyMarkup != null) payload.put("reply_markup", replyMarkup)
        val req = Request.Builder()
            .url("${baseUrl()}/sendMessage")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        shortClient.newCall(req).execute().use { resp -> resp.isSuccessful }
    }.recoverCatching { throw IllegalStateException(TelegramAuditLogger.redact(it.message ?: "Send failed")) }

    fun answerCallback(callbackId: String, text: String): Result<Boolean> = runCatching {
        val payload = JSONObject()
            .put("callback_query_id", callbackId)
            .put("text", text.take(180))
        val req = Request.Builder()
            .url("${baseUrl()}/answerCallbackQuery")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        shortClient.newCall(req).execute().use { resp -> resp.isSuccessful }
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

        fun buildConfirmKeyboard(nonce: String): JSONObject {
            val confirmBtn = JSONObject().put("text", "✅ Confirm").put("callback_data", "confirm:$nonce")
            val cancelBtn = JSONObject().put("text", "❌ Cancel").put("callback_data", "cancel:$nonce")
            val row = JSONArray().put(confirmBtn).put(cancelBtn)
            return JSONObject().put("inline_keyboard", JSONArray().put(row))
        }

        fun buildMainMenuKeyboard(): JSONObject {
            val rows = JSONArray()
                .put(JSONArray()
                    .put(JSONObject().put("text", "📊 Status").put("callback_data", "cmd:/status"))
                    .put(JSONObject().put("text", "🌡 HW").put("callback_data", "cmd:/hw")))
                .put(JSONArray()
                    .put(JSONObject().put("text", "📶 Net/TTL").put("callback_data", "cmd:/net"))
                    .put(JSONObject().put("text", "👥 Clients").put("callback_data", "cmd:/clients")))
                .put(JSONArray()
                    .put(JSONObject().put("text", "💾 Data").put("callback_data", "cmd:/data"))
                    .put(JSONObject().put("text", "💬 SMS").put("callback_data", "cmd:/sms")))
                .put(JSONArray()
                    .put(JSONObject().put("text", "☀️ Wake").put("callback_data", "cmd:/wake"))
                    .put(JSONObject().put("text", "🌙 Sleep").put("callback_data", "cmd:/sleep")))
            return JSONObject().put("inline_keyboard", rows)
        }
    }
}
