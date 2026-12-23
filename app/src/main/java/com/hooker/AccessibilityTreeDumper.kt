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
        "voice", "voice mode", "search", "new chat", "back", "ask chatgpt",
        "close", "cancel", "retry", "read aloud"
    )

    fun dump(packageName: String, root: AccessibilityNodeInfo?): String {
        val diagnosticRoot = root?.let { AndroidDiagnosticNode(AccessibilityNodeInfo.obtain(it), ownsNode = true) }
        return dumpNodes(packageName, diagnosticRoot)
    }

    /** The same traversal and serializer used by Android production capture; fake nodes exercise it in unit tests. */
    internal fun dumpNodes(packageName: String, root: DiagnosticNode?): String {
        if (root == null) {
            return "HOOKER_DUMP_BEGIN\npackage=$packageName\nroot=null\nHOOKER_DUMP_END"
        }
        val state = TraversalState()
        val treeText = try {
            visit(root, 0, 0, state).text
        } finally {
            root.recycle()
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

    private data class NodeResult(val text: String, val included: Boolean)

    private fun visit(node: DiagnosticNode, depth: Int, index: Int, state: TraversalState): NodeResult {
        if (!state.enter(depth)) return NodeResult("", false)
        val rawDescription = node.contentDescription
        val hasDescription = !rawDescription.isNullOrBlank()
        val ownMatch = node.editable || node.clickable || node.scrollable ||
            !node.viewId.isNullOrBlank() || hasDescription
        val childText = StringBuilder()
        var hasIncludedDescendant = false
        val childCount = node.childCount
        for (childIndex in 0 until childCount) {
            if (!state.canVisitAnotherChild()) break
            val child = node.childAt(childIndex)
            if (child == null) {
                state.markChildUnavailable()
                continue
            }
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
        val description = safeDescription(rawDescription)
        val indent = "  ".repeat(depth.coerceAtMost(20))
        val line = buildString {
            append(indent).append("node depth=").append(depth)
            append(" index=").append(index)
            append(" class=").append(node.className ?: "null")
            append(" viewId=").append(node.viewId ?: "null")
            append(" contentDescription=").append(description)
            append(" editable=").append(node.editable)
            append(" clickable=").append(node.clickable)
            append(" scrollable=").append(node.scrollable)
            append(" visible=").append(node.visible)
            append(" enabled=").append(node.enabled)
            append(" bounds=").append(node.bounds)
            append(" childCount=").append(childCount)
            if (!ownMatch) append(" ancestorOnly=true")
            appendLine()
        }
        state.recordEmitted()
        return NodeResult(buildString { append(line); append(childText) }, true)
    }

    private fun safeDescription(value: String?): String {
        if (value == null) return "null"
        return if (value.trim().lowercase() in safeLabels) value.replace("\n", " ").take(80)
        else "[REDACTED]"
    }
}

internal interface DiagnosticNode {
    val className: String?
    val viewId: String?
    val contentDescription: String?
    val editable: Boolean
    val clickable: Boolean
    val scrollable: Boolean
    val visible: Boolean
    val enabled: Boolean
    val bounds: String
    val childCount: Int
    fun childAt(index: Int): DiagnosticNode?
    fun recycle()
}

private class AndroidDiagnosticNode(
    private val node: AccessibilityNodeInfo,
    private val ownsNode: Boolean
) : DiagnosticNode {
    override val className: String? get() = node.className?.toString()
    override val viewId: String? get() = node.viewIdResourceName
    override val contentDescription: String? get() = node.contentDescription?.toString()
    override val editable: Boolean get() = node.isEditable
    override val clickable: Boolean get() = node.isClickable
    override val scrollable: Boolean get() = node.isScrollable
    override val visible: Boolean get() = node.isVisibleToUser
    override val enabled: Boolean get() = node.isEnabled
    override val bounds: String
        get() {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            return "[${rect.left},${rect.top},${rect.right},${rect.bottom}]"
        }
    override val childCount: Int get() = node.childCount
    override fun childAt(index: Int): DiagnosticNode? =
        node.getChild(index)?.let { AndroidDiagnosticNode(it, ownsNode = true) }
    override fun recycle() {
        if (ownsNode) node.recycle()
    }
}

internal class TraversalState {
    var visited: Int = 0
        private set
    var emitted: Int = 0
        private set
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

    fun recordEmitted() { emitted++ }

    fun markChildUnavailable() { markTruncated("CHILD_UNAVAILABLE") }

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
