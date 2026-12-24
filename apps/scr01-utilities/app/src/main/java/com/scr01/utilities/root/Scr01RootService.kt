package com.scr01.utilities.root

import android.content.Intent
import android.os.IBinder
import android.system.Os
import android.system.OsConstants
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class Scr01RootService : RootService() {

    private val binder = object : IScr01RootApi.Stub() {

        override fun getUid(): Int = Os.getuid()

        override fun readSysNode(path: String): String {
            return runCatching {
                val f = File(path)
                if (!f.exists() || !f.canRead()) return ""
                f.inputStream().use { input ->
                    val buf = ByteArray(65536)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (total < 65536) {
                        val n = input.read(buf, 0, minOf(buf.size, 65536 - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString("UTF-8").trim()
                }
            }.getOrDefault("")
        }

        override fun writeSysNode(path: String, value: String): Boolean {
            if (!SysNodeAllowlist.isAllowedWrite(path, value)) return false
            return runCatching {
                File(path).writeText(value.trim() + "\n", Charsets.UTF_8)
                true
            }.getOrDefault(false)
        }

        override fun execStructured(cmdId: Int, args: Array<String>?, timeoutMs: Int): CommandResultParcel {
            val argvList = StructuredCommands.buildArgvList(cmdId, args)
                ?: return CommandResultParcel(-1, "", "Command rejected by allowlist", false)
            val safeTimeout = timeoutMs.coerceIn(1000, 600_000).toLong()
            val allOut = StringBuilder()
            val allErr = StringBuilder()
            var lastCode = 0
            for (argv in argvList) {
                val res = runArgv(argv, safeTimeout)
                if (res.stdout.isNotEmpty()) {
                    if (allOut.isNotEmpty()) allOut.append('\n')
                    allOut.append(res.stdout)
                }
                if (res.stderr.isNotEmpty()) {
                    if (allErr.isNotEmpty()) allErr.append('\n')
                    allErr.append(res.stderr)
                }
                lastCode = res.exitCode
                if (res.timedOut || lastCode != 0) {
                    return CommandResultParcel(lastCode, allOut.toString(), allErr.toString(), res.timedOut)
                }
            }
            return CommandResultParcel(lastCode, allOut.toString(), allErr.toString(), false)
        }

        override fun statEntry(path: String): FileStatParcel? = runCatching {
            statInternal(path)
        }.getOrNull()

        override fun listDir(path: String): List<FileStatParcel> {
            return runCatching {
                val dir = File(path)
                val children = dir.listFiles() ?: return emptyList()
                children.mapNotNull { child ->
                    runCatching { statInternal(child.absolutePath) }.getOrNull()
                }.sortedWith(compareBy<FileStatParcel> { !it.isDir }.thenBy { it.name.lowercase() })
            }.getOrDefault(emptyList())
        }

        override fun chmod(path: String, mode: Int): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching {
                Os.chmod(path, mode and 0x0FFF)
                true
            }.getOrDefault(false)
        }

        override fun chown(path: String, uid: Int, gid: Int): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching {
                Os.chown(path, uid, gid)
                true
            }.getOrDefault(false)
        }

        override fun mkdirs(path: String): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching { File(path).mkdirs() }.getOrDefault(false)
        }

        override fun renamePath(src: String, dst: String): Boolean {
            if (!PathSafetyGuard.isWritable(src) || !PathSafetyGuard.isWritable(dst)) return false
            return runCatching { File(src).renameTo(File(dst)) }.getOrDefault(false)
        }

        override fun deleteRecursive(path: String): Boolean {
            if (!PathSafetyGuard.isWritable(path)) return false
            return runCatching { deleteNoFollow(File(path)) }.getOrDefault(false)
        }

        override fun getFileSystemService(): IBinder = FileSystemManager.getService()
    }

    private fun statInternal(path: String): FileStatParcel {
        val st = Os.lstat(path)
        val isLink = OsConstants.S_ISLNK(st.st_mode)
        val isDir = OsConstants.S_ISDIR(st.st_mode)
        val linkTarget = if (isLink) runCatching { Os.readlink(path) }.getOrDefault("") else ""
        val effectiveDir = if (isDir) {
            true
        } else if (isLink) {
            runCatching { Os.stat(path).st_mode.let { OsConstants.S_ISDIR(it) } }.getOrDefault(false)
        } else {
            false
        }
        val name = if (path == "/") "/" else path.substringAfterLast('/')
        return FileStatParcel(
            name = name,
            path = path,
            size = st.st_size,
            mode = st.st_mode,
            uid = st.st_uid,
            gid = st.st_gid,
            mtimeSec = st.st_mtime,
            isDir = effectiveDir,
            isSymlink = isLink,
            symlinkTarget = linkTarget
        )
    }

    private fun deleteNoFollow(target: File): Boolean {
        val st = runCatching { Os.lstat(target.absolutePath) }.getOrNull() ?: return false
        val isLink = OsConstants.S_ISLNK(st.st_mode)
        val isDir = OsConstants.S_ISDIR(st.st_mode)
        if (!isLink && isDir) {
            target.listFiles()?.forEach { child ->
                if (!deleteNoFollow(child)) return false
            }
        }
        return target.delete()
    }

    private fun runArgv(argv: List<String>, timeoutMs: Long): CommandResultParcel {
        var proc: Process? = null
        return try {
            proc = ProcessBuilder(argv).start()
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread {
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        val chunk = CharArray(4096)
                        var total = 0
                        while (total < 262_144) {
                            val n = r.read(chunk)
                            if (n <= 0) break
                            outBuf.append(chunk, 0, n)
                            total += n
                        }
                    }
                } catch (_: IOException) {
                }
            }
            val tErr = Thread {
                try {
                    proc.errorStream.bufferedReader().use { r ->
                        val chunk = CharArray(4096)
                        var total = 0
                        while (total < 65_536) {
                            val n = r.read(chunk)
                            if (n <= 0) break
                            errBuf.append(chunk, 0, n)
                            total += n
                        }
                    }
                } catch (_: IOException) {
                }
            }
            tOut.start()
            tErr.start()
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                tOut.join(400)
                tErr.join(400)
                return CommandResultParcel(-1, outBuf.toString().trim(), "Timed out", true)
            }
            tOut.join(800)
            tErr.join(800)
            CommandResultParcel(proc.exitValue(), outBuf.toString().trim(), errBuf.toString().trim(), false)
        } catch (e: Exception) {
            CommandResultParcel(-1, "", e.message ?: e.javaClass.simpleName, false)
        } finally {
            proc?.destroy()
        }
    }

    override fun onBind(intent: Intent): IBinder = binder
}
