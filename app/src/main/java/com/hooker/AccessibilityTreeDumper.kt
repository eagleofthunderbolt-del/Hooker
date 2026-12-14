package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Read-only structural diagnostics. Raw node.text is never accessed. */
object AccessibilityTreeDumper {
    private const val MAX_NODES = 3000
    private const val MAX_DEPTH = 40

    private val safeLabels = setOf(
        "send", "send message", "send prompt", "send message to chatgpt",
        "send message to deepseek", "submit", "submit prompt", "stop", "stop generating",
        "copy", "copy response", "regenerate", "edit", "share",
        "more", "more options", "attach", "add attachment",
        "voice", "voice mode", "search", "new chat", "back",
        "close", "cancel", "retry", "read aloud"
    )

    fun dump(packageName: String, root: AccessibilityNodeInfo?): String =
        dumpResult(packageName, root).text

    internal fun dumpResult(packageName: String, root: AccessibilityNodeInfo?): TreeDumpResult {
        if (root == null) {
            val summary = TreeTraversalSummary(TraversalStatus.FAILED, 0, 0, emptySet(), "RootUnavailable")
            return TreeDumpResult(
                "HOOKER_DUMP_BEGIN\npackage=$packageName\ntraversalStatus=FAILED\ntraversalFailure=RootUnavailable\nHOOKER_DUMP_END",
                summary
            )
        }

        val snapshot = AccessibilityNodeInfo.obtain(root)
        val traversal: TreeTraversalOutput
        try {
            traversal = TreeTraversal.walk(
                root = snapshot,
                maxNodes = MAX_NODES,
                maxDepth = MAX_DEPTH,
                childCount = { it.childCount },
                childAt = { node, index -> node.getChild(index) },
                matches = { node ->
                    val description = node.contentDescription?.toString()
                    node.isEditable || node.isClickable || node.isScrollable ||
                        !node.viewIdResourceName.isNullOrBlank() || !description.isNullOrBlank()
                },
                render = { node, depth, index, ancestorOnly ->
                    val rawDescription = node.contentDescription?.toString()
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    renderNodeDiagnostic(
                        depth = depth,
                        index = index,
                        className = node.className?.toString(),
                        viewId = node.viewIdResourceName,
                        rawDescription = rawDescription,
                        editable = node.isEditable,
                        clickable = node.isClickable,
                        scrollable = node.isScrollable,
                        visible = node.isVisibleToUser,
                        enabled = node.isEnabled,
                        boundsLeft = bounds.left,
                        boundsTop = bounds.top,
                        boundsRight = bounds.right,
                        boundsBottom = bounds.bottom,
                        childCount = node.childCount,
                        ancestorOnly = ancestorOnly
                    )
                },
                release = { it.recycle() }
            )
        } finally {
            snapshot.recycle()
        }

        val summary = traversal.summary
        val text = buildString {
            appendLine("HOOKER_DUMP_BEGIN")
            appendLine("package=$packageName")
            appendLine("visitedNodes=${summary.visitedNodes}")
            appendLine("emittedNodes=${summary.emittedNodes}")
            appendLine("traversalStatus=${summary.status}")
            appendLine("truncationReasons=${summary.truncationReasons.joinToString(",")}")
            appendLine("traversalFailure=${summary.failure ?: "none"}")
            appendLine("FILTER: editable, clickable, scrollable, resource-ID, or described nodes; required ancestors retained")
            if (traversal.text.isNotEmpty()) append(traversal.text)
            appendLine()
            appendLine("HOOKER_DUMP_END")
            appendLine("characters=${length}")
        }
        return TreeDumpResult(text, summary)
    }

    internal fun renderNodeDiagnostic(
        depth: Int,
        index: Int,
        className: String?,
        viewId: String?,
        rawDescription: String?,
        editable: Boolean,
        clickable: Boolean,
        scrollable: Boolean,
        visible: Boolean,
        enabled: Boolean,
        boundsLeft: Int,
        boundsTop: Int,
        boundsRight: Int,
        boundsBottom: Int,
        childCount: Int,
        ancestorOnly: Boolean
    ): String = buildString {
        append("  ".repeat(depth.coerceAtMost(20)))
        append("node depth=").append(depth)
        append(" index=").append(index)
        append(" class=").append(className ?: "null")
        append(" viewId=").append(viewId ?: "null")
        append(" contentDescription=").append(safeDescription(rawDescription))
        append(" editable=").append(editable)
        append(" clickable=").append(clickable)
        append(" scrollable=").append(scrollable)
        append(" visible=").append(visible)
        append(" enabled=").append(enabled)
        append(" bounds=[").append(boundsLeft).append(",").append(boundsTop)
            .append(",").append(boundsRight).append(",").append(boundsBottom).append("]")
        append(" childCount=").append(childCount)
        if (ancestorOnly) append(" ancestorOnly=true")
        appendLine()
    }

    private fun safeDescription(value: String?): String {
        if (value == null) return "null"
        return if (value.trim().lowercase() in safeLabels) {
            value.replace("\n", " ").take(80)
        } else {
            "[REDACTED]"
        }
    }
}
