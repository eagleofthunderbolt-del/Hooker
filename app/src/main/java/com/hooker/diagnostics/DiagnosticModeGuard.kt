package com.hooker.diagnostics

import android.content.Context

/** While Diagnostic Center is open, the legacy workflow service is prevented from acting. */
object DiagnosticModeGuard {
    private const val PREFS = "diagnostic_center_mode"
    private const val ACTIVE = "active"
    fun setActive(context: Context, active: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ACTIVE, active).commit()
    }
    fun isActive(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(ACTIVE, false)
}
