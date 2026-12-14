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
                    buildString {
                        append("  ".repeat(depth.coerceAtMost(20)))
                        append("node depth=").append(depth)
                        append(" index=").append(index)
                        append(" class=").append(node.className ?: "null")
                        append(" viewId=").append(node.viewIdResourceName ?: "null")
                        append(" contentDescription=").append(safeDescription(rawDescription))
                        // Retained pending explicit Owner disposition on this privacy-output field.
                        append(" contentDescriptionLength=").append(rawDescription?.length ?: 0)
                        append(" editable=").append(node.isEditable)
                        append(" clickable=").append(node.isClickable)
                        append(" scrollable=").append(node.isScrollable)
                        append(" visible=").append(node.isVisibleToUser)
                        append(" enabled=").append(node.isEnabled)
                        append(" bounds=[").append(bounds.left).append(",").append(bounds.top)
                            .append(",").append(bounds.right).append(",").append(bounds.bottom).append("]")
                        append(" childCount=").append(node.childCount)
                        if (ancestorOnly) append(" ancestorOnly=true")
                        appendLine()
                    }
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

    private fun safeDescription(value: String?): String {
        if (value == null) return "null"
        return if (value.trim().lowercase() in safeLabels) {
            value.replace("\n", " ").take(80)
        } else {
            "[REDACTED]"
        }
    }
}
