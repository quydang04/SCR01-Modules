package com.scr01.utilities.sms

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Minimal RESPOND_VIA_MESSAGE stub required by Android 11 Default SMS Role.
 */
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
