package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Read-only ChatGPT discovery diagnostic.
 * No text injection, click, gesture, or submission API is used by this adapter.
 */
internal class ChatGptDestinationAdapter(
    private val service: AccessibilityService,
    private val onFinished: (String) -> Unit
) {
    companion object {
        const val PACKAGE_NAME = "com.openai.chatgpt"
        private const val TAG = "HookerTransfer"
        private const val DEADLINE_MS = 15_000L
        private const val STABLE_WINDOW_MS = 1_000L
        private const val BATCH_SIZE = 64
        private const val MAX_DISCOVERED_NODES = 256
        private const val MAX_DEPTH = 60
        private const val PRUNE_ABOVE_WINDOW_FRACTION = 0.75f
        private const val MIN_COMPOSER_TOP_FRACTION = 0.60f
        private const val SEND_LABEL = "Send Message"
    }

    private enum class Stage { IDLE, FOREGROUND, SCANNING, FINISHED }

    private data class Entry(val node: AccessibilityNodeInfo, val depth: Int)
    private data class Match(val node: AccessibilityNodeInfo, val bounds: Rect)

    private enum class PayloadEvidence {
        FOUND,
        NOT_FOUND,
        UNAVAILABLE_UNVERIFIED_CONTAINER
    }

    private val handler = Handler(Looper.getMainLooper())
    private var stage = Stage.IDLE
    private var payloadLength = 0
    private var startedAt = 0L
    private var stableSince = 0L
    private var candidateWindowId = -1
    private var activeWindowId = -1
    private var activeWindowBounds: Rect? = null
    private var discoveredNodes = 0
    private var prunedNodes = 0
    private var maxDepthReached = 0
    private var scanStartedAt = 0L
    private var composerCount = 0
    private var sendLabelCount = 0
    private var traversalIncomplete = false
    private var composerMatch: Match? = null
    private var sendMatch: Match? = null
    private val queue = ArrayDeque<Entry>()
    private var poll: Runnable? = null

    val isRunning: Boolean
        get() = stage != Stage.IDLE && stage != Stage.FINISHED

    fun start(value: String): Boolean {
        if (isRunning || value.isBlank()) return false

        // Retain metadata only. The payload itself is neither stored nor inspected.
        payloadLength = value.length
        startedAt = SystemClock.uptimeMillis()
        stage = Stage.FOREGROUND
        DiagnosticLogger.i(
            TAG,
            "ChatGPT read-only discovery started; payloadChars=$payloadLength; " +
                "diagnosticOnly=${BuildConfig.DIAGNOSTIC_ONLY}; sendEnabled=${BuildConfig.SEND_ENABLED}"
        )
        schedule(0L)
        return true
    }

    private fun schedule(delayMs: Long = 16L) {
        if (!isRunning) return
        poll?.let(handler::removeCallbacks)
        val next = Runnable {
            poll = null
            advance()
        }
        poll = next
        if (!handler.postDelayed(next, delayMs)) {
            finish("FAILED_DIAGNOSTIC_POLL_SCHEDULING")
        }
    }

    private fun advance() {
        if (!isRunning) return
        if (SystemClock.uptimeMillis() - startedAt >= DEADLINE_MS) {
            finish("FAILED_DIAGNOSTIC_DEADLINE")
            return
        }

        val root = service.rootInActiveWindow
        if (root == null) {
            if (stage == Stage.FOREGROUND) {
                candidateWindowId = -1
                schedule()
            } else {
                finish("FAILED_ACTIVE_WINDOW_LOST")
            }
            return
        }

        try {
            if (root.packageName?.toString() != PACKAGE_NAME) {
                if (stage == Stage.FOREGROUND) {
                    candidateWindowId = -1
                    schedule()
                } else {
                    finish("FAILED_ACTIVE_WINDOW_PACKAGE_CHANGED")
                }
                return
            }

            val currentBounds = Rect().also(root::getBoundsInScreen)
            if (currentBounds.isEmpty) {
                finish("FAILED_ACTIVE_WINDOW_BOUNDS")
                return
            }

            when (stage) {
                Stage.FOREGROUND -> {
                    if (candidateWindowId != root.windowId) {
                        candidateWindowId = root.windowId
                        stableSince = SystemClock.uptimeMillis()
                        schedule()
                        return
                    }
                    if (SystemClock.uptimeMillis() - stableSince < STABLE_WINDOW_MS) {
                        schedule()
                        return
                    }

                    activeWindowId = root.windowId
                    activeWindowBounds = Rect(currentBounds)
                    queue.addLast(Entry(AccessibilityNodeInfo.obtain(root), 0))
                    discoveredNodes = 1
                    prunedNodes = 0
                    maxDepthReached = 0
                    scanStartedAt = SystemClock.uptimeMillis()
                    stage = Stage.SCANNING
                    schedule(0L)
                    return
                }

                Stage.SCANNING -> {
                    if (root.windowId != activeWindowId || currentBounds != activeWindowBounds) {
                        finish("FAILED_ACTIVE_WINDOW_CHANGED_DURING_SCAN")
                        return
                    }
                    processBatch()
                }

                else -> Unit
            }
        } catch (error: Exception) {
            DiagnosticLogger.e(
                TAG,
                "Read-only discovery exception type=${error.javaClass.simpleName}"
            )
            finish("FAILED_DIAGNOSTIC_EXCEPTION")
            return
        } finally {
            root.recycle()
        }

        if (stage == Stage.SCANNING) {
            if (queue.isEmpty()) finishDiscovery()
            else schedule()
        }
    }

    /** Processes one bounded BFS batch; all queued nodes are owned by this adapter. */
    private fun processBatch() {
        var processed = 0
        val window = activeWindowBounds ?: run {
            finish("FAILED_ACTIVE_WINDOW_BOUNDS")
            return
        }

        while (queue.isNotEmpty() && processed < BATCH_SIZE) {
            val entry = queue.removeFirst()
            val node = entry.node
            processed++

            try {
                if (!node.refresh()) {
                    traversalIncomplete = true
                    finish("FAILED_NODE_REFRESH_DURING_SCAN")
                    return
                }
                if (entry.depth > MAX_DEPTH) {
                    traversalIncomplete = true
                    finish("FAILED_DISCOVERY_DEPTH_LIMIT")
                    return
                }
                if (entry.depth > maxDepthReached) maxDepthReached = entry.depth

                inspectNode(node, window)
                if (composerCount > 1 || sendLabelCount > 1) {
                    finish("FAILED_DISCOVERY_AMBIGUOUS")
                    return
                }

                val childCount = node.childCount
                val pruneBoundary = window.top + window.height() * PRUNE_ABOVE_WINDOW_FRACTION
                for (index in 0 until childCount) {
                    val child = try {
                        node.getChild(index)
                    } catch (_: Exception) {
                        null
                    }
                    if (child == null) {
                        traversalIncomplete = true
                        finish("FAILED_DISCOVERY_CHILD_UNAVAILABLE")
                        return
                    }

                    var enqueued = false
                    try {
                        val childBounds = Rect().also(child::getBoundsInScreen)
                        // Bounds are screen coordinates. Prune only nodes fully above
                        // the lower-quarter search region; empty bounds remain eligible.
                        if (!childBounds.isEmpty && childBounds.bottom < pruneBoundary) {
                            prunedNodes++
                            continue
                        }

                        if (discoveredNodes >= MAX_DISCOVERED_NODES) {
                            traversalIncomplete = true
                            finish("FAILED_DISCOVERY_NODE_BUDGET")
                            return
                        }

                        discoveredNodes++
                        queue.addLast(Entry(child, entry.depth + 1))
                        enqueued = true
                    } finally {
                        if (!enqueued) child.recycle()
                    }
                }
            } catch (_: Exception) {
                traversalIncomplete = true
                finish("FAILED_DISCOVERY_NODE_ACCESS")
                return
            } finally {
                node.recycle()
            }
        }
    }

    private fun inspectNode(node: AccessibilityNodeInfo, window: Rect) {
        val bounds = Rect().also(node::getBoundsInScreen)
        val visibleAndInside = node.isVisibleToUser && !bounds.isEmpty &&
            bounds.left >= window.left && bounds.top >= window.top &&
            bounds.right <= window.right && bounds.bottom <= window.bottom
        if (!visibleAndInside) return

        if (node.className?.toString() == "android.widget.EditText" &&
            node.isEditable && node.isEnabled && node.isClickable
        ) {
            val threshold = window.top + window.height() * MIN_COMPOSER_TOP_FRACTION
            if (bounds.top > threshold) {
                composerCount++
                if (composerCount == 1) {
                    composerMatch = Match(AccessibilityNodeInfo.obtain(node), Rect(bounds))
                }
            }
        }

        if (node.contentDescription?.toString() == SEND_LABEL) {
            sendLabelCount++
            if (sendLabelCount == 1) {
                sendMatch = findNearestClickableAncestor(node, window)
            }
        }
    }

    /** Returns one owned copy of the nearest clickable ancestor, or null. */
    private fun findNearestClickableAncestor(
        label: AccessibilityNodeInfo,
        window: Rect
    ): Match? {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(label)
        var hops = 0
        try {
            while (current != null && hops < 12) {
                val candidate = current
                val bounds = Rect().also(candidate::getBoundsInScreen)
                val insideWindow = !bounds.isEmpty &&
                    bounds.left >= window.left && bounds.top >= window.top &&
                    bounds.right <= window.right && bounds.bottom <= window.bottom
                if (insideWindow && candidate.isClickable && candidate.isEnabled &&
                    candidate.isVisibleToUser
                ) {
                    current = null
                    return Match(candidate, Rect(bounds))
                }

                val parent = candidate.parent
                candidate.recycle()
                current = parent
                hops++
            }
            current?.recycle()
            current = null
            return null
        } catch (_: Exception) {
            current?.recycle()
            current = null
            return null
        }
    }

    private fun finishDiscovery() {
        val composer = composerMatch
        val send = sendMatch
        val composerValid = composerCount == 1 && composer != null
        val sendValid = sendLabelCount == 1 && send != null

        DiagnosticLogger.i(
            TAG,
            "ChatGPT read-only discovery result; composerCount=$composerCount; " +
                "composerFound=$composerValid; composerBounds=${composer?.bounds}; " +
                "sendLabelCount=$sendLabelCount; sendFound=$sendValid; " +
                "sendSemanticLabelExact=${sendLabelCount == 1}; sendBounds=${send?.bounds}; " +
                "visitedNodes=$discoveredNodes; traversalIncomplete=$traversalIncomplete; " +
                "payloadEvidence=${scanPayload()}"
        )

        val result = when {
            traversalIncomplete -> "FAILED_DISCOVERY_INCOMPLETE"
            composerCount > 1 -> "FAILED_COMPOSER_AMBIGUOUS"
            sendLabelCount > 1 -> "FAILED_SEND_LABEL_AMBIGUOUS"
            !composerValid -> "FAILED_COMPOSER_NOT_FOUND"
            !sendValid -> "FAILED_UI_STATE_UNKNOWN_OR_BUSY"
            else -> "DIAGNOSTIC_ONLY_COMPOSER_AND_SEND_FOUND"
        }
        finish(result)
    }

    /** No verified semantic message-list container exists, so evidence is unavailable. */
    private fun scanPayload(): PayloadEvidence =
        PayloadEvidence.UNAVAILABLE_UNVERIFIED_CONTAINER

    private fun finish(result: String) {
        if (!isRunning) return
        stage = Stage.FINISHED
        poll?.let(handler::removeCallbacks)
        poll = null
        recycleQueue()
        composerMatch?.node?.recycle()
        composerMatch = null
        sendMatch?.node?.recycle()
        sendMatch = null
        val scanDurationMs = if (scanStartedAt == 0L) 0L
            else SystemClock.uptimeMillis() - scanStartedAt
        DiagnosticLogger.i(
            TAG,
            "ChatGPT read-only discovery finished result=$result; visitedNodes=$discoveredNodes; " +
                "prunedNodes=$prunedNodes; maxDepthReached=$maxDepthReached; " +
                "scanDurationMs=$scanDurationMs; traversalIncomplete=$traversalIncomplete"
        )
        onFinished(result)
    }

    private fun recycleQueue() {
        while (queue.isNotEmpty()) {
            try {
                queue.removeFirst().node.recycle()
            } catch (_: Exception) {
                // Continue releasing the remaining owned nodes.
            }
        }
    }

    fun cancel() {
        if (isRunning) finish("FAILED_CANCELLED")
    }

    fun shutdown() {
        cancel()
    }
}
