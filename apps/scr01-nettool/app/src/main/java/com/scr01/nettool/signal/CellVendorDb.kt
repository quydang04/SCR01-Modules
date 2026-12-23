package com.scr01.nettool.signal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class MatchLevel {
    ENB,
    TAC,
    PLMN
}

data class VendorEntry(
    val plmn: String,
    val tac: Int? = null,
    val enb: Long? = null,
    val vendor: String,
    val region: String = "",
    val note: String = ""
) {
    val key: String get() = "${CellVendorDb.normalizePlmn(plmn)}|${tac ?: ""}|${enb ?: ""}"
}

data class VendorMatch(
    val entry: VendorEntry,
    val matchLevel: MatchLevel
) {
    fun formatSummary(): String = buildList {
        add(entry.vendor)
        if (entry.region.isNotBlank()) add(entry.region)
    }.joinToString(" · ") + " (${matchLevel.name})"
}

data class ImportResult(
    val importedCount: Int,
    val skippedCount: Int
)

object CellVendorDb {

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
        return if (digits.length in 5..6) {
            "${digits.substring(0, 3)}-${digits.substring(3)}"
        } else {
            digits
        }
    }

    fun lookup(
        entries: List<VendorEntry>,
        plmn: String?,
        tac: Int?,
        enbOrNci: Long?
    ): VendorMatch? {
        val normPlmn = normalizePlmn(plmn)
        if (normPlmn.isEmpty() || entries.isEmpty()) return null

        val matchingPlmn = entries.filter { normalizePlmn(it.plmn) == normPlmn }
        if (matchingPlmn.isEmpty()) return null

        if (enbOrNci != null) {
            val enbHit = matchingPlmn.firstOrNull { it.enb != null && it.enb == enbOrNci }
            if (enbHit != null) return VendorMatch(enbHit, MatchLevel.ENB)
        }
        if (tac != null) {
            val tacHit = matchingPlmn.firstOrNull { it.enb == null && it.tac != null && it.tac == tac }
            if (tacHit != null) return VendorMatch(tacHit, MatchLevel.TAC)
        }
        val plmnHit = matchingPlmn.firstOrNull { it.enb == null && it.tac == null }
        return plmnHit?.let { VendorMatch(it, MatchLevel.PLMN) }
    }

    fun parseAuto(raw: String): Pair<List<VendorEntry>, Int> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList<VendorEntry>() to 0
        return if (trimmed.startsWith('[') || trimmed.startsWith('{')) {
            parseJson(trimmed)
        } else {
            parseCsv(trimmed)
        }
    }

    fun parseJson(raw: String): Pair<List<VendorEntry>, Int> {
        val trimmed = raw.trim()
        val array = try {
            if (trimmed.startsWith('[')) {
                JSONArray(trimmed)
            } else {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("entries") ?: return emptyList<VendorEntry>() to 1
            }
        } catch (_: Exception) {
            return emptyList<VendorEntry>() to 1
        }

        val out = mutableListOf<VendorEntry>()
        var skipped = 0
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i)
            if (obj == null) {
                skipped++
                continue
            }
            val plmnRaw = obj.optString("plmn").ifBlank {
                val mcc = obj.optString("mcc")
                val mnc = obj.optString("mnc")
                if (mcc.isNotBlank() && mnc.isNotBlank()) "$mcc-$mnc" else ""
            }
            val plmn = normalizePlmn(plmnRaw)
            val vendor = obj.optString("vendor").trim()
            if (plmn.isEmpty() || vendor.isEmpty()) {
                skipped++
                continue
            }
            val tac = parseOptionalInt(obj, "tac")
            val enb = parseOptionalLong(obj, "enb")
                ?: parseOptionalLong(obj, "nci")
                ?: parseOptionalLong(obj, "cid")
            val region = obj.optString("region").trim()
            val note = obj.optString("note").trim()
            out.add(VendorEntry(plmn = plmn, tac = tac, enb = enb, vendor = vendor, region = region, note = note))
        }
        return out to skipped
    }

    fun parseCsv(raw: String): Pair<List<VendorEntry>, Int> {
        val out = mutableListOf<VendorEntry>()
        var skipped = 0
        var firstDataChecked = false

        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) return@forEach
            val delimiter = if (trimmed.contains(';') && !trimmed.contains(',')) ';' else ','
            val cols = trimmed.split(delimiter).map { it.trim().trim('"') }

            if (!firstDataChecked) {
                firstDataChecked = true
                if (cols.firstOrNull()?.equals("plmn", ignoreCase = true) == true) {
                    return@forEach
                }
            }

            if (cols.size < 4) {
                skipped++
                return@forEach
            }
            val plmn = normalizePlmn(cols[0])
            val tac = cols.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toIntOrNull()
            val enb = cols.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toLongOrNull()
            val vendor = cols.getOrNull(3).orEmpty().trim()
            val region = cols.getOrNull(4).orEmpty().trim()
            val note = cols.getOrNull(5).orEmpty().trim()

            if (plmn.isEmpty() || vendor.isEmpty()) {
                skipped++
                return@forEach
            }
            out.add(VendorEntry(plmn = plmn, tac = tac, enb = enb, vendor = vendor, region = region, note = note))
        }
        return out to skipped
    }

    fun toJson(entries: List<VendorEntry>): String {
        val arr = JSONArray()
        entries.forEach { e ->
            val obj = JSONObject()
            obj.put("plmn", normalizePlmn(e.plmn))
            e.tac?.let { obj.put("tac", it) }
            e.enb?.let { obj.put("enb", it) }
            obj.put("vendor", e.vendor)
            if (e.region.isNotEmpty()) obj.put("region", e.region)
            if (e.note.isNotEmpty()) obj.put("note", e.note)
            arr.put(obj)
        }
        return arr.toString(2)
    }

    fun buildCellMapperUrl(plmn: String?, rat: String?): String? {
        val norm = normalizePlmn(plmn)
        if (!norm.contains('-')) return null
        val parts = norm.split('-', limit = 2)
        val mcc = parts[0].toIntOrNull() ?: return null
        val mnc = parts[1].toIntOrNull() ?: return null
        val type = when (rat?.uppercase()) {
            "NR", "5G", "5G SA" -> "NR"
            "WCDMA", "3G" -> "UMTS"
            "GSM", "2G" -> "GSM"
            else -> "LTE"
        }
        val geo = if (mcc == 452) "&latitude=16.0&longitude=106.5&zoom=6" else ""
        return "https://www.cellmapper.net/map?MCC=$mcc&MNC=$mnc&type=$type&showTowers=true$geo"
    }

    private fun parseOptionalInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
    }

    private fun parseOptionalLong(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull()
    }
}

class CellVendorStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, DB_FILENAME)

    @Volatile
    private var cache: List<VendorEntry>? = null

    @Synchronized
    fun load(): List<VendorEntry> {
        cache?.let { return it }
        val loaded = if (file.isFile) {
            runCatching { CellVendorDb.parseJson(file.readText(Charsets.UTF_8)).first }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        cache = loaded
        return loaded
    }

    @Synchronized
    fun save(entries: List<VendorEntry>) {
        cache = entries
        runCatching {
            file.writeText(CellVendorDb.toJson(entries), Charsets.UTF_8)
        }
    }

    @Synchronized
    fun upsert(entry: VendorEntry) {
        val current = load().toMutableList()
        val normalized = entry.copy(plmn = CellVendorDb.normalizePlmn(entry.plmn))
        val idx = current.indexOfFirst { it.key == normalized.key }
        if (idx >= 0) {
            current[idx] = normalized
        } else {
            current.add(normalized)
        }
        save(current)
    }

    @Synchronized
    fun importText(raw: String, replace: Boolean): ImportResult {
        val (parsed, skipped) = CellVendorDb.parseAuto(raw)
        if (parsed.isEmpty()) {
            return ImportResult(importedCount = 0, skippedCount = skipped)
        }
        val merged = if (replace) {
            parsed.distinctBy { it.key }
        } else {
            val map = linkedMapOf<String, VendorEntry>()
            load().forEach { map[it.key] = it }
            parsed.forEach { map[it.key] = it }
            map.values.toList()
        }
        save(merged)
        return ImportResult(importedCount = parsed.size, skippedCount = skipped)
    }

    @Synchronized
    fun clear() {
        cache = emptyList()
        runCatching { if (file.exists()) file.delete() }
    }

    fun count(): Int = load().size

    fun exportJson(): String = CellVendorDb.toJson(load())

    fun lookup(plmn: String?, tac: Int?, enbOrNci: Long?): VendorMatch? =
        CellVendorDb.lookup(load(), plmn, tac, enbOrNci)

    companion object {
        private const val DB_FILENAME = "cell_vendor_db.json"
    }
}
