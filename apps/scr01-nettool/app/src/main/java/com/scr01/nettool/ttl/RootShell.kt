package com.scr01.nettool.ttl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val noRoot: Boolean = false
) {
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut && !noRoot
}

object RootShell {
    private val mutex = Mutex()

    suspend fun exec(script: String, timeoutMs: Long = 8_000L): ShellResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                execUnlocked(script, timeoutMs)
            }
        }

    private fun execUnlocked(script: String, timeoutMs: Long): ShellResult {
        var process: Process? = null
        return try {
            process = ProcessBuilder("su").start()

            val stdoutBuilder = StringBuilder()
            val stderrBuilder = StringBuilder()

            val stdoutThread = Thread {
                try {
                    process.inputStream.bufferedReader().use { reader ->
                        stdoutBuilder.append(reader.readText())
                    }
                } catch (_: IOException) {
                }
            }
            val stderrThread = Thread {
                try {
                    process.errorStream.bufferedReader().use { reader ->
                        stderrBuilder.append(reader.readText())
                    }
                } catch (_: IOException) {
                }
            }

            stdoutThread.start()
            stderrThread.start()

            try {
                process.outputStream.bufferedWriter().use { writer ->
                    writer.write(script)
                    if (!script.endsWith('\n')) writer.newLine()
                    writer.write("exit\n")
                    writer.flush()
                }
            } catch (_: IOException) {
                // su may exit immediately if denied; fall through to waitFor
            }

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                stdoutThread.join(500)
                stderrThread.join(500)
                return ShellResult(
                    exitCode = -1,
                    stdout = stdoutBuilder.toString().trim(),
                    stderr = "Command timed out after ${timeoutMs}ms",
                    timedOut = true
                )
            }

            stdoutThread.join(1000)
            stderrThread.join(1000)
            ShellResult(
                exitCode = process.exitValue(),
                stdout = stdoutBuilder.toString().trim(),
                stderr = stderrBuilder.toString().trim()
            )
        } catch (e: IOException) {
            ShellResult(
                exitCode = -1,
                stdout = "",
                stderr = e.message ?: "su not available",
                noRoot = true
            )
        } catch (e: Exception) {
            ShellResult(
                exitCode = -1,
                stdout = "",
                stderr = e.message ?: e.javaClass.simpleName
            )
        } finally {
            process?.destroy()
        }
    }

    suspend fun hasRoot(): Boolean {
        val result = exec("id -u", timeoutMs = 4_000L)
        return result.isSuccess && result.stdout.lines().any { it.trim() == "0" }
    }

    suspend fun grantSelfPermissions(packageName: String): Boolean {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        val script = """
            pm grant $safePkg android.permission.ACCESS_FINE_LOCATION 2>/dev/null || true
            pm grant $safePkg android.permission.ACCESS_COARSE_LOCATION 2>/dev/null || true
            pm grant $safePkg android.permission.READ_PHONE_STATE 2>/dev/null || true
        """.trimIndent()
        return exec(script, timeoutMs = 6_000L).isSuccess
    }

    suspend fun setLocationEnabled(enabled: Boolean): Boolean {
        val mode = if (enabled) 3 else 0
        return exec("settings put secure location_mode $mode", timeoutMs = 4_000L).isSuccess
    }
}
