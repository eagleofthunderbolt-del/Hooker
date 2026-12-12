package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/** Read-only structural diagnostics. Raw node.text is never accessed; applyFilter=false emits every visited node within the traversal bounds. */
object AccessibilityTreeDumper {
    private const val MAX_NODES = 3000
    private const val MAX_DEPTH = 60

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
        var maxVisitedDepth: Int = 0,
        var truncated: Boolean = false,
        val truncationReasons: MutableSet<String> = linkedSetOf()
    )

    private data class PendingNode(
        val node: AccessibilityNodeInfo,
        val depth: Int,
        val index: Int,
        val parentRecordIndex: Int
    )

    private data class NodeSnapshot(
        val depth: Int,
        val index: Int,
        val className: String,
        val viewId: String?,
        val rawDescription: String?,
        val editable: Boolean,
        val clickable: Boolean,
        val scrollable: Boolean,
        val visible: Boolean,
        val enabled: Boolean,
        val bounds: Rect,
        val childCount: Int,
        val ownMatch: Boolean
    )

    fun dump(
        packageName: String,
        root: AccessibilityNodeInfo?,
        applyFilter: Boolean = true
    ): String {
        if (root == null) {
            return "HOOKER_DUMP_BEGIN\npackage=$packageName\nroot=null\nHOOKER_DUMP_END"
        }

        val rootPackageName = root.packageName?.toString()
        val state = TraversalState()
        val records = mutableListOf<NodeSnapshot>()
        val childrenByRecord = mutableListOf<MutableList<Int>>()
        val queue = ArrayDeque<PendingNode>()
        queue.addLast(PendingNode(AccessibilityNodeInfo.obtain(root), 0, 0, -1))

        try {
            while (queue.isNotEmpty()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("tree dump interrupted")
                if (state.visited >= MAX_NODES) {
                    state.truncated = true
                    state.truncationReasons.add("MAX_NODES")
                    break
                }

                val pending = queue.removeFirst()
                val node = pending.node
                try {
                    state.visited++
                    state.maxVisitedDepth = maxOf(state.maxVisitedDepth, pending.depth)

                    val rawDescription = node.contentDescription?.toString()
                    val hasDescription = !rawDescription.isNullOrBlank()
                    val viewId = node.viewIdResourceName
                    val ownMatch = !applyFilter || node.isEditable || node.isClickable || node.isScrollable ||
                        !viewId.isNullOrBlank() || hasDescription
                    val bounds = Rect().also(node::getBoundsInScreen)
                    val childCount = node.childCount

                    val recordIndex = records.size
                    records.add(
                        NodeSnapshot(
                            depth = pending.depth,
                            index = pending.index,
                            className = node.className?.toString() ?: "null",
                            viewId = viewId,
                            rawDescription = rawDescription,
                            editable = node.isEditable,
                            clickable = node.isClickable,
                            scrollable = node.isScrollable,
                            visible = node.isVisibleToUser,
                            enabled = node.isEnabled,
                            bounds = bounds,
                            childCount = childCount,
                            ownMatch = ownMatch
                        )
                    )
                    childrenByRecord.add(mutableListOf())
                    if (pending.parentRecordIndex >= 0) {
                        childrenByRecord[pending.parentRecordIndex].add(recordIndex)
                    }

                    if (pending.depth >= MAX_DEPTH) {
                        if (childCount > 0) {
                            state.truncated = true
                            state.truncationReasons.add("MAX_DEPTH")
                        }
                        continue
                    }

                    for (childIndex in 0 until childCount) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("tree dump interrupted")
                        // Bound the combined processed + queued count, not just
                        // the processed count, so a wide node cannot flood memory.
                        if (state.visited + queue.size >= MAX_NODES) {
                            state.truncated = true
                            state.truncationReasons.add("MAX_NODES_PENDING_QUEUE")
                            break
                        }
                        val child = node.getChild(childIndex) ?: continue
                        queue.addLast(
                            PendingNode(
                                node = child,
                                depth = pending.depth + 1,
                                index = childIndex,
                                parentRecordIndex = recordIndex
                            )
                        )
                    }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                queue.removeFirst().node.recycle()
            }
        }

        // Parents are recorded before their children. A reverse pass therefore
        // propagates inclusion from matching descendants to their ancestors.
        val included = BooleanArray(records.size)
        for (recordIndex in records.indices.reversed()) {
            included[recordIndex] = records[recordIndex].ownMatch ||
                childrenByRecord[recordIndex].any { included[it] }
        }

        val treeText = StringBuilder()
        fun appendIncludedSubtree(recordIndex: Int) {
            if (!included[recordIndex]) return
            val record = records[recordIndex]
            val description = safeDescription(record.rawDescription)
            val indent = "  ".repeat(record.depth.coerceAtMost(20))
            treeText.append(indent)
            treeText.append("node depth=").append(record.depth)
            treeText.append(" index=").append(record.index)
            treeText.append(" class=").append(record.className)
            treeText.append(" viewId=").append(record.viewId ?: "null")
            treeText.append(" contentDescription=").append(description)
            treeText.append(" contentDescriptionLength=").append(record.rawDescription?.length ?: 0)
            treeText.append(" editable=").append(record.editable)
            treeText.append(" clickable=").append(record.clickable)
            treeText.append(" scrollable=").append(record.scrollable)
            treeText.append(" visible=").append(record.visible)
            treeText.append(" enabled=").append(record.enabled)
            treeText.append(" bounds=[").append(record.bounds.left).append(",")
                .append(record.bounds.top).append(",").append(record.bounds.right).append(",")
                .append(record.bounds.bottom).append("]")
            treeText.append(" childCount=").append(record.childCount)
            if (!record.ownMatch) treeText.append(" ancestorOnly=true")
            treeText.appendLine()
            state.emitted++

            for (childRecordIndex in childrenByRecord[recordIndex]) {
                appendIncludedSubtree(childRecordIndex)
            }
        }

        if (records.isNotEmpty()) appendIncludedSubtree(0)

        return buildString {
            appendLine("HOOKER_DUMP_BEGIN")
            appendLine("package=$packageName")
            appendLine("rootPackage=$rootPackageName")
            appendLine("visitedNodes=${state.visited}")
            appendLine("maxVisitedDepth=${state.maxVisitedDepth}")
            appendLine("truncationReasons=${state.truncationReasons.joinToString(",").ifEmpty { "none" }}")
            appendLine("emittedNodes=${state.emitted}")
            appendLine("truncated=${state.truncated}")
            appendLine(
                if (applyFilter) {
                    "FILTER: editable, clickable, scrollable, resource-ID, or described nodes; required ancestors retained"
                } else {
                    "FILTER: none; all visited nodes emitted (bounded by MAX_NODES=$MAX_NODES, MAX_DEPTH=$MAX_DEPTH)"
                }
            )
            if (treeText.isNotEmpty()) append(treeText)
            appendLine()
            appendLine("HOOKER_DUMP_END")
            appendLine("characters=${length}")
        }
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
