package com.hooker

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    }

    @Volatile private var lastSnapshot = ""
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
        if (event?.packageName?.toString() != CHATGPT_PACKAGE) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        val snapshot = ChatTreeParser.extractVisibleText(rootInActiveWindow)
            .joinToString("\n").trim()
        if (snapshot.isNotBlank() && snapshot != lastSnapshot) {
            lastSnapshot = snapshot
            Log.d(TAG, "ChatGPT tree changed; snapshot length=${snapshot.length}")
            // A tree change is not proof that assistant generation has finished.
            // Route only after a tested message-boundary and completion detector exists.
        }
    }

    /**
     * Entry point for a future verified assistant-message detector.
     * It is intentionally not called automatically until generation completion
     * and assistant-message extraction are reliable.
     */
    fun processVerifiedAssistantMessage(message: String) {
        val endpoint = getSharedPreferences("hooker", MODE_PRIVATE)
            .getString("endpoint", "").orEmpty()
        if (endpoint.isBlank()) {
            Log.e(TAG, "No API endpoint configured")
            return
        }
        if (!orchestrator.processCompletedAssistantMessage(endpoint, message)) {
            Log.w(TAG, "Message ignored: orchestrator busy or message empty")
        }
    }

    /** Inserts text only. This method deliberately does not submit the message. */
    fun insertIntoFocusedComposer(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val editable = findFocusedEditable(root) ?: return false
        return try {
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } finally {
            editable.recycle()
        }
    }

    private fun findFocusedEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return AccessibilityNodeInfo.obtain(node)
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            val found = try { findFocusedEditable(child) } finally { child.recycle() }
            if (found != null) return found
        }
        return null
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        if (::orchestrator.isInitialized) orchestrator.shutdown()
        super.onDestroy()
    }
}
