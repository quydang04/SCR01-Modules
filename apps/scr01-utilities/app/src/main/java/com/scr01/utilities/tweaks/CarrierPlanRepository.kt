package com.scr01.utilities.tweaks

import android.content.Context
import android.net.Uri
import android.telephony.TelephonyManager
import com.scr01.utilities.sms.SmsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class CarrierQueryProfile(
    val carrierName: String,
    val shortcode: String,
    val keyword: String,
    val inboxAddresses: Set<String>
)

data class CarrierPlanInfo(
    val carrierName: String,
    val shortcode: String,
    val planName: String?,
    val remainingLabel: String?,
    val expiryText: String?,
    val expiryEpochMs: Long?,
    val smsDateMs: Long,
    val noActivePlan: Boolean = false
)

/**
 * Parses Vietnamese carrier data-plan SMS replies from inbox (`888` VinaPhone,
 * `191` Viettel, `9199` MobiFone) and supports 1-tap SMS lookup.
 * Pure RAM cache keyed by latest SMS row id/timestamp — zero eMMC writes.
 */
object CarrierPlanRepository {

    private val KNOWN_SHORTCODES = arrayOf("888", "191", "9199", "999")
    private val suppressPushUntilMs = ConcurrentHashMap<String, Long>()

    fun suppressIncomingPush(addresses: Set<String>, durationMs: Long = 35_000L) {
        val until = System.currentTimeMillis() + durationMs
        addresses.forEach { addr -> suppressPushUntilMs[addr.trim()] = until }
    }

    fun shouldSuppressIncomingPush(sender: String): Boolean {
        val key = sender.trim()
        val until = suppressPushUntilMs[key] ?: return false
        return if (System.currentTimeMillis() < until) {
            true
        } else {
            suppressPushUntilMs.remove(key)
            false
        }
    }

    @Volatile
    private var cachedKey: String? = null

    @Volatile
    private var cachedInfo: CarrierPlanInfo? = null

    fun detectCarrierProfile(context: Context): CarrierQueryProfile? {
        val tm = runCatching {
            context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        }.getOrNull() ?: return null
        val plmn = runCatching { tm.networkOperator }.getOrNull().orEmpty()
            .ifBlank { runCatching { tm.simOperator }.getOrNull().orEmpty() }
        val name = runCatching { tm.networkOperatorName }.getOrNull().orEmpty()
            .ifBlank { runCatching { tm.simOperatorName }.getOrNull().orEmpty() }
        return profileForOperator(plmn, name)
    }

    internal fun profileForOperator(plmn: String, name: String): CarrierQueryProfile? {
        val cleanPlmn = plmn.replace("-", "").replace(" ", "")
        val lower = name.lowercase(Locale.US)
        return when {
            cleanPlmn.startsWith("45202") || lower.contains("vina") ->
                CarrierQueryProfile("VinaPhone", "888", "DATA", setOf("888"))
            cleanPlmn.startsWith("45204") || lower.contains("viettel") ->
                CarrierQueryProfile("Viettel", "191", "KTTK", setOf("191"))
            cleanPlmn.startsWith("45201") || lower.contains("mobi") ->
                CarrierQueryProfile("MobiFone", "9199", "KT ALL", setOf("9199", "999"))
            else -> null
        }
    }

    suspend fun readLatestPlanFromInbox(
        context: Context,
        profile: CarrierQueryProfile? = detectCarrierProfile(context)
    ): CarrierPlanInfo? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val addrs = profile?.inboxAddresses?.toTypedArray() ?: KNOWN_SHORTCODES
        val placeholders = addrs.joinToString(",") { "?" }

