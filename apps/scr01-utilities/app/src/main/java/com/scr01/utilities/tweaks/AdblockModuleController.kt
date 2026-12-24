package com.scr01.utilities.tweaks

import android.content.Context
import com.scr01.utilities.R
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object AdblockModuleController {

    private const val MOD_DIR = "/data/adb/modules/scr01_adblock"
    private const val HOSTS_PATH = "$MOD_DIR/system/etc/hosts"
    private const val DISABLE_FLAG = "$MOD_DIR/disable"
    private const val MODULE_PROP = "$MOD_DIR/module.prop"
    private const val MAX_HOSTS_BYTES = 5 * 1024 * 1024 // 5 MB cap for 2.31 GiB RAM & fast dnsmasq reload
    private const val STEVENBLACK_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun isEnabled(): Boolean = withContext(Dispatchers.IO) {
        val api = RootBridge.api ?: return@withContext false
        val hasHosts = runCatching { api.statEntry(HOSTS_PATH) != null }.getOrDefault(false)
        val disabled = runCatching { api.statEntry(DISABLE_FLAG) != null }.getOrDefault(true)
        hasHosts && !disabled
    }

    suspend fun privateDnsNote(context: Context): String = withContext(Dispatchers.IO) {
        val mode = RootBridge.exec(StructuredCommands.CMD_SETTINGS_GET, arrayOf("global", "private_dns_mode"), 3000)?.stdout?.trim().orEmpty()
        val host = RootBridge.exec(StructuredCommands.CMD_SETTINGS_GET, arrayOf("global", "private_dns_specifier"), 3000)?.stdout?.trim().orEmpty()
        if (mode == "hostname" && host.isNotBlank() && host != "null") {
            context.getString(R.string.tw_adblock_note_pdns, host)
        } else {
            context.getString(R.string.tw_adblock_note_default)
        }
    }

    suspend fun updateAndEnable(downloadOnline: Boolean = true): Result<Int> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.hasEnoughDataSpace(10L * 1024L * 1024L)) {
            return@withContext Result.failure(IllegalStateException("Insufficient /data space (<1 GB free)"))
        }
        val api = RootBridge.api ?: return@withContext Result.failure(IllegalStateException("Root unavailable"))
        val fs = RootBridge.fsManager ?: return@withContext Result.failure(IllegalStateException("Root NIO unavailable"))

        runCatching {
            api.mkdirs("$MOD_DIR/system/etc")
            val prop = """
                id=scr01_adblock
                name=SCR01 Systemless AdBlock
                version=v1.0.0
                versionCode=1
                author=SCR01 Utilities
                description=Systemless /system/etc/hosts for Wi-Fi hotspot dnsmasq (preserves Private DNS).
            """.trimIndent() + "\n"
            fs.getFile(MODULE_PROP).newOutputStream().use { it.write(prop.toByteArray(Charsets.UTF_8)) }

            val hostsContent = if (downloadOnline) {
                fetchHostsSafe() ?: defaultMinimalHosts()
            } else {
                defaultMinimalHosts()
            }
            val linesCount = hostsContent.lineSequence().count { it.startsWith("0.0.0.0 ") }

            fs.getFile(HOSTS_PATH).newOutputStream().use {
                it.write(hostsContent.toByteArray(Charsets.UTF_8))
                it.flush()
            }
            api.chmod(HOSTS_PATH, 0b110_100_100)
            api.deleteRecursive(DISABLE_FLAG)

            RootBridge.exec(StructuredCommands.CMD_ADBLOCK_APPLY, arrayOf("enable"), 10_000)
            linesCount
        }
    }

    suspend fun disable(): Result<Boolean> = withContext(Dispatchers.IO) {
        val api = RootBridge.api ?: return@withContext Result.failure(IllegalStateException("Root unavailable"))
        val fs = RootBridge.fsManager ?: return@withContext Result.failure(IllegalStateException("Root NIO unavailable"))
        runCatching {
            if (api.statEntry(MOD_DIR) != null) {
                fs.getFile(DISABLE_FLAG).newOutputStream().use { it.write(ByteArray(0)) }
            }
            RootBridge.exec(StructuredCommands.CMD_ADBLOCK_APPLY, arrayOf("disable"), 10_000)
            true
        }
    }

    private fun fetchHostsSafe(): String? = runCatching {
        val req = Request.Builder().url(STEVENBLACK_URL).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val body = resp.body ?: return@runCatching null
            val out = StringBuilder("127.0.0.1 localhost\n::1 ip6-localhost\n")
            var totalBytes = 40
            body.byteStream().bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (!line.startsWith("0.0.0.0 ")) continue
                    val domain = line.removePrefix("0.0.0.0 ").substringBefore('#').trim()
                    if (domain.isEmpty() || domain == "0.0.0.0" || !domain.matches(Regex("^[a-zA-Z0-9._-]+$"))) continue
                    val entry = "0.0.0.0 $domain\n"
                    totalBytes += entry.length
                    if (totalBytes > MAX_HOSTS_BYTES) break
                    out.append(entry)
                }
            }
            out.toString()
        }
    }.getOrNull()

    private fun defaultMinimalHosts(): String = """
        127.0.0.1 localhost
        ::1 ip6-localhost
        0.0.0.0 doubleclick.net
        0.0.0.0 pagead2.googlesyndication.com
        0.0.0.0 googleadservices.com
        0.0.0.0 ads.facebook.com
        0.0.0.0 analytics.tiktok.com
    """.trimIndent() + "\n"
}
