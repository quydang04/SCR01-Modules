package com.scr01.utilities.files

import com.scr01.utilities.root.FileStatParcel
import com.scr01.utilities.root.PathSafetyGuard
import com.scr01.utilities.root.RootBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

sealed class FileOpResult<out T> {
    data class Ok<T>(val value: T) : FileOpResult<T>()
    data class Err(val message: String, val blocked: Boolean = false, val lowSpace: Boolean = false) : FileOpResult<Nothing>()
}

class RootFileEngine {

    suspend fun listDirectory(path: String): FileOpResult<List<FileStatParcel>> = withContext(Dispatchers.IO) {
        val norm = PathSafetyGuard.normalize(path).ifEmpty { "/" }
        val api = RootBridge.api
        if (api != null) {
            val entries = runCatching { api.listDir(norm) }.getOrNull()
            if (entries != null) return@withContext FileOpResult.Ok(entries)
        }
        // Safe non-root fallback for /sdcard when SCRoot hasn't finished yet
        if (norm == "/sdcard" || norm.startsWith("/sdcard/")) {
            val dir = File(norm)
            val list = dir.listFiles()?.map { f ->
                FileStatParcel(
                    name = f.name,
                    path = f.absolutePath,
                    size = f.length(),
                    mode = if (f.isDirectory) 0x41ED else 0x81A4,
                    uid = 0,
                    gid = 0,
                    mtimeSec = f.lastModified() / 1000L,
                    isDir = f.isDirectory,
                    isSymlink = false,
                    symlinkTarget = ""
                )
            }?.sortedWith(compareBy<FileStatParcel> { !it.isDir }.thenBy { it.name.lowercase() })
                ?: emptyList()
            return@withContext FileOpResult.Ok(list)
        }
        FileOpResult.Err("Root unavailable for $norm")
    }

    suspend fun stat(path: String): FileStatParcel? = withContext(Dispatchers.IO) {
        val api = RootBridge.api ?: return@withContext null
        runCatching { api.statEntry(path) }.getOrNull()
    }

