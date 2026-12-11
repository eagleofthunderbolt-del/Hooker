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
            // Add a tested completion signal and message-boundary parser before routing.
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
}
