package com.scr01.utilities.root

import android.os.StatFs
import java.io.File

object PathSafetyGuard {

    const val MIN_FREE_DATA_BYTES: Long = 1024L * 1024L * 1024L // 1 GiB

    private val BLOCKED_PREFIXES = listOf(
        "/system",
        "/vendor",
        "/product",
        "/odm",
        "/prism",
        "/optics",
        "/boot",
        "/efs",
        "/sec_efs",
        "/mnt/vendor/efs",
        "/mnt/vendor/nvdata",
        "/mnt/vendor/nvcfg",
        "/nvram",
        "/nvdata",
        "/data/system",
        "/data/adb/ksu",
        "/dev",
        "/proc",
        "/sys"
    )

    fun normalize(rawPath: String): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val parts = ArrayDeque<String>()
            trimmed.replace('\\', '/').split('/').forEach { seg ->
                when (seg) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeLast()
                    else -> parts.addLast(seg)
                }
            }
            if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
        }.getOrDefault("")
    }

    fun isHardBlockedForWrite(rawPath: String): Boolean {
        val norm = normalize(rawPath)
        if (norm.isEmpty() || norm == "/") return true
        for (prefix in BLOCKED_PREFIXES) {
            if (norm == prefix || norm.startsWith("$prefix/")) {
                return true
            }
        }
        return false
    }

    fun isWritable(rawPath: String): Boolean {
        if (isHardBlockedForWrite(rawPath)) return false
        val canonical = runCatching { File(rawPath).canonicalPath }.getOrNull() ?: return true
        return !isHardBlockedForWrite(canonical)
    }

    fun requiresExtraConfirm(rawPath: String): Boolean {
        val norm = normalize(rawPath)
        return norm == "/data/adb/modules" || norm.startsWith("/data/adb/modules/")
    }

    fun hasEnoughDataSpace(requiredBytes: Long, minFreeBytes: Long = MIN_FREE_DATA_BYTES): Boolean {
        return runCatching {
            val stat = StatFs("/data")
            val available = stat.availableBytes
            available - requiredBytes.coerceAtLeast(0L) >= minFreeBytes
        }.getOrDefault(false)
    }

    fun getDataAvailableBytes(): Long = runCatching {
        StatFs("/data").availableBytes
    }.getOrDefault(0L)

    fun getDataTotalBytes(): Long = runCatching {
        StatFs("/data").totalBytes
    }.getOrDefault(0L)

    fun isSafeArchiveEntry(targetDir: String, entryPath: String, symlinkTarget: String? = null): Boolean {
        val cleanedEntry = entryPath.replace('\\', '/').trim()
        if (cleanedEntry.isEmpty()) return false
        if (cleanedEntry.startsWith("/")) return false
        if (cleanedEntry.contains('\u0000')) return false
        val segs = cleanedEntry.split('/')
        if (segs.any { it == ".." }) return false

        val baseNorm = normalize(targetDir)
        if (baseNorm.isEmpty()) return false
        val basePrefix = if (baseNorm == "/") "/" else "$baseNorm/"
        val resolvedNorm = normalize("$baseNorm/$cleanedEntry")
        if (resolvedNorm != baseNorm && !resolvedNorm.startsWith(basePrefix)) return false

        if (!symlinkTarget.isNullOrBlank()) {
            val cleanLink = symlinkTarget.replace('\\', '/').trim()
            if (cleanLink.startsWith("/") || cleanLink.contains('\u0000')) return false
            val parent = resolvedNorm.substringBeforeLast('/', baseNorm)
            val linkResolved = normalize("$parent/$cleanLink")
            if (linkResolved != baseNorm && !linkResolved.startsWith(basePrefix)) return false
        }
        return true
    }
}
