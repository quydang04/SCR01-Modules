package com.scr01.nettool.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.scr01.nettool.R
import com.scr01.nettool.service.TtlCoordinator
import com.scr01.nettool.ttl.HotspotBackend
import com.scr01.nettool.ttl.TtlPreferences
import com.scr01.nettool.ttl.TtlResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TtlToggleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TOGGLE_TTL) return
        val appContext = context.applicationContext
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = TtlCoordinator.toggleMaster(appContext)
                val updatedCfg = TtlCoordinator.state.value.config
                val message = when (result) {
                    is TtlResult.Success -> {
                        if (updatedCfg.enabled) {
                            val backend = when (result.status.hotspotBackendV4) {
                                HotspotBackend.IPTABLES_NATIVE -> "iptables"
                                HotspotBackend.NFQUEUE_DAEMON -> "NFQUEUE"
                                HotspotBackend.NONE -> "Sysctl"
                            }
                            appContext.getString(R.string.toast_ttl_enabled, updatedCfg.ttlValue, backend)
                        } else {
                            appContext.getString(R.string.toast_ttl_disabled)
                        }
                    }
                    is TtlResult.Failure -> {
                        appContext.getString(R.string.toast_ttl_error, result.message)
                    }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_TTL = "com.scr01.nettool.ACTION_TOGGLE_TTL"
    }
}
