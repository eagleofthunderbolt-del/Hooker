package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Read-only structural diagnostics. Raw node.text is never accessed. */
object AccessibilityTreeDumper {
    private val safeLabels = setOf(
        "send", "send message", "send prompt", "send message to chatgpt",
        "send message to deepseek", "submit", "submit prompt", "stop", "stop generating",
        "copy", "copy response", "regenerate", "edit", "share",
        "more", "more options", "attach", "add attachment",
        "voice", "voice mode", "search", "new chat", "back",
        "close", "cancel", "retry", "read aloud"
    )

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
            appendLine("maxDepth=${TraversalBounds.MAX_DEPTH}")
            appendLine("maxNodes=${TraversalBounds.MAX_NODES}")
            appendLine("FILTER: editable, clickable, scrollable, resource-ID, or described nodes; required ancestors retained")
            if (treeText.isNotEmpty()) append(treeText)
            appendLine()
            appendLine("HOOKER_DUMP_END")
            appendLine("characters=${length}")
        }
    }

    private fun visit(node: AccessibilityNodeInfo, depth: Int, index: Int, state: TraversalState): NodeResult {
        if (!state.enter(depth)) return NodeResult("", false)
        val rawDescription = node.contentDescription?.toString()
        val hasDescription = !rawDescription.isNullOrBlank()
        val ownMatch = node.isEditable || node.isClickable || node.isScrollable ||
            !node.viewIdResourceName.isNullOrBlank() || hasDescription
        val childText = StringBuilder()
        var hasIncludedDescendant = false
        val childCount = node.childCount
        for (childIndex in 0 until childCount) {
            if (!state.canVisitAnotherChild()) break
            val child = node.getChild(childIndex) ?: continue
            try {
                val result = visit(child, depth + 1, childIndex, state)
                if (result.included) {
                    hasIncludedDescendant = true
                    childText.append(result.text)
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
            append(indent).append("node depth=").append(depth)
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
        return NodeResult(buildString { append(line); append(childText) }, true)
    }

    private fun safeDescription(value: String?): String {
        if (value == null) return "null"
        return if (value.trim().lowercase() in safeLabels) value.replace("\n", " ").take(80)
        else "[REDACTED]"
    }
}

/** Shared by production traversal and synthetic hierarchy tests. */
internal class TraversalState {
    var visited: Int = 0
        private set
    var emitted: Int = 0
    var truncationReason: String? = null
        private set
    val truncated: Boolean get() = truncationReason != null

    fun enter(depth: Int): Boolean {
        if (TraversalBounds.depthExceeded(depth)) {
            markTruncated("MAX_DEPTH")
            return false
        }
        if (TraversalBounds.nodeLimitReached(visited)) {
            markTruncated("MAX_NODES")
            return false
        }
        visited++
        return true
    }

    fun canVisitAnotherChild(): Boolean {
        if (!TraversalBounds.nodeLimitReached(visited)) return true
        markTruncated("MAX_NODES")
        return false
    }

    private fun markTruncated(reason: String) {
        if (truncationReason == null) truncationReason = reason
    }
}

internal object TraversalBounds {
    const val MAX_DEPTH = 80
    const val MAX_NODES = 3000
    fun depthExceeded(depth: Int): Boolean = depth > MAX_DEPTH
    fun nodeLimitReached(visitedNodes: Int): Boolean = visitedNodes >= MAX_NODES
}
