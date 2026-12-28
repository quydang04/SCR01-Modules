package com.scr01.utilities.root

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RootConnectionState {
    CHECKING,
    NO_ROOT_WAITING,
    BINDING,
    CONNECTED,
    RECONNECTING
}

object RootBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(RootConnectionState.CHECKING)
    val state: StateFlow<RootConnectionState> = _state.asStateFlow()

    @Volatile
    var api: IScr01RootApi? = null
        private set

    @Volatile
    var fsManager: FileSystemManager? = null
        private set

    private var appContext: Context? = null
    private var retryJob: Job? = null
    private var probeJob: Job? = null
    private var retryAttempt = 0
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = IScr01RootApi.Stub.asInterface(service)
            api = stub
            fsManager = runCatching {
                val fsBinder = stub.fileSystemService
                if (fsBinder != null) FileSystemManager.getRemote(fsBinder) else null
            }.getOrNull()
            retryAttempt = 0
            retryJob?.cancel()
            _state.value = RootConnectionState.CONNECTED
            appContext?.let { ctx ->
                scope.launch {
                    runCatching {
                        com.scr01.utilities.service.BootCompletedReceiver.syncBootHookIfConnected(ctx)
                    }
                    runCatching {
                        if (ContextCompat.checkSelfPermission(
                                ctx,
                                Manifest.permission.ACCESS_BACKGROUND_LOCATION
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            exec(StructuredCommands.CMD_PM_GRANT_SELF, arrayOf(ctx.packageName), 8_000)
                        }
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            api = null
            fsManager = null
            bound = false
            _state.value = RootConnectionState.RECONNECTING
            scheduleRetry()
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (_state.value == RootConnectionState.CONNECTED && api != null) return
        retryNow()
    }

    fun retryNow() {
        val ctx = appContext ?: return
        retryJob?.cancel()
        probeJob?.cancel()
        probeJob = scope.launch {
            _state.value = RootConnectionState.CHECKING
            val hasRoot = runCatching { Shell.getShell().isRoot }.getOrDefault(false)
            if (!hasRoot) {
                runCatching { Shell.getCachedShell()?.close() }
                _state.value = RootConnectionState.NO_ROOT_WAITING
                scheduleRetry()
                return@launch
            }
            _state.value = RootConnectionState.BINDING
            withContext(Dispatchers.Main) {
                runCatching {
                    val intent = Intent(ctx, Scr01RootService::class.java)
                    RootService.bind(intent, connection)
                    bound = true
                }.onFailure {
                    _state.value = RootConnectionState.RECONNECTING
                    scheduleRetry()
                }
            }
            // Guard against silent bind hang
            delay(6_000L)
            if (_state.value == RootConnectionState.BINDING) {
                _state.value = RootConnectionState.RECONNECTING
                scheduleRetry()
            }
        }
    }

    private fun scheduleRetry() {
        retryJob?.cancel()
        val delays = longArrayOf(3_000L, 6_000L, 15_000L, 30_000L)
        val waitMs = delays[retryAttempt.coerceAtMost(delays.lastIndex)]
        retryAttempt++
        retryJob = scope.launch {
            delay(waitMs)
            if (_state.value != RootConnectionState.CONNECTED) {
                retryNow()
            }
        }
    }

    fun readSysNode(path: String): String = runCatching {
        api?.readSysNode(path).orEmpty()
    }.getOrDefault("")

    fun exec(cmdId: Int, args: Array<String> = emptyArray(), timeoutMs: Int = 8_000): CommandResultParcel? =
        runCatching { api?.execStructured(cmdId, args, timeoutMs) }.getOrNull()

    fun isConnected(): Boolean = _state.value == RootConnectionState.CONNECTED && api != null
}
