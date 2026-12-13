package com.hooker

/**
 * Tracks one automatic passive-inspection attempt per Hooker foreground session.
 * A window-state transition to another package ends the session; content-change
 * events do not, because the inactive split-screen pane may still emit them.
 */
internal class BackgroundInspectionForegroundSession(
    private val hookerPackage: String = "com.hooker"
) {
    private var hookerForeground = false

    fun onWindowStateChanged(packageName: String?): Boolean {
        if (packageName == hookerPackage) {
            if (hookerForeground) return false
            hookerForeground = true
            return true
        }
        hookerForeground = false
        return false
    }

    fun isHookerForeground(): Boolean = hookerForeground

    fun reset() {
        hookerForeground = false
    }
}
