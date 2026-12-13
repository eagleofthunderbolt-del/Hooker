package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Diagnostic-only, bounded scan for known context-limit UI phrases and an active composer.
 * Node text is inspected only in memory for exact indicator matching; arbitrary text is
 * never retained, logged, or copied into the report.
 */
internal object ContextLimitIndicatorScanner {
    private val indicators = listOf("Context window full", "Continue in a new chat", "Message too long", "Context limit")
    private const val MAX_NODES = 4_000
    private const val MAX_DEPTH = 60

    data class Result(
        val hasIndicator: Boolean,
        val hasFocusedVisibleEditable: Boolean,
        val truncated: Boolean,
        val report: String
    ) {
        /** A missing root, truncated tree, or detected indicator must block injection. */
        val safeToProceed: Boolean
            get() = !truncated && !hasIndicator
    }

    fun scan(root: AccessibilityNodeInfo?, windowBounds: Rect? = null): Result {
        if (root == null) {
            return Result(false, false, true, "CONTEXT_LIMIT_SCAN root=null;incomplete=true")
        }

        val found = linkedSetOf<String>()
        val metadata = mutableListOf<String>()
        val state = booleanArrayOf(false) // focused visible editable node
        val budget = intArrayOf(MAX_NODES)
        val truncatedState = booleanArrayOf(false)
        visit(root, 0, budget, found, metadata, state, truncatedState, windowBounds)
        val truncated = truncatedState[0]

        val report = buildString {
            appendLine("CONTEXT_LIMIT_SCAN_BEGIN")
            appendLine("visitedWithinBudget=" + (MAX_NODES - budget[0]))
            appendLine("truncated=" + truncated)
            appendLine("focusedVisibleEditable=" + state[0])
            if (found.isEmpty()) appendLine("indicators=none")
            else {
                appendLine("indicators=" + found.joinToString(" | "))
                metadata.forEach { appendLine(it) }
            }
            append("CONTEXT_LIMIT_SCAN_END")
        }
        return Result(found.isNotEmpty(), state[0], truncated, report)
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: IntArray,
        found: MutableSet<String>,
        metadata: MutableList<String>,
        state: BooleanArray,
        truncatedState: BooleanArray,
        windowBounds: Rect?
    ) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("context scan interrupted")
        if (depth > MAX_DEPTH) {
            truncatedState[0] = true
            return
        }
        if (budget[0] <= 0) {
            truncatedState[0] = true
            return
        }
        budget[0]--

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val hasBounds = bounds.width() > 0 && bounds.height() > 0
        val insideWindow = windowBounds == null || Rect.intersects(windowBounds, bounds)
        val className = node.className?.toString().orEmpty()
        val editable = node.isEditable || className.endsWith("EditText")

        // This intentionally requires editability, visibility, focus, and non-empty
        // bounds on the same accessibility node. Some Compose hierarchies may expose
        // editable semantics on one node and focus on a wrapper or host node instead.
        // This scanner does not combine properties across ancestors and descendants.
        // A ViewFactoryHolder-style wrapper is one possible hierarchy shape, not proof
        // that ChatGPT intercepts or suppresses focus.
        if (editable && node.isVisibleToUser && node.isFocused && hasBounds && insideWindow) {
            state[0] = true
        }

        // Only visible, on-screen nodes can qualify as a banner. This avoids matching
        // stale/off-screen conversation history that happens to mention the same phrase.
        if (node.isVisibleToUser && hasBounds && insideWindow) {
            val text = node.text?.toString()
            if (!text.isNullOrBlank()) {
                val normalized = text.lowercase(Locale.ROOT)
                for (indicator in indicators) {
                    if (normalized.contains(indicator.lowercase(Locale.ROOT)) && found.add(indicator)) {
                        metadata += "indicatorNode phrase=" + indicator +
                            " class=" + (node.className ?: "null") +
                            " viewId=" + (node.viewIdResourceName ?: "null") +
                            " visible=" + node.isVisibleToUser +
                            " enabled=" + node.isEnabled +
                            " bounds=[" + bounds.left + "," + bounds.top + "," +
                            bounds.right + "," + bounds.bottom + "]"
                    }
                }
            }
        }

        for (index in 0 until node.childCount) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("context scan interrupted")
            if (budget[0] <= 0) {
                truncatedState[0] = true
                return
            }
            val child = try {
                node.getChild(index)
            } catch (_: Exception) {
                truncatedState[0] = true
                return
            }
            if (child == null) {
                truncatedState[0] = true
                return
            }
            try {
                visit(child, depth + 1, budget, found, metadata, state, truncatedState, windowBounds)
            } finally {
                child.recycle()
            }
        }
    }
}
