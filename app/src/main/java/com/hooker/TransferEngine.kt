package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Destination-only test. No source extraction and no submission retries. */
internal class TransferEngine(
    private val service: AccessibilityService,
    private val onFinished: (String) -> Unit
) {
    companion object {
        const val DEEPSEEK_PACKAGE = "com.deepseek.chat"
        const val TEST_PAYLOAD = "TEST_PAYLOAD_FROM_HOOKER"
        private const val SEND_VIEW_ID = "com.deepseek.chat:id/chat_send"
        private const val DEADLINE_MS = 15_000L
    }

    private enum class Stage { IDLE, WAIT_FOREGROUND, WAIT_INSERTION, WAIT_CLEAR, FINISHED }
    private val handler = Handler(Looper.getMainLooper())
    private var stage = Stage.IDLE
    private var payload = ""
    private var foregroundConfirmed = false

    val isRunning: Boolean
        get() = stage != Stage.IDLE && stage != Stage.FINISHED

    fun start(value: String): Boolean {
        if (isRunning || value.isEmpty()) return false
        val launchIntent = service.packageManager.getLaunchIntentForPackage(DEEPSEEK_PACKAGE)
        if (launchIntent == null) {
            finish("FAILED_APP_NOT_INSTALLED")
            return false
        }
        payload = value
        stage = Stage.WAIT_FOREGROUND
        handler.postDelayed({ finish("FAILED_TIMEOUT") }, DEADLINE_MS)
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            finish("FAILED_LAUNCH")
            false
        }
    }

    fun onAccessibilityEvent(event: AccessibilityEvent, root: AccessibilityNodeInfo?) {
        if (!isRunning || event.packageName?.toString() != DEEPSEEK_PACKAGE) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            foregroundConfirmed = true
        }
        if (!foregroundConfirmed) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        if (root?.packageName?.toString() != DEEPSEEK_PACKAGE) return

        when (stage) {
            Stage.WAIT_FOREGROUND -> prepareAndInsert(root)
            Stage.WAIT_INSERTION -> verifyInsertionAndSend(root)
            Stage.WAIT_CLEAR -> verifyComposerCleared(root)
            else -> Unit
        }
    }

    private fun prepareAndInsert(root: AccessibilityNodeInfo) {
        val composer = findSingleComposer(root) ?: return
        val send = findSingleSend(root)
        if (send == null) {
            composer.recycle()
            return
        }
        try {
            if (composer.text?.toString().orEmpty().isNotEmpty()) {
                finish("FAILED_DIRTY_COMPOSER")
                return
            }
            if (!composer.isEnabled || !composer.isVisibleToUser) {
                finish("FAILED_COMPOSER_UNAVAILABLE")
                return
            }
            // Send may be disabled while the composer is empty; require identity and visibility now.
            if (!send.isVisibleToUser || !send.isClickable) {
                finish("FAILED_SEND_UNAVAILABLE")
                return
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, payload)
            }
            if (!composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                finish("FAILED_SET_TEXT")
                return
            }
            stage = Stage.WAIT_INSERTION
        } finally {
            composer.recycle()
            send.recycle()
        }
    }

    private fun verifyInsertionAndSend(root: AccessibilityNodeInfo) {
        val composer = findSingleComposer(root) ?: return
        try {
            if (composer.text?.toString() != payload) return
        } finally {
            composer.recycle()
        }
        val send = findSingleSend(root) ?: return
        try {
            if (!send.isEnabled || !send.isVisibleToUser || !send.isClickable) {
                finish("FAILED_SEND_UNAVAILABLE")
                return
            }
            if (!send.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                finish("FAILED_SEND_CLICK")
                return
            }
            stage = Stage.WAIT_CLEAR
        } finally {
            send.recycle()
        }
    }

    private fun verifyComposerCleared(root: AccessibilityNodeInfo) {
        val composer = findSingleComposer(root) ?: return
        try {
            if (composer.text.isNullOrEmpty()) finish("SUCCEEDED")
        } finally {
            composer.recycle()
        }
    }

    /** The diagnostic dump identified one editable android.widget.EditText, without an ID. */
    private fun findSingleComposer(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectEditTexts(root, matches)
        if (matches.size > 1) {
            matches.forEach { it.recycle() }
            finish("FAILED_AMBIGUOUS_COMPOSER")
            return null
        }
        if (matches.isEmpty()) return null
        val node = matches.single()
        if (!node.isVisibleToUser || !node.isEnabled) {
            node.recycle()
            finish("FAILED_COMPOSER_UNAVAILABLE")
            return null
        }
        return node
    }

    private fun collectEditTexts(
        node: AccessibilityNodeInfo,
        matches: MutableList<AccessibilityNodeInfo>
    ) {
        if (node.className?.toString() == "android.widget.EditText" && node.isEditable) {
            matches += AccessibilityNodeInfo.obtain(node)
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                collectEditTexts(child, matches)
            } finally {
                child.recycle()
            }
        }
    }

    /** Resolve Send by resource ID only; never use the reported bounds. */
    private fun findSingleSend(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = root.findAccessibilityNodeInfosByViewId(SEND_VIEW_ID)
        if (matches.size > 1) {
            matches.forEach { it.recycle() }
            finish("FAILED_AMBIGUOUS_SEND")
            return null
        }
        if (matches.isEmpty()) return null
        val selected = AccessibilityNodeInfo.obtain(matches.single())
        matches.forEach { it.recycle() }
        return selected
    }

    private fun finish(result: String) {
        if (stage == Stage.IDLE || stage == Stage.FINISHED) return
        stage = Stage.FINISHED
        handler.removeCallbacksAndMessages(null)
        payload = ""
        onFinished(result)
        foregroundConfirmed = false
        stage = Stage.IDLE
    }

    fun cancel() {
        if (isRunning) finish("FAILED_CANCELLED")
    }
}