        runCatching {
            val uri = Uri.parse("content://sms/inbox")
            val proj = arrayOf("_id", "address", "date", "body")
            appCtx.contentResolver.query(
                uri,
                proj,
                "address IN ($placeholders)",
                addrs,
                "date DESC"
            )?.use { c ->
                val idxId = c.getColumnIndexOrThrow("_id")
                val idxAddr = c.getColumnIndexOrThrow("address")
                val idxDate = c.getColumnIndexOrThrow("date")
                val idxBody = c.getColumnIndexOrThrow("body")

                var firstKey: String? = null
                var firstNoPlan: CarrierPlanInfo? = null
                var rows = 0
                while (c.moveToNext() && rows < 25) {
                    val id = c.getLong(idxId)
                    val dateMs = c.getLong(idxDate)
                    if (rows == 0) {
                        firstKey = "${profile?.shortcode ?: "any"}:$id:$dateMs"
                        if (firstKey == cachedKey) {
                            return@withContext cachedInfo
                        }
                    }
                    rows++
                    val addr = c.getString(idxAddr).orEmpty()
                    val body = c.getString(idxBody).orEmpty()
                    val parsed = parseCarrierSms(addr, body, dateMs) ?: continue
                    if (!parsed.noActivePlan) {
                        // Prefer active plan when carrier sends both active + secondary "no plan" burst
                        if (firstNoPlan == null || (firstNoPlan.smsDateMs - parsed.smsDateMs) < 90_000L) {
                            cachedKey = firstKey
                            cachedInfo = parsed
                            return@withContext parsed
                        }
                        break
                    } else if (firstNoPlan == null) {
                        firstNoPlan = parsed
                    }
                }
                cachedKey = firstKey
                cachedInfo = firstNoPlan
                firstNoPlan
            }
        }.getOrNull()
    }

    suspend fun queryAndWaitForReply(
        context: Context,
        profile: CarrierQueryProfile,
        waitTimeoutMs: Long = 18_000L
    ): Result<CarrierPlanInfo?> = withContext(Dispatchers.IO) {
        val beforeMs = System.currentTimeMillis() - 1_000L
        // Suppress raw Telegram SMS push for this shortcode so /data updates cleanly without chat spam
        suppressIncomingPush(profile.inboxAddresses, durationMs = waitTimeoutMs + 15_000L)
        val sendRes = SmsRepository(context).sendSms(profile.shortcode, profile.keyword)
        if (sendRes.isFailure) {
            return@withContext Result.failure(
                sendRes.exceptionOrNull() ?: IllegalStateException("SMS send failed")
            )
        }
        val deadline = System.currentTimeMillis() + waitTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            delay(1_500L)
            cachedKey = null // force fresh inbox check while waiting
            val latest = readLatestPlanFromInbox(context, profile)
            if (latest != null && latest.smsDateMs > beforeMs) {
                return@withContext Result.success(latest)
            }
        }
        Result.success(null)
    }

    internal fun parseCarrierSms(address: String, body: String, smsDateMs: Long): CarrierPlanInfo? {
        val cleanAddr = address.trim()
        val raw = body.trim()
        if (raw.isEmpty()) return null
        val norm = stripAccents(raw)
        val carrierName = when (cleanAddr) {
            "888" -> "VinaPhone"
            "191" -> "Viettel"
            "9199", "999" -> "MobiFone"
            else -> cleanAddr
        }

        // Skip unrelated SIM/ad messages (e.g., "TB cua QK dang su dung 1 SIM phu")
        val lower = norm.lowercase(Locale.US)
        val isNoPlan = Regex("(khong|chua)\\s+dang\\s+ky\\s+(su\\s+dung\\s+)?goi").containsMatchIn(lower)
        if (isNoPlan) {
            return CarrierPlanInfo(
                carrierName = carrierName,
                shortcode = cleanAddr,
                planName = null,
                remainingLabel = null,
                expiryText = null,
                expiryEpochMs = null,
                smsDateMs = smsDateMs,
                noActivePlan = true
            )
        }

        val planName = Regex("goi(?:\\s+cuoc)?\\s+([A-Z0-9][A-Z0-9_/-]{1,24})", RegexOption.IGNORE_CASE)
            .find(norm)?.groupValues?.getOrNull(1)
            ?.trimEnd('.', ',', ';', ':')
            ?.uppercase(Locale.US)
            ?.takeIf { it !in setOf("CUOC", "DATA", "MIEN", "KHONG", "NAY", "LA", "CUA", "DE", "VA", "DUOC") }

        val remMatch = Regex("(?:con\\s+lai(?:\\s+la)?|luu\\s+luong[^0-9]{0,15}|co)\\s*:?\\s*([0-9]+(?:[.,][0-9]+)?)\\s*(GB|MB|KB)", RegexOption.IGNORE_CASE)
            .find(norm)
        val remainingLabel = remMatch?.let { formatRemainingMatch(it.groupValues[1], it.groupValues[2]) }

        // Require at least a plan name OR remaining data so non-plan notices are skipped cleanly
        if (planName == null && remainingLabel == null) return null

        val (expiryText, expiryEpochMs) = extractExpiry(norm)

        return CarrierPlanInfo(
            carrierName = carrierName,
            shortcode = cleanAddr,
            planName = planName,
            remainingLabel = remainingLabel,
            expiryText = expiryText,
            expiryEpochMs = expiryEpochMs,
            smsDateMs = smsDateMs,
            noActivePlan = false
        )
    }

    private fun formatRemainingMatch(numStr: String, unitRaw: String): String {
        val value = numStr.replace(',', '.').toDoubleOrNull() ?: return "$numStr ${unitRaw.uppercase(Locale.US)}"
        val unit = unitRaw.uppercase(Locale.US)
        return when {
            unit == "MB" && value >= 1000.0 ->
                String.format(Locale.US, "%.2f GB (%.0f MB)", value / 1000.0, value)
            unit == "MB" ->
                String.format(Locale.US, "%.0f MB", value)
            unit == "GB" ->
                String.format(Locale.US, "%.2f GB", value)
            else ->
                "$numStr $unit"
        }
    }

    private fun extractExpiry(norm: String): Pair<String?, Long?> {
        // Pattern 1: "23:59 25/12/2026" or "23:59 ngay 25/12/2026" or "23h59 25/12/2026"
        val mTimeDate = Regex("(\\d{1,2})[:h](\\d{2})(?::\\d{2})?\\s+(?:ngay\\s+)?(\\d{1,2})/(\\d{1,2})/(\\d{4})", RegexOption.IGNORE_CASE)
            .find(norm)
        if (mTimeDate != null) {
            val hh = mTimeDate.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 23
            val mm = mTimeDate.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 59
            val dd = mTimeDate.groupValues[3].toIntOrNull() ?: return null to null
            val mo = mTimeDate.groupValues[4].toIntOrNull() ?: return null to null
            val yyyy = mTimeDate.groupValues[5].toIntOrNull() ?: return null to null
            val epoch = toEpochMs(yyyy, mo, dd, hh, mm)
            val txt = String.format(Locale.US, "%02d:%02d %02d/%02d/%04d", hh, mm, dd, mo, yyyy)
            return txt to epoch
        }

        // Pattern 2: "(den|HSD|han su dung) ... dd/MM/yyyy"
        val mDate = Regex("(?:den|hsd|han\\s+su\\s+dung)[^0-9]{0,20}(\\d{1,2})/(\\d{1,2})/(\\d{4})", RegexOption.IGNORE_CASE)
            .find(norm)
            ?: Regex("(\\d{1,2})/(\\d{1,2})/(\\d{4})").find(norm)
        if (mDate != null) {
            val dd = mDate.groupValues[1].toIntOrNull() ?: return null to null
            val mo = mDate.groupValues[2].toIntOrNull() ?: return null to null
            val yyyy = mDate.groupValues[3].toIntOrNull() ?: return null to null
            val epoch = toEpochMs(yyyy, mo, dd, 23, 59)
            val txt = String.format(Locale.US, "%02d/%02d/%04d", dd, mo, yyyy)
            return txt to epoch
        }
        return null to null
    }

    private fun toEpochMs(year: Int, month1Based: Int, day: Int, hour: Int, minute: Int): Long? {
        if (month1Based !in 1..12 || day !in 1..31 || year !in 2020..2100) return null
        return Calendar.getInstance().apply {
            set(year, month1Based - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun formatExpiryCountdown(expiryEpochMs: Long?, nowMs: Long = System.currentTimeMillis(), isVi: Boolean = true): String {
        if (expiryEpochMs == null) return ""
        val diffMs = expiryEpochMs - nowMs
        if (diffMs <= 0L) return if (isVi) "🔴 Đã hết hạn" else "🔴 Expired"
        val hours = diffMs / 3_600_000L
        val days = diffMs / 86_400_000L
        return when {
            hours < 24L -> {
                val h = hours.coerceAtLeast(1L)
                if (isVi) "⚠️ còn $h giờ" else "⚠️ ${h}h left"
            }
            days <= 2L -> if (isVi) "⚠️ còn $days ngày" else "⚠️ ${days}d left"
            else -> if (isVi) "còn $days ngày" else "${days}d left"
        }
    }

    fun formatSmsStamp(epochMs: Long): String =
        SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(epochMs))

    fun formatShortExpiry(info: CarrierPlanInfo): String? {
        val raw = info.expiryText ?: return null
        return Regex("(\\d{2}/\\d{2})").find(raw)?.groupValues?.getOrNull(1)
    }

    private fun stripAccents(input: String): String {
        val nfd = Normalizer.normalize(input, Normalizer.Form.NFD)
        return nfd.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd')
            .replace('Đ', 'D')
    }
}
