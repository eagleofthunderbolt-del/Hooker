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
            Log.w(TAG, "No installed ChatGPT/DeepSeek launcher packages detected")
            return false
        }
        dumpArmed = true
        Log.i(TAG, "Tree dump armed. Target packages=$targetPackages. Switch to ChatGPT or DeepSeek.")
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
        AccessibilityTreeDumper.dump(packageName, rootInActiveWindow)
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
