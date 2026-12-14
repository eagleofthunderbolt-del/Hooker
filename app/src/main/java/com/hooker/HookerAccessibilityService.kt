package com.hooker

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Diagnostic-only service: no clicks, typing, launching, or submissions. */
class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"

        @Volatile private var activeService: HookerAccessibilityService? = null
        @Volatile private var targetPackages: Set<String> = emptySet()

        @Volatile
        var latestDump: String? = null
            private set

        fun configureTargetPackages(packages: Set<String>) {
            targetPackages = packages.toSet()
        }

        fun armTreeDump(): Boolean = activeService?.armDump() ?: false
        fun isConnected(): Boolean = activeService != null
    }

    @Volatile private var dumpArmed = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        Log.i(TAG, "Diagnostic service connected; read-only mode")
    }

    private fun armDump(): Boolean {
        if (targetPackages.isEmpty()) {
            Log.w(TAG, "Both Agogo and ChatGPT endpoint packages must be detected")
            return false
        }
        latestDump = null
        dumpArmed = true
        Log.i(TAG, "Tree dump armed. Target packages=$targetPackages. Switch to Agogo browser or ChatGPT Android.")
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!dumpArmed || event == null) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in targetPackages) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return

        dumpArmed = false
        Log.i(TAG, "Capturing read-only tree package=$packageName event=${event.eventType}")
        latestDump = AccessibilityTreeDumper.dump(packageName, rootInActiveWindow)
        Log.i(TAG, "Diagnostic tree captured in memory; chars=${latestDump?.length ?: 0}")
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        dumpArmed = false
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