    suspend fun mkdirs(path: String): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(path)) {
            return@withContext FileOpResult.Err("Protected path", blocked = true)
        }
        val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
        val ok = runCatching { api.mkdirs(path) }.getOrDefault(false)
        if (ok) FileOpResult.Ok(true) else FileOpResult.Err("mkdir failed")
    }

    suspend fun delete(path: String): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(path)) {
            return@withContext FileOpResult.Err("Protected path", blocked = true)
        }
        val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
        val ok = runCatching { api.deleteRecursive(path) }.getOrDefault(false)
        if (ok) FileOpResult.Ok(true) else FileOpResult.Err("Delete failed")
    }

    suspend fun rename(src: String, dst: String): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(src) || !PathSafetyGuard.isWritable(dst)) {
            return@withContext FileOpResult.Err("Protected path", blocked = true)
        }
        val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
        val ok = runCatching { api.renamePath(src, dst) }.getOrDefault(false)
        if (ok) FileOpResult.Ok(true) else FileOpResult.Err("Rename failed")
    }

    /** Moves across same or different filesystems (rename first, fallback copy+delete on EXDEV). */
    suspend fun moveEntry(src: String, dst: String): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(src) || !PathSafetyGuard.isWritable(dst)) {
            return@withContext FileOpResult.Err("Protected path", blocked = true)
        }
        val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
        val renamed = runCatching { api.renamePath(src, dst) }.getOrDefault(false)
        if (renamed) return@withContext FileOpResult.Ok(true)

        val copied = copyEntry(src, dst, overwrite = true)
        if (copied is FileOpResult.Err) return@withContext copied
        val deleted = delete(src)
        if (deleted is FileOpResult.Err) return@withContext deleted
        FileOpResult.Ok(true)
    }

    suspend fun chmod(path: String, octalMode: Int): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(path)) {
            return@withContext FileOpResult.Err("Protected path", blocked = true)
        }
        val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
        val ok = runCatching { api.chmod(path, octalMode) }.getOrDefault(false)
        if (ok) FileOpResult.Ok(true) else FileOpResult.Err("chmod failed")
    }

    suspend fun copyEntry(
        srcPath: String,
        dstPath: String,
        overwrite: Boolean = true,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): FileOpResult<Boolean> = withContext(Dispatchers.IO) {
        if (!PathSafetyGuard.isWritable(dstPath)) {
            return@withContext FileOpResult.Err("Protected path", blocked = true)
        }
        val fs = RootBridge.fsManager ?: return@withContext FileOpResult.Err("Root NIO unavailable")
        val srcFile = fs.getFile(srcPath)
        val dstFile = fs.getFile(dstPath)
        if (!srcFile.exists()) return@withContext FileOpResult.Err("Source not found")

        if (srcFile.isDirectory) {
            val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
            api.mkdirs(dstPath)
            val children = srcFile.listFiles() ?: emptyArray()
            for (child in children) {
                coroutineContext.ensureActive()
                val res = copyEntry(child.absolutePath, "$dstPath/${child.name}", overwrite, onProgress)
                if (res is FileOpResult.Err) return@withContext res
            }
            return@withContext FileOpResult.Ok(true)
        }

        val totalSize = srcFile.length()
        if (!PathSafetyGuard.hasEnoughDataSpace(totalSize)) {
            return@withContext FileOpResult.Err("Low /data space", lowSpace = true)
        }
        if (dstFile.exists() && !overwrite) {
            return@withContext FileOpResult.Ok(true)
        }
        runCatching {
            // MANDATORY: always use ExtendedFile.newInputStream()/newOutputStream()
            srcFile.newInputStream().use { input ->
                dstFile.newOutputStream().use { output ->
                    copyStreamCancellable(input, output, totalSize, onProgress)
                }
            }
            true
        }.fold(
            onSuccess = { FileOpResult.Ok(true) },
            onFailure = { FileOpResult.Err(it.message ?: "Copy failed") }
        )
    }

    suspend fun readTextLimited(path: String, maxBytes: Int): FileOpResult<String> = withContext(Dispatchers.IO) {
        val fs = RootBridge.fsManager
        runCatching {
            val input = if (fs != null) {
                fs.getFile(path).newInputStream()
            } else {
                File(path).inputStream()
            }
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                var readTotal = 0
                while (readTotal < maxBytes) {
                    val n = stream.read(buf, 0, minOf(buf.size, maxBytes - readTotal))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    readTotal += n
                }
                val bytes = out.toByteArray()
                val probeLen = minOf(bytes.size, 4096)
                for (i in 0 until probeLen) {
                    if (bytes[i] == 0.toByte()) {
                        error("BINARY")
                    }
                }
                bytes.toString(Charsets.UTF_8)
            }
        }.fold(
            onSuccess = { FileOpResult.Ok(it) },
            onFailure = { FileOpResult.Err(it.message ?: "Read failed") }
        )
    }

    suspend fun writeTextAtomic(path: String, content: String, preserveMode: Int?, uid: Int?, gid: Int?): FileOpResult<Boolean> =
        withContext(Dispatchers.IO) {
            if (!PathSafetyGuard.isWritable(path)) {
                return@withContext FileOpResult.Err("Protected path", blocked = true)
            }
            val bytes = content.toByteArray(Charsets.UTF_8)
            if (bytes.size > 1024 * 1024) {
                return@withContext FileOpResult.Err("File exceeds 1 MB edit limit")
            }
            if (!PathSafetyGuard.hasEnoughDataSpace(bytes.size.toLong())) {
                return@withContext FileOpResult.Err("Low /data space", lowSpace = true)
            }
            val fs = RootBridge.fsManager ?: return@withContext FileOpResult.Err("Root NIO unavailable")
            val api = RootBridge.api ?: return@withContext FileOpResult.Err("Root unavailable")
            val tmpPath = "$path.scr01tmp"
            runCatching {
                val tmpFile = fs.getFile(tmpPath)
                tmpFile.newOutputStream().use { out ->
                    out.write(bytes)
                    out.flush()
                }
                if (preserveMode != null) api.chmod(tmpPath, preserveMode)
                if (uid != null && gid != null) api.chown(tmpPath, uid, gid)
                if (!api.renamePath(tmpPath, path)) {
                    api.deleteRecursive(tmpPath)
                    error("Atomic rename failed")
                }
                true
            }.fold(
                onSuccess = { FileOpResult.Ok(true) },
                onFailure = {
                    runCatching { api.deleteRecursive(tmpPath) }
                    FileOpResult.Err(it.message ?: "Save failed")
                }
            )
        }

    private suspend fun copyStreamCancellable(
        input: InputStream,
        output: OutputStream,
        total: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        val buf = ByteArray(65536)
        var copied = 0L
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            copied += n
            onProgress(copied, total)
        }
        output.flush()
    }
}
