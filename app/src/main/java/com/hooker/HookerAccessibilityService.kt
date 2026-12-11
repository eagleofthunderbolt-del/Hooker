package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"
        const val PACKAGE_A = UiBridge.PACKAGE_A
        const val PACKAGE_B = UiBridge.PACKAGE_B
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var foregroundPackage: String? = null
    private lateinit var orchestrator: ConversationOrchestrator

    override fun onServiceConnected() {
        super.onServiceConnected()
        orchestrator = ConversationOrchestrator(
            httpClient = HookerHttpClient(),
            insertReply = ::insertIntoFocusedComposer,
            onStateChanged = { Log.i(TAG, "state=$it") }
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        foregroundPackage = pkg
        if (pkg != PACKAGE_A && pkg != PACKAGE_B) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        Log.d(TAG, "Accessibility event from target package=$pkg")
    }

    /**
     * Returns null unless the active package matches and the accessibility
     * tree exposes an explicit assistant/model role marker. Generic "last
     * text node" extraction is intentionally rejected as unsafe.
     */
    fun extractLatestAssistantMessage(packageName: String): String? {
        return UiBridge.extractLatestAssistantMessage(
            activePackage = foregroundPackage,
            requestedPackage = packageName,
            root = rootInActiveWindow
        )
    }

    /**
     * Launches a target and schedules transfer only after a bounded settling
     * interval. Returns true when the operation was accepted, not when sent.
     * Android may block activity launches from a background service; failures
     * are logged and the user must open the target app manually.
     */
    fun sendToApp(packageName: String, text: String): Boolean {
        if (packageName != PACKAGE_A && packageName != PACKAGE_B) return false
        if (text.isBlank()) return false

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return false

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            mainHandler.postDelayed({
                if (foregroundPackage != packageName) {
                    Log.e(TAG, "Target app did not become active; transfer aborted")
                    return@postDelayed
                }
                val root = rootInActiveWindow
                val composer = UiBridge.findComposer(root)
                if (composer == null) {
                    Log.e(TAG, "No visible editable composer in $packageName")
                    return@postDelayed
                }
                val inserted = try {
                    val args = android.os.Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            text
                        )
                    }
                    composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                } finally {
                    composer.recycle()
                }
                if (!inserted) {
                    Log.e(TAG, "ACTION_SET_TEXT failed; send aborted")
                    return@postDelayed
                }

                val freshRoot = rootInActiveWindow
                val send = UiBridge.findExplicitSendControl(freshRoot)
                if (send == null) {
                    Log.e(TAG, "No explicitly labeled Send control; text left in composer")
                    return@postDelayed
                }
                val clicked = try { send.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    finally { send.recycle() }
                if (!clicked) Log.e(TAG, "Send control click failed")
                else Log.i(TAG, "Send action accepted for $packageName")
            }, 10_000L)
            true
        } catch (error: Exception) {
            Log.e(TAG, "Unable to launch target app; user action required", error)
            false
        }
    }

    /** Inserts text only; does not submit. Retained for the earlier API bridge prototype. */
    fun insertIntoFocusedComposer(text: String): Boolean {
        val composer = UiBridge.findComposer(rootInActiveWindow) ?: return false
        return try {
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } finally {
            composer.recycle()
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        if (::orchestrator.isInitialized) orchestrator.shutdown()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
