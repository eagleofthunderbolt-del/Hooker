package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Read-only structural diagnostics. Raw node.text is never accessed. */
object AccessibilityTreeDumper {
    private const val MAX_NODES = 3000
    private const val MAX_DEPTH = 80

    private val safeLabels = setOf(
        "send", "send message", "send prompt", "send message to chatgpt",
        "send message to deepseek", "submit", "submit prompt", "stop", "stop generating",
        "copy", "copy response", "regenerate", "edit", "share",
        "more", "more options", "attach", "add attachment",
        "voice", "voice mode", "search", "new chat", "back",
        "close", "cancel", "retry", "read aloud"
    )

    private data class TraversalState(
        var visited: Int = 0,
        var emitted: Int = 0,
        var truncationReason: String? = null
    ) {
        val truncated: Boolean get() = truncationReason != null

        fun markTruncated(reason: String) {
            if (truncationReason == null) truncationReason = reason
        }
    }

    private data class NodeResult(val text: String, val included: Boolean)

    fun dump(packageName: String, root: AccessibilityNodeInfo?): String {
        if (root == null) {
            return "HOOKER_DUMP_BEGIN\npackage=$packageName\nroot=null\nHOOKER_DUMP_END"
        }

        val state = TraversalState()
        val snapshot = AccessibilityNodeInfo.obtain(root)
        val treeText: String
        try {
            treeText = visit(snapshot, 0, 0, state).text
        } finally {
            snapshot.recycle()
        }

        return buildString {
            appendLine("HOOKER_DUMP_BEGIN")
            appendLine("package=$packageName")
            appendLine("visitedNodes=${state.visited}")
            appendLine("emittedNodes=${state.emitted}")
            appendLine("truncated=${state.truncated}")
            appendLine("truncationReason=${state.truncationReason ?: "NONE"}")
            appendLine("maxDepth=$MAX_DEPTH")
            appendLine("maxNodes=$MAX_NODES")
            appendLine("FILTER: editable, clickable, scrollable, resource-ID, or described nodes; required ancestors retained")
            if (treeText.isNotEmpty()) append(treeText)
            appendLine()
            appendLine("HOOKER_DUMP_END")
            appendLine("characters=${length}")
        }
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
        index: Int,
        state: TraversalState
    ): NodeResult {
        if (TraversalBounds.depthExceeded(depth)) {
            state.markTruncated("MAX_DEPTH")
            return NodeResult("", false)
        }
        if (TraversalBounds.nodeLimitReached(state.visited)) {
            state.markTruncated("MAX_NODES")
            return NodeResult("", false)
        }

        state.visited++
        val rawDescription = node.contentDescription?.toString()
        val hasDescription = !rawDescription.isNullOrBlank()
        val ownMatch = node.isEditable || node.isClickable || node.isScrollable ||
            !node.viewIdResourceName.isNullOrBlank() || hasDescription

        val childText = StringBuilder()
        var hasIncludedDescendant = false
        val childCount = node.childCount
        for (childIndex in 0 until childCount) {
            if (TraversalBounds.nodeLimitReached(state.visited)) {
                state.markTruncated("MAX_NODES")
                break
            }
            val child = node.getChild(childIndex) ?: continue
            try {
                val childResult = visit(child, depth + 1, childIndex, state)
                if (childResult.included) {
                    hasIncludedDescendant = true
                    childText.append(childResult.text)
                }
            } finally {
                child.recycle()
            }
        }

        val include = ownMatch || hasIncludedDescendant
        if (!include) return NodeResult("", false)

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val description = safeDescription(rawDescription)
        val indent = "  ".repeat(depth.coerceAtMost(20))
        val line = buildString {
            append(indent)
            append("node depth=").append(depth)
            append(" index=").append(index)
            append(" class=").append(node.className ?: "null")
            append(" viewId=").append(node.viewIdResourceName ?: "null")
            append(" contentDescription=").append(description)
            append(" contentDescriptionLength=").append(rawDescription?.length ?: 0)
            append(" editable=").append(node.isEditable)
            append(" clickable=").append(node.isClickable)
            append(" scrollable=").append(node.isScrollable)
            append(" visible=").append(node.isVisibleToUser)
            append(" enabled=").append(node.isEnabled)
            append(" bounds=[").append(bounds.left).append(",").append(bounds.top)
                .append(",").append(bounds.right).append(",").append(bounds.bottom).append("]")
            append(" childCount=").append(childCount)
            if (!ownMatch) append(" ancestorOnly=true")
            appendLine()
        }

        state.emitted++
        return NodeResult(buildString {
            append(line)
            append(childText)
        }, true)
    }

    private fun safeDescription(value: String?): String {
        if (value == null) return "null"
        return if (value.trim().lowercase() in safeLabels) {
            value.replace("\\n", " ").take(80)
        } else {
            "[REDACTED]"
        }
    }
}

/** Pure traversal limits are separated so their boundary behavior is unit-testable. */
internal object TraversalBounds {
    const val MAX_DEPTH = 80
    const val MAX_NODES = 3000

    fun depthExceeded(depth: Int): Boolean = depth > MAX_DEPTH
    fun nodeLimitReached(visitedNodes: Int): Boolean = visitedNodes >= MAX_NODES
}
