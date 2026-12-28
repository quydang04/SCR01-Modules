package com.scr01.utilities.signal

import com.scr01.utilities.root.RootBridge
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight read-only lookup against SCR01 NetTool's cell_vendor_db.json.
 * Cached in RAM and refreshed only when the file's mtime changes.
 */
object CellVendorReader {

    private const val NETTOOL_VENDOR_DB_PATH = "/data/data/com.scr01.nettool/files/cell_vendor_db.json"

    private data class Entry(
        val plmn: String,
        val tac: Int?,
        val enb: Long?,
        val vendor: String,
        val region: String
    )

    @Volatile
    private var cachedMtime: Long = -1L

    @Volatile
    private var cachedEntries: List<Entry> = emptyList()

    fun normalizePlmn(raw: String?): String {
        val cleaned = raw.orEmpty().trim().replace(" ", "")
        if (cleaned.isEmpty()) return ""
        if (cleaned.contains('-')) {
            val parts = cleaned.split('-', limit = 2)
            val mcc = parts[0].filter { it.isDigit() }
            val mnc = parts[1].filter { it.isDigit() }
            return if (mcc.isNotEmpty() && mnc.isNotEmpty()) "$mcc-$mnc" else cleaned
        }
        val digits = cleaned.filter { it.isDigit() }
        return if (digits.length in 5..6) "${digits.substring(0, 3)}-${digits.substring(3)}" else digits
    }

    fun lookup(plmn: String?, tac: Int?, enbOrNci: Long?): String? {
        val normPlmn = normalizePlmn(plmn)
        if (normPlmn.isEmpty()) return null
        val entries = loadCached()
        if (entries.isEmpty()) return null

        val matching = entries.filter { it.plmn == normPlmn }
        if (matching.isEmpty()) return null

        val hit = (if (enbOrNci != null) matching.firstOrNull { it.enb != null && it.enb == enbOrNci } else null)
            ?.let { it to "ENB" }
            ?: (if (tac != null) matching.firstOrNull { it.enb == null && it.tac != null && it.tac == tac } else null)
                ?.let { it to "TAC" }
            ?: matching.firstOrNull { it.enb == null && it.tac == null }?.let { it to "PLMN" }
            ?: return null

        val (entry, level) = hit
        return buildString {
            append(entry.vendor)
            if (entry.region.isNotBlank()) append(" · ").append(entry.region)
            append(" (").append(level).append(')')
        }
    }

    @Synchronized
    private fun loadCached(): List<Entry> {
        val api = RootBridge.api ?: return cachedEntries
        val st = runCatching { api.statEntry(NETTOOL_VENDOR_DB_PATH) }.getOrNull() ?: return emptyList()
        if (st.mtimeSec == cachedMtime && cachedMtime > 0L) return cachedEntries
        val raw = RootBridge.readSysNode(NETTOOL_VENDOR_DB_PATH)
        val parsed = parseJson(raw)
        cachedEntries = parsed
        cachedMtime = st.mtimeSec
        return parsed
    }

    private fun parseJson(raw: String): List<Entry> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val arr = runCatching {
            if (trimmed.startsWith('[')) JSONArray(trimmed)
            else JSONObject(trimmed).optJSONArray("entries")
        }.getOrNull() ?: return emptyList()

        val out = mutableListOf<Entry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val plmn = normalizePlmn(obj.optString("plmn"))
            val vendor = obj.optString("vendor").trim()
            if (plmn.isEmpty() || vendor.isEmpty()) continue
            val tac = obj.opt("tac")?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
            val enb = (obj.opt("enb") ?: obj.opt("nci") ?: obj.opt("cid"))
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull()
            val region = obj.optString("region").trim()
            out.add(Entry(plmn, tac, enb, vendor, region))
        }
        return out
    }
}
