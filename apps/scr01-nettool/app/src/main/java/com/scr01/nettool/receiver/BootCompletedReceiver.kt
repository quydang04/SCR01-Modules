package com.scr01.nettool.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.scr01.nettool.service.TtlCoordinator
import com.scr01.nettool.ttl.TtlPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = TtlPreferences(context)
        val config = prefs.loadConfig()
        if (!config.enabled || !config.applyOnBoot) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TtlCoordinator.applySavedConfig(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
