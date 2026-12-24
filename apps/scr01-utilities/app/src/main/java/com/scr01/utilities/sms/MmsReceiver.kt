package com.scr01.utilities.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Minimal empty WAP_PUSH_DELIVER_ACTION receiver required by Android 11 Default SMS Role.
 * Deliberately excludes android-smsmms to keep APK & RAM footprint minimal on SCR01.
 */
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // No-op stub
    }
}
