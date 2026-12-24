package com.scr01.utilities.tweaks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.scr01.utilities.root.RootBridge
import com.scr01.utilities.root.StructuredCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UsbTetheringController(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isAutoRndisEnabled(): Boolean = prefs.getBoolean("auto_rndis", false)

    fun setAutoRndisEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_rndis", enabled).apply()
    }

    suspend fun currentUsbState(): String = withContext(Dispatchers.IO) {
        RootBridge.exec(StructuredCommands.CMD_GETPROP, arrayOf("sys.usb.state"), 3000)?.stdout?.trim().orEmpty()
    }

    /**
     * Switches USB function to rndis (keeping adb!) or mtp (keeping adb!).
     * Verifies sys.usb.state still contains `adb` after switching; auto-reverts to mtp if adb drops.
     */
    suspend fun setRndis(enable: Boolean): Result<String> = withContext(Dispatchers.IO) {
        val fn = if (enable) "rndis" else "mtp"
        val res = RootBridge.exec(StructuredCommands.CMD_SVC_USB, arrayOf(fn), 5000)
        if (res?.isSuccess != true) {
            return@withContext Result.failure(IllegalStateException(res?.stderr ?: "svc usb failed"))
        }
        delay(1_500L)
        val state = currentUsbState()
        if (enable && !state.contains("adb")) {
            // Immediate fail-safe revert to keep ADB alive!
            RootBridge.exec(StructuredCommands.CMD_SVC_USB, arrayOf("mtp"), 5000)
            return@withContext Result.failure(IllegalStateException("ADB dropped in state='$state'; reverted to mtp,adb"))
        }
        Result.success(state.ifBlank { "$fn,adb" })
    }

    companion object {
        private const val PREFS = "scr01_usb_prefs"
    }
}

class UsbStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.hardware.usb.action.USB_STATE") return
        val connected = intent.getBooleanExtra("connected", false)
        val configured = intent.getBooleanExtra("configured", false)
        val rndis = intent.getBooleanExtra("rndis", false)
        if (!connected || !configured || rndis) return
        val ctrl = UsbTetheringController(context)
        if (!ctrl.isAutoRndisEnabled()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (RootBridge.isConnected()) {
                    ctrl.setRndis(true)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
