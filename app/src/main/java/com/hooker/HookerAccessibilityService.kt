package com.hooker

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Diagnostic-only service: no clicks, typing, launching, or submissions. */
class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        const val GEMINI_PACKAGE = "com.google.android.apps.bard"

        @Volatile private var activeService: HookerAccessibilityService? = null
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
        dumpArmed = true
        Log.i(TAG, "Tree dump armed. Switch to ChatGPT or Gemini to capture its tree.")
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!dumpArmed || event == null) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName != CHATGPT_PACKAGE && packageName != GEMINI_PACKAGE) return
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
