package com.scr01.utilities.tweaks

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class ClientProfile(
    val mac: String,
    val alias: String = "",
    val trusted: Boolean = false
)

class ClientRegistryStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, "client_registry.json")
    private val cache = linkedMapOf<String, ClientProfile>()

    init {
        reload()
    }

    @Synchronized
    fun reload() {
        cache.clear()
        runCatching {
            if (!file.exists()) return
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val mac = normalizeMac(obj.getString("mac")) ?: continue
                cache[mac] = ClientProfile(
                    mac = mac,
                    alias = obj.optString("alias", ""),
                    trusted = obj.optBoolean("trusted", false)
                )
            }
        }
    }

    @Synchronized
    fun get(mac: String): ClientProfile? = normalizeMac(mac)?.let { cache[it] }

    @Synchronized
    fun setAlias(mac: String, alias: String): Boolean {
        val norm = normalizeMac(mac) ?: return false
        val existing = cache[norm] ?: ClientProfile(norm)
        cache[norm] = existing.copy(alias = alias.trim().take(40))
        persist()
        return true
    }

    @Synchronized
    fun setTrusted(mac: String, trusted: Boolean): Boolean {
        val norm = normalizeMac(mac) ?: return false
        val existing = cache[norm] ?: ClientProfile(norm)
        cache[norm] = existing.copy(trusted = trusted)
        persist()
        return true
    }

    @Synchronized
    fun displayName(mac: String): String {
        val norm = normalizeMac(mac) ?: return mac
        val alias = cache[norm]?.alias.orEmpty()
        return if (alias.isNotEmpty()) alias else norm
    }

    @Synchronized
    fun isTrusted(mac: String): Boolean = normalizeMac(mac)?.let { cache[it]?.trusted == true } ?: false

    private fun persist() {
        runCatching {
            val arr = JSONArray()
            cache.values.forEach { p ->
                arr.put(
                    JSONObject()
                        .put("mac", p.mac)
                        .put("alias", p.alias)
                        .put("trusted", p.trusted)
                )
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            tmp.renameTo(file)
        }
    }

    companion object {
        private val MAC_REGEX = Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$")

        fun normalizeMac(raw: String): String? {
            val cleaned = raw.trim().lowercase(Locale.US).replace('-', ':')
            return if (MAC_REGEX.matches(cleaned)) cleaned else null
        }
    }
}
