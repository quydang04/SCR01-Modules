package com.scr01.utilities.tweaks

import java.net.URI

enum class DohPreset(val key: String, val displayName: String, val fixedUrl: String?) {
    ADGUARD("adguard", "AdGuard DNS", "https://dns.adguard-dns.com/dns-query"),
    NEXTDNS("nextdns", "NextDNS", null),
    CONTROL_D("controld", "Control D (Ads)", "https://freedns.controld.com/p2"),
    MULLVAD("mullvad", "Mullvad AdBlock", "https://adblock.dns.mullvad.net/dns-query"),
    CLOUDFLARE_SEC("cloudflare", "Cloudflare Security", "https://security.cloudflare-dns.com/dns-query"),
    CUSTOM("custom", "Custom DoH URL", null);

    companion object {
        fun fromKey(key: String?): DohPreset =
            entries.firstOrNull { it.key == key } ?: ADGUARD
    }
}

data class DohConfig(
    val enabled: Boolean = false,
    val preset: DohPreset = DohPreset.ADGUARD,
    val nextDnsId: String = "",
    val customUrl: String = "",
    val blockDot853: Boolean = true
) {
    fun resolveUrl(): String = when (preset) {
        DohPreset.NEXTDNS -> {
            val clean = nextDnsId.trim()
            if (NEXTDNS_ID_REGEX.matches(clean)) "https://dns.nextdns.io/$clean"
            else DohPreset.ADGUARD.fixedUrl!!
        }
        DohPreset.CUSTOM -> {
            val clean = customUrl.trim()
            if (isValidDohUrl(clean)) clean else DohPreset.ADGUARD.fixedUrl!!
        }
        else -> preset.fixedUrl ?: DohPreset.ADGUARD.fixedUrl!!
    }

    fun shortLabel(): String = when (preset) {
        DohPreset.NEXTDNS -> {
            val clean = nextDnsId.trim()
            if (NEXTDNS_ID_REGEX.matches(clean)) "NextDNS ($clean)" else "NextDNS"
        }
        DohPreset.CUSTOM -> {
            val host = runCatching { URI(customUrl.trim()).host }.getOrNull()
            if (!host.isNullOrBlank()) host else preset.displayName
        }
        else -> preset.displayName
    }

    companion object {
        val NEXTDNS_ID_REGEX = Regex("^[a-zA-Z0-9]{4,16}$")

        fun isValidDohUrl(raw: String): Boolean {
            if (raw.length > 256 || !raw.startsWith("https://", ignoreCase = true)) return false
            return runCatching {
                val uri = URI(raw)
                uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
            }.getOrDefault(false)
        }

        fun extractNextDnsIdFromPrivateDns(specifier: String?): String? {
            if (specifier.isNullOrBlank()) return null
            val lower = specifier.trim().lowercase()
            if (!lower.endsWith(".dns.nextdns.io")) return null
            val id = lower.removeSuffix(".dns.nextdns.io").substringAfterLast('.')
            return id.takeIf { NEXTDNS_ID_REGEX.matches(it) }
        }
    }
}
