package com.scr01.utilities

import android.app.Application
import com.topjohnwu.superuser.Shell

class Scr01App : Application() {
    override fun onCreate() {
        super.onCreate()
        Shell.enableVerboseLogging = BuildConfig.DEBUG
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setTimeout(10)
        )
    }
}
