package com.hooker

import android.app.Application

class HookerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashDiagnostics(this).install()
    }
}
