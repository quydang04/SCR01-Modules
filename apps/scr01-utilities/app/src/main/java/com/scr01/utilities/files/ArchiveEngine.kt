package com.scr01.utilities.files

import android.content.Context
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object ArchiveEngine {

    val SUPPORTED_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar")

    fun isSupportedArchive(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".tar.gz") || lower.endsWith(".tar.bz2") || lower.endsWith(".tar.xz") ||
            SUPPORTED_EXTENSIONS.any { lower.endsWith(".$it") }
    }

    /**
     * Parses `7zz l -slt` output and rejects any entry that escapes targetDir (Zip Slip / symlink escape).
     */
    fun validateSltListing(targetDir: String, sltOutput: String): Boolean {
        var currentPath: String? = null
        var currentLink: String? = null
        var inEntries = false

        fun flush(): Boolean {
            val p = currentPath
            if (p != null) {
                if (!PathSafetyGuard.isSafeArchiveEntry(targetDir, p, currentLink)) {
                    return false
                }
            }
            currentPath = null
            currentLink = null
            return true
        }

        for (rawLine in sltOutput.lineSequence()) {
            val line = rawLine.trim()
            if (line == "----------") {
                inEntries = true
                continue
            }
            if (!inEntries) continue
            when {
                line.isEmpty() -> {
                    if (!flush()) return false
                }
                line.startsWith("Path = ") -> {
                    currentPath = line.removePrefix("Path = ").trim()
                }
                line.startsWith("Symbolic Link = ") -> {
                    currentLink = line.removePrefix("Symbolic Link = ").trim()
                }
            }
        }
        return flush()
    }

    suspend fun extract(
        context: Context,
        archivePath: String,
        targetDir: String,
        password: String? = null
    ): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(targetDir)) {
            return@withContext FileOpResult.Err("Protected destination path", blocked = true)
        }
        if (!PathSafetyGuard.hasEnoughDataSpace(50L * 1024L * 1024L)) {
            return@withContext FileOpResult.Err("Insufficient free space on /data (>= 1 GB required)", lowSpace = true)
        }
        val binPath = File(context.applicationInfo.nativeLibraryDir, "lib7zz.so").absolutePath
        val pwdArg = if (!password.isNullOrEmpty()) "-p$password" else "-p"

        // Mandatory pre-scan anti-Zip Slip
        val listArgs = arrayOf(binPath, "l", "-slt", pwdArg, archivePath)
        val listRes = RootBridge.exec(StructuredCommands.CMD_SEVEN_ZIP, listArgs, 30_000)
            ?: return@withContext FileOpResult.Err("RootService unavailable")
        if (!listRes.isSuccess) {
            return@withContext FileOpResult.Err(listRes.stderr.ifBlank { "Failed to inspect archive" })
        }
        if (!validateSltListing(targetDir, listRes.stdout)) {
            return@withContext FileOpResult.Err("Zip Slip detected — extraction blocked!", blocked = true)
        }

        // Ensure target directory exists
        RootBridge.api?.mkdirs(targetDir)

        val extractArgs = arrayOf(binPath, "x", "-y", "-bsp1", pwdArg, "-o$targetDir", archivePath)
        val exRes = RootBridge.exec(StructuredCommands.CMD_SEVEN_ZIP, extractArgs, 180_000)
            ?: return@withContext FileOpResult.Err("RootService unavailable")
        if (exRes.isSuccess) FileOpResult.Ok(true)
        else FileOpResult.Err(exRes.stderr.ifBlank { "Extract failed (${exRes.exitCode})" })
    }

    suspend fun compress(
        context: Context,
        outputArchivePath: String,
        sourcePaths: List<String>
    ): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(outputArchivePath)) {
            return@withContext FileOpResult.Err("Protected destination path", blocked = true)
        }
        if (!PathSafetyGuard.hasEnoughDataSpace(50L * 1024L * 1024L)) {
            return@withContext FileOpResult.Err("Insufficient free space on /data (>= 1 GB required)", lowSpace = true)
        }
        if (sourcePaths.isEmpty()) return@withContext FileOpResult.Err("No files selected")
        val binPath = File(context.applicationInfo.nativeLibraryDir, "lib7zz.so").absolutePath
        val args = buildList {
            add(binPath)
            add("a")
            add("-y")
            add(outputArchivePath)
            addAll(sourcePaths)
        }.toTypedArray()

        val res = RootBridge.exec(StructuredCommands.CMD_SEVEN_ZIP, args, 180_000)
            ?: return@withContext FileOpResult.Err("RootService unavailable")
        if (res.isSuccess) FileOpResult.Ok(true)
        else FileOpResult.Err(res.stderr.ifBlank { "Compress failed (${res.exitCode})" })
    }
}
