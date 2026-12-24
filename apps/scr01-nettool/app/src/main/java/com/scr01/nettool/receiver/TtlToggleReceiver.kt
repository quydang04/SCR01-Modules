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
        val action = intent.action ?: return
        if (action != ACTION_TOGGLE_TTL && action != ACTION_SET_TTL) return
        val appContext = context.applicationContext
        val silent = intent.getBooleanExtra(EXTRA_SILENT, false)
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = if (action == ACTION_SET_TTL) {
                    val current = TtlPreferences(appContext).loadConfig()
                    val enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
                    val rawTtl = if (intent.hasExtra(EXTRA_TTL_VALUE)) {
                        intent.getIntExtra(EXTRA_TTL_VALUE, current.ttlValue)
                    } else {
                        current.ttlValue
                    }
                    if (enabled && rawTtl !in 1..255) {
                        TtlResult.Failure("TTL must be between 1 and 255")
                    } else {
                        val next = current.copy(
                            enabled = enabled,
                            ttlValue = if (enabled) rawTtl else current.ttlValue
                        )
                        TtlCoordinator.applyConfig(appContext, next)
                    }
                } else {
                    TtlCoordinator.toggleMaster(appContext)
                }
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
                if (!silent) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_TTL = "com.scr01.nettool.ACTION_TOGGLE_TTL"
        const val ACTION_SET_TTL = "com.scr01.nettool.ACTION_SET_TTL"
        const val EXTRA_ENABLED = "enabled"
        const val EXTRA_TTL_VALUE = "ttl_value"
        const val EXTRA_SILENT = "silent"
    }
}
