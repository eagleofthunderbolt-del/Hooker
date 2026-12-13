package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * ChatGPT insertion-only diagnostic. It never clicks, gestures, submits, or targets Stop.
 * Cleanup is attempted once, and only while a freshly reacquired unique composer still
 * contains the exact fixed test payload.
 */
internal class ChatGptInsertionDiagnostic(
    private val service: AccessibilityService,
    private val onFinished: (String) -> Unit
) {
    companion object {
        private const val TAG = "HookerTransfer"
        private const val PACKAGE_NAME = "com.openai.chatgpt"
        private const val TEST_PAYLOAD = "HOOKER_INSERTION_DIAGNOSTIC"
        private const val DEADLINE_MS = 15_000L
        private const val STABLE_WINDOW_MS = 750L
        private const val POLL_INTERVAL_MS = 100L
        private const val VERIFY_INSERTION_DEADLINE_MS = 2_500L
        private const val VERIFY_CLEANUP_DEADLINE_MS = 2_500L
        private const val MAX_NODES = 512
        private const val MAX_DEPTH = 50
        private const val MIN_COMPOSER_TOP_FRACTION = 0.60f
        private const val SEND_LABEL = "Send Message"
    }

    private enum class Stage { FINISHED, WAIT_FOREGROUND, INSERT, VERIFY_INSERTION, CLEAR, VERIFY_CLEAR }
    private data class Entry(val node: AccessibilityNodeInfo, val depth: Int)
    private data class Scan(
        val composerCount: Int,
        val composer: AccessibilityNodeInfo?,
        val sendLabelCount: Int,
        val visitedNodes: Int,
        val incomplete: Boolean,
        val maxDepthReached: Int,
        val incompleteReason: String,
        val maxChildIndexReached: Int
    )

    private val handler = Handler(Looper.getMainLooper())
    private var stage = Stage.FINISHED
    private var startedAt = 0L
    private var stableSince = 0L
    private var stableWindowId = -1
    private var windowBounds: Rect? = null
    private var poll: Runnable? = null
    private var insertionState = "FAILED_UI_STATE_UNKNOWN_OR_BUSY"
    private var cleanupAttempted = false
    private var stageDeadlineAt = 0L

    val isRunning: Boolean get() = stage != Stage.FINISHED

    fun start(): Boolean {
        if (isRunning) return false
        // This diagnostic is safe in send-enabled builds because it never invokes Send or Stop.
        startedAt = SystemClock.elapsedRealtime()
        stage = Stage.WAIT_FOREGROUND
        DiagnosticLogger.i(TAG, "ChatGPT insertion diagnostic armed; payloadChars=" + TEST_PAYLOAD.length +
            "; diagnosticOnly=" + BuildConfig.DIAGNOSTIC_ONLY + "; sendEnabled=" + BuildConfig.SEND_ENABLED)
        return schedule(0L)
    }

    private fun schedule(delayMs: Long = POLL_INTERVAL_MS): Boolean {
        if (!isRunning) return false
        poll?.let(handler::removeCallbacks)
        val next = Runnable { poll = null; advance() }
        poll = next
        if (!handler.postDelayed(next, delayMs)) {
            finish("FAILED_DIAGNOSTIC_POLL_SCHEDULING")
            return false
        }
        return true
    }

    private fun advance() {
        if (!isRunning) return
        if (SystemClock.elapsedRealtime() - startedAt >= DEADLINE_MS) {
            finish(if (stage == Stage.VERIFY_CLEAR) "FAILED_CLEANUP_NOT_CONFIRMED" else "FAILED_DIAGNOSTIC_DEADLINE")
            return
        }
        // Resolve ChatGPT explicitly even when Hooker owns the active/focused window.
        val targetWindow = ChatGptWindowResolver.resolve(service, PACKAGE_NAME)
        val root = targetWindow.root
        if (root == null) {
            if (stage == Stage.WAIT_FOREGROUND) {
                stableWindowId = -1
                stableSince = 0L
                schedule()
            } else {
                finish("FAILED_TARGET_WINDOW_LOST:" + targetWindow.status)
            }
            return
        }
        try {
            if (root.packageName?.toString() != PACKAGE_NAME ||
                root.windowId != targetWindow.windowId
            ) {
                if (stage == Stage.WAIT_FOREGROUND) {
                    stableWindowId = -1
                    stableSince = 0L
                    schedule()
                } else finish("FAILED_TARGET_WINDOW_ROOT_MISMATCH")
                return
            }
            val bounds = Rect(targetWindow.bounds ?: Rect())
            if (bounds.isEmpty) {
                finish("FAILED_TARGET_WINDOW_BOUNDS")
                return
            }
            if (stage == Stage.WAIT_FOREGROUND) {
                if (targetWindow.windowId != stableWindowId || bounds != windowBounds) {
                    stableWindowId = targetWindow.windowId
                    windowBounds = Rect(bounds)
                    stableSince = SystemClock.elapsedRealtime()
                    schedule()
                    return
                }
                if (SystemClock.elapsedRealtime() - stableSince < STABLE_WINDOW_MS) {
                    schedule()
                    return
                }
                stage = Stage.INSERT
            } else if (targetWindow.windowId != stableWindowId || bounds != windowBounds) {
                finish("FAILED_TARGET_WINDOW_CHANGED")
                return
            }
            when (stage) {
                Stage.INSERT -> insertIntoEmptyComposer(root, bounds)
                Stage.VERIFY_INSERTION -> verifyInsertedText(root, bounds)
                Stage.CLEAR -> clearOnlyExactTestText(root, bounds)
                Stage.VERIFY_CLEAR -> verifyComposerCleared(root, bounds)
                else -> Unit
            }
        } catch (error: Exception) {
            DiagnosticLogger.e(TAG, "ChatGPT insertion diagnostic exception: " + error.javaClass.simpleName)
            finish("FAILED_DIAGNOSTIC_EXCEPTION")
        } finally {
            root.recycle()
        }
        if (isRunning) schedule()
    }

    private fun insertIntoEmptyComposer(root: AccessibilityNodeInfo, windowBounds: Rect) {
        val scan = scan(root, windowBounds)
        try {
            if (scan.incomplete) { finish("FAILED_DISCOVERY_INCOMPLETE_BEFORE_INSERTION"); return }
            if (scan.composerCount != 1 || scan.composer == null) {
                finish(if (scan.composerCount > 1) "FAILED_COMPOSER_AMBIGUOUS" else "FAILED_COMPOSER_NOT_FOUND")
                return
            }
            if (scan.composer.text?.toString() != "") {
                finish("FAILED_DIRTY_COMPOSER")
                return
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, TEST_PAYLOAD)
            }
            val accepted = scan.composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            DiagnosticLogger.i(TAG, "ChatGPT insertion ACTION_SET_TEXT accepted=" + accepted +
                "; payloadChars=" + TEST_PAYLOAD.length)
            if (!accepted) { finish("FAILED_INSERTION_ACTION_REJECTED"); return }
            stage = Stage.VERIFY_INSERTION
            stageDeadlineAt = SystemClock.elapsedRealtime() + VERIFY_INSERTION_DEADLINE_MS
        } finally {
            scan.composer?.recycle()
        }
    }

    private fun verifyInsertedText(root: AccessibilityNodeInfo, windowBounds: Rect) {
        val scan = scan(root, windowBounds)
        try {
            if (scan.incomplete || scan.composerCount != 1 || scan.composer == null ||
                scan.composer.text?.toString() != TEST_PAYLOAD
            ) {
                retryVerificationOrFinish(
                    "FAILED_INSERTION_NOT_CONFIRMED",
                    "insertion",
                    scan
                )
                return
            }
            insertionState = if (scan.sendLabelCount == 1) {
                "INSERTION_VERIFIED_SEND_LABEL_PRESENT"
            } else {
                "FAILED_UI_STATE_UNKNOWN_OR_BUSY"
            }
            DiagnosticLogger.i(TAG, "ChatGPT insertion verified; sendLabelCount=" + scan.sendLabelCount +
                "; state=" + insertionState + "; visitedNodes=" + scan.visitedNodes +
                "; no Send or Stop action will be performed")
            stage = Stage.CLEAR
        } finally {
            scan.composer?.recycle()
        }
    }

    private fun clearOnlyExactTestText(root: AccessibilityNodeInfo, windowBounds: Rect) {
        if (cleanupAttempted) { finish("FAILED_CLEANUP_ALREADY_ATTEMPTED"); return }
        val scan = scan(root, windowBounds)
        try {
            if (scan.incomplete || scan.composerCount != 1 || scan.composer == null) {
                finish("FAILED_CLEANUP_PRESERVED_UNVERIFIED_COMPOSER")
                return
            }
            if (scan.composer.text?.toString() != TEST_PAYLOAD) {
                finish("FAILED_CLEANUP_PRESERVED_CHANGED_DRAFT")
                return
            }
            cleanupAttempted = true
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            val accepted = scan.composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            DiagnosticLogger.i(TAG, "ChatGPT cleanup ACTION_SET_TEXT accepted=" + accepted +
                "; no Send or Stop action")
            if (!accepted) { finish("FAILED_CLEANUP_ACTION_REJECTED"); return }
            stage = Stage.VERIFY_CLEAR
            stageDeadlineAt = SystemClock.elapsedRealtime() + VERIFY_CLEANUP_DEADLINE_MS
        } finally {
            scan.composer?.recycle()
        }
    }

    private fun verifyComposerCleared(root: AccessibilityNodeInfo, windowBounds: Rect) {
        val scan = scan(root, windowBounds)
        try {
            if (scan.incomplete || scan.composerCount != 1 || scan.composer == null) {
                retryVerificationOrFinish(
                    "FAILED_CLEANUP_NOT_CONFIRMED",
                    "cleanup",
                    scan
                )
                return
            }

            // A null AccessibilityNodeInfo.text is unknown, never evidence of an empty draft.
            val composerText = scan.composer.text?.toString()
            if (composerText == null) {
                DiagnosticLogger.w(TAG, "ChatGPT cleanup verification: composer text is null; draft state unknown")
                finish("DRAFT_STATE_UNKNOWN")
                return
            }
            if (composerText.isNotEmpty()) {
                retryVerificationOrFinish(
                    "FAILED_CLEANUP_NOT_CONFIRMED",
                    "cleanup",
                    scan
                )
                return
            }

            finish(if (insertionState == "FAILED_UI_STATE_UNKNOWN_OR_BUSY") {
                "FAILED_UI_STATE_UNKNOWN_OR_BUSY_CLEANUP_VERIFIED"
            } else {
                "INSERTION_VERIFIED_AND_CLEANUP_VERIFIED"
            })
        } finally {
            scan.composer?.recycle()
        }
    }

    /**
     * Verification scans may observe a transient accessibility-tree gap after Compose updates.
     * Retry within a short stage deadline; never repeat insertion or cleanup actions here.
     */
    private fun retryVerificationOrFinish(
        failureResult: String,
        phase: String,
        scan: Scan
    ) {
        if (SystemClock.elapsedRealtime() < stageDeadlineAt) return
        DiagnosticLogger.w(
            TAG,
            "ChatGPT $phase verification deadline expired; composerCount=" + scan.composerCount +
                "; traversalIncomplete=" + scan.incomplete +
                "; incompleteReason=" + scan.incompleteReason +
                "; visitedNodes=" + scan.visitedNodes +
                "; maxDepthReached=" + scan.maxDepthReached +
                "; maxChildIndexReached=" + scan.maxChildIndexReached
        )
        finish(failureResult)
    }

    /** Complete bounded traversal. Incomplete scans never authorize text actions. */
    private fun scan(root: AccessibilityNodeInfo, windowBounds: Rect): Scan {
        if (windowBounds.isEmpty) {
            return Scan(0, null, 0, 0, true, 0, "WINDOW_BOUNDS_UNAVAILABLE", -1)
        }
        val composerTopThreshold = windowBounds.top + windowBounds.height() * MIN_COMPOSER_TOP_FRACTION
        val queue = ArrayDeque<Entry>()
        queue.addLast(Entry(AccessibilityNodeInfo.obtain(root), 0))
        var visited = 0
        var composerCount = 0
        var sendCount = 0
        var composer: AccessibilityNodeInfo? = null
        var incomplete = false
        var incompleteReason = "NONE"
        var maxDepthReached = 0
        var maxChildIndexReached = -1
        try {
            while (queue.isNotEmpty()) {
                val entry = queue.removeFirst()
                val node = entry.node
                try {
                    visited++
                    if (visited > MAX_NODES) {
                        incomplete = true
                        incompleteReason = "NODE_BUDGET"
                        break
                    }
                    if (entry.depth > MAX_DEPTH) {
                        incomplete = true
                        incompleteReason = "DEPTH_LIMIT"
                        break
                    }
                    maxDepthReached = maxOf(maxDepthReached, entry.depth)
                    val nodeBounds = Rect().also(node::getBoundsInScreen)
                    val plausibleComposerBounds = !nodeBounds.isEmpty &&
                        nodeBounds.top >= composerTopThreshold &&
                        nodeBounds.left >= windowBounds.left &&
                        nodeBounds.top >= windowBounds.top &&
                        nodeBounds.right <= windowBounds.right &&
                        nodeBounds.bottom <= windowBounds.bottom
                    if (node.className?.toString() == "android.widget.EditText" &&
                        node.isEditable && node.isEnabled && node.isVisibleToUser &&
                        node.isClickable && plausibleComposerBounds
                    ) {
                        composerCount++
                        if (composerCount == 1) composer = AccessibilityNodeInfo.obtain(node)
                    }
                    if (node.contentDescription?.toString() == SEND_LABEL) sendCount++
                    val count = node.childCount
                    for (index in 0 until count) {
                        maxChildIndexReached = maxOf(maxChildIndexReached, index)
                        if (visited + queue.size >= MAX_NODES) {
                            incomplete = true
                            incompleteReason = "NODE_BUDGET"
                            break
                        }
                        val child = try {
                            node.getChild(index)
                        } catch (_: Exception) {
                            incomplete = true
                            incompleteReason = "EXCEPTION"
                            break
                        }
                        if (child == null) {
                            incomplete = true
                            incompleteReason = "CHILD_UNAVAILABLE"
                            break
                        }
                        queue.addLast(Entry(child, entry.depth + 1))
                    }
                    if (incomplete) break
                } finally {
                    node.recycle()
                }
            }
        } catch (_: Exception) {
            incomplete = true
            incompleteReason = "EXCEPTION"
        } finally {
            while (queue.isNotEmpty()) {
                try { queue.removeFirst().node.recycle() } catch (_: Exception) { }
            }
        }
        if (incomplete || composerCount != 1) {
            composer?.recycle()
            composer = null
        }
        return Scan(
            composerCount,
            composer,
            sendCount,
            visited,
            incomplete,
            maxDepthReached,
            incompleteReason,
            maxChildIndexReached
        )
    }

    private fun finish(result: String) {
        if (stage == Stage.FINISHED) return
        stage = Stage.FINISHED
        poll?.let(handler::removeCallbacks)
        poll = null
        DiagnosticLogger.i(TAG, "ChatGPT insertion diagnostic finished result=" + result +
            "; sendEnabled=" + BuildConfig.SEND_ENABLED)
        onFinished(result)
    }

    fun cancel() { if (isRunning) finish("FAILED_CANCELLED") }
    fun shutdown() = cancel()
}
