package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Explicit, user-armed extraction diagnostic for DeepSeek.
 *
 * It inspects raw node.text only inside the last three direct children of the unique
 * chat_message_list container. It never reads text, hints, or content descriptions from
 * the rest of the screen. Captured content can include private conversation text.
 */
internal object LastMessageDumper {
    private const val DEFAULT_TARGET_PACKAGE = "com.deepseek.chat"
    private const val MESSAGE_LIST_ID = "chat_message_list"
    private const val MAX_SEARCH_NODES = 5_000
    private const val MAX_SEARCH_DEPTH = 40
    private const val MAX_TEXT_NODES_PER_MESSAGE = 500
    private const val MAX_CHARS_PER_MESSAGE = 8_000
    private const val MAX_TOTAL_CHARS = 20_000
    private const val MESSAGE_COUNT = 3

    fun dump(
        packageName: String,
        root: AccessibilityNodeInfo?,
        expectedPackage: String = DEFAULT_TARGET_PACKAGE,
        messageListId: String = MESSAGE_LIST_ID
    ): String? {
        if (packageName != expectedPackage || root == null ||
            root.packageName?.toString() != expectedPackage
        ) return null

        val containers = mutableListOf<AccessibilityNodeInfo>()
        val searchBudget = intArrayOf(MAX_SEARCH_NODES)
        collectMessageLists(root, containers, 0, searchBudget, expectedPackage, messageListId)

        if (containers.size != 1) {
            containers.forEach { it.recycle() }
            return null
        }

        val container = containers.single()
        try {
            if (!container.isVisibleToUser || container.childCount == 0) return null

            val firstIndex = (container.childCount - MESSAGE_COUNT).coerceAtLeast(0)
            var totalChars = 0
            return buildString {
                appendLine("HOOKER_LAST_MESSAGES_BEGIN")
                appendLine("package=$packageName")
                appendLine("containerId=$messageListId")
                appendLine("selectedDirectChildren=${container.childCount - firstIndex}")
                appendLine("privacy=raw node.text only inside selected message subtrees; all other screen text was not read")

                for (index in firstIndex until container.childCount) {
                    if (totalChars >= MAX_TOTAL_CHARS) {
                        appendLine("[TRUNCATED: total character limit reached]")
                        break
                    }
                    val child = container.getChild(index) ?: continue
                    try {
                        val texts = linkedSetOf<String>()
                        val budget = intArrayOf(MAX_TEXT_NODES_PER_MESSAGE)
                        collectTextWithinMessage(child, texts, 0, budget)

                        appendLine("MESSAGE_CHILD index=$index class=${child.className ?: "null"} viewId=${child.viewIdResourceName ?: "null"}")
                        if (texts.isEmpty()) {
                            appendLine("[NO_NODE_TEXT_EXPOSED]")
                        } else {
                            var messageChars = 0
                            for (value in texts) {
                                if (totalChars >= MAX_TOTAL_CHARS ||
                                    messageChars >= MAX_CHARS_PER_MESSAGE
                                ) break
                                val remainingForMessage = MAX_CHARS_PER_MESSAGE - messageChars
                                val remainingTotal = MAX_TOTAL_CHARS - totalChars
                                val allowed = minOf(value.length, remainingForMessage, remainingTotal)
                                if (allowed > 0) {
                                    appendLine("TEXT_BEGIN")
                                    append(value.take(allowed))
                                    appendLine()
                                    appendLine("TEXT_END")
                                    totalChars += allowed
                                    messageChars += allowed
                                }
                                if (allowed < value.length) {
                                    appendLine("[TEXT_TRUNCATED]")
                                    break
                                }
                            }
                        }
                        appendLine("MESSAGE_CHILD_END")
                    } finally {
                        child.recycle()
                    }
                }

                appendLine("capturedTextChars=$totalChars")
                appendLine("HOOKER_LAST_MESSAGES_END")
            }
        } finally {
            container.recycle()
        }
    }

    private fun collectMessageLists(
        node: AccessibilityNodeInfo,
        matches: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        budget: IntArray,
        expectedPackage: String,
        messageListId: String
    ) {
        if (depth > MAX_SEARCH_DEPTH || budget[0]-- <= 0 || matches.size > 1) return

        val id = node.viewIdResourceName
        if (id == messageListId || id == "$expectedPackage:id/$messageListId") {
            matches += AccessibilityNodeInfo.obtain(node)
            if (matches.size > 1) return
        }

        for (index in 0 until node.childCount) {
            if (budget[0] <= 0 || matches.size > 1) return
            val child = node.getChild(index) ?: continue
            try {
                collectMessageLists(child, matches, depth + 1, budget, expectedPackage, messageListId)
            } finally {
                child.recycle()
            }
        }
    }

    private fun collectTextWithinMessage(
        node: AccessibilityNodeInfo,
        output: MutableSet<String>,
        depth: Int,
        budget: IntArray
    ) {
        if (depth > 40 || budget[0]-- <= 0) return

        val ownText = node.text?.toString()
        if (!ownText.isNullOrBlank()) {
            output += ownText
            return
        }

        for (index in 0 until node.childCount) {
            if (budget[0] <= 0) return
            val child = node.getChild(index) ?: continue
            try {
                collectTextWithinMessage(child, output, depth + 1, budget)
            } finally {
                child.recycle()
            }
        }
    }

    private const val STRUCTURE_MAX_NODES = 3_000
    private const val STRUCTURE_MAX_DEPTH = 60
    private val ACTION_LABELS = setOf("copy", "read aloud", "share", "more", "more options")

    private data class StructureBudget(var remaining: Int = STRUCTURE_MAX_NODES, var complete: Boolean = true)
    private data class StructureMetrics(var textNodeCount: Int = 0, var actionControlCount: Int = 0)

    /** Metadata-only ChatGPT diagnostic. Message contents are never emitted or retained. */
    fun dumpStructure(
        packageName: String,
        root: AccessibilityNodeInfo?,
        expectedPackage: String
    ): String? {
        if (root == null || packageName != expectedPackage ||
            root.packageName?.toString() != expectedPackage
        ) return null

        val budget = StructureBudget()
        val scrollables = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
        findVisibleScrollables(root, "root", 0, budget, scrollables)

        if (scrollables.size != 1) {
            scrollables.forEach { it.first.recycle() }
            return buildString {
                appendLine("HOOKER_LAST_MESSAGE_STRUCTURE_BEGIN")
                appendLine("package=$packageName")
                appendLine("scrollableContainerCount=${scrollables.size}")
                appendLine("containerStatus=" + if (scrollables.isEmpty()) "NOT_FOUND" else "AMBIGUOUS")
                appendLine("traversalComplete=${budget.complete}")
                appendLine("traversalNodes=${STRUCTURE_MAX_NODES - budget.remaining}")
                appendLine("messageContents=NEVER_READ_OR_EMITTED")
                appendLine("HOOKER_LAST_MESSAGE_STRUCTURE_END")
            }
        }

        val (container, containerPath) = scrollables.single()
        val captureBudget = StructureBudget()
        val directChildren = mutableListOf<Pair<Int, AccessibilityNodeInfo?>>()
        try {
            val childCount = container.childCount
            val firstCandidate = (childCount - MESSAGE_COUNT).coerceAtLeast(0)
            val directReports = mutableListOf<String>()
            // Bound acquisition itself: never walk or retain every child in a large Compose tree.
            for (index in firstCandidate until childCount) {
                if (captureBudget.remaining <= 0) {
                    captureBudget.complete = false
                    break
                }
                captureBudget.remaining--
                val child = container.getChild(index)
                directChildren += index to child
                if (child == null) {
                    captureBudget.complete = false
                    directReports += "DIRECT_CHILD index=$index unavailable=true"
                    continue
                }
                val bounds = Rect().also(child::getBoundsInScreen)
                directReports += "DIRECT_CHILD index=$index class=${child.className ?: "null"} path=$containerPath/$index bounds=${bounds.flattenToString()} visible=${child.isVisibleToUser}"
            }

            val candidateReports = mutableListOf<String>()
            val nodeStructureReports = mutableListOf<String>()
            for ((index, candidate) in directChildren) {
                if (candidate == null) continue
                val metrics = inspectStructureSubtree(candidate, "$containerPath/$index", 0, captureBudget, nodeStructureReports)
                var siblingActionControls = 0
                for ((siblingIndex, sibling) in directChildren) {
                    if (siblingIndex == index || sibling == null) continue
                    if (isActionControl(sibling)) siblingActionControls++
                }
                val bounds = Rect().also(candidate::getBoundsInScreen)
                candidateReports +=
                    "CANDIDATE index=$index class=${candidate.className ?: "null"} " +
                    "path=$containerPath/$index bounds=${bounds.flattenToString()} " +
                    "visible=${candidate.isVisibleToUser} textNodeCount=${metrics.textNodeCount} " +
                    "actionControlsDescendants=${metrics.actionControlCount > 0} " +
                    "actionControlCountDescendants=${metrics.actionControlCount} " +
                    "actionControlsSiblingDirectChildren=${siblingActionControls > 0} " +
                    "actionControlCountSiblingDirectChildren=$siblingActionControls " +
                    "candidateRationale=LAST_THREE_DIRECT_CHILDREN_OF_UNIQUE_VISIBLE_SCROLLABLE;TEXT_NODE_COUNT_IS_STRUCTURAL_ONLY " +
                    "classification=UNVERIFIED_CANDIDATE confidence=LOW"
            }

            val complete = budget.complete && captureBudget.complete &&
                directReports.size == minOf(MESSAGE_COUNT, childCount) &&
                candidateReports.size == minOf(MESSAGE_COUNT, childCount)
            return buildString {
                appendLine("HOOKER_LAST_MESSAGE_STRUCTURE_BEGIN")
                appendLine("package=$packageName")
                appendLine("containerStatus=UNIQUE_VISIBLE_SCROLLABLE_CANDIDATE")
                appendLine("candidateClassification=UNVERIFIED_STRUCTURAL_CANDIDATES")
                appendLine("candidateSelectionRule=LAST_THREE_DIRECT_CHILDREN_IN_ACCESSIBILITY_CHILD_ORDER")
                appendLine("candidateConfidence=LOW; direct-child position and text-node presence do not prove message boundaries or sender identity")
                appendLine("actionControlReporting=known action controls counted among candidate descendants and direct sibling roots; no sender inferred")
                appendLine("nodeMetadataReporting=class, resource id, bounds, visibility, enabled/clickable/focus/edit/scroll flags, child count; all text and descriptions redacted")
                appendLine("containerClass=${container.className ?: "null"}")
                appendLine("containerPath=$containerPath")
                appendLine("containerBounds=${Rect().also(container::getBoundsInScreen).flattenToString()}")
                appendLine("containerVisible=${container.isVisibleToUser}")
                appendLine("containerScrollable=${container.isScrollable}")
                appendLine("directChildCount=$childCount")
                appendLine("directChildRange=$firstCandidate..${(childCount - 1).coerceAtLeast(firstCandidate)}")
                appendLine("directChildrenReported=${directReports.size}")
                appendLine("directChildrenReporting=LAST_THREE_ONLY")
                appendLine("candidateCount=${candidateReports.size}")
                appendLine("candidateRange=$firstCandidate..${(childCount - 1).coerceAtLeast(firstCandidate)}")
                appendLine("messageContents=NEVER_READ_OR_EMITTED")
                directReports.forEach(::appendLine)
                candidateReports.forEach(::appendLine)
                nodeStructureReports.forEach(::appendLine)
                appendLine("nodeStructureLines=${nodeStructureReports.size}")
                appendLine("containerSearchNodes=${STRUCTURE_MAX_NODES - budget.remaining}")
                appendLine("candidateTraversalNodes=${STRUCTURE_MAX_NODES - captureBudget.remaining}")
                appendLine("traversalComplete=$complete")
                appendLine("traversalLimit=nodes:$STRUCTURE_MAX_NODES,depth:$STRUCTURE_MAX_DEPTH")
                appendLine("HOOKER_LAST_MESSAGE_STRUCTURE_END")
            }
        } finally {
            directChildren.forEach { it.second?.recycle() }
            container.recycle()
        }
    }

    private fun findVisibleScrollables(
        node: AccessibilityNodeInfo,
        path: String,
        depth: Int,
        budget: StructureBudget,
        matches: MutableList<Pair<AccessibilityNodeInfo, String>>
    ) {
        if (depth > STRUCTURE_MAX_DEPTH || budget.remaining <= 0) {
            budget.complete = false
            return
        }
        budget.remaining--
        if (node.isVisibleToUser && node.isScrollable) {
            matches += AccessibilityNodeInfo.obtain(node) to path
            if (matches.size > 1) {
                budget.complete = false
                return
            }
        }
        for (index in 0 until node.childCount) {
            if (budget.remaining <= 0 || matches.size > 1) {
                budget.complete = false
                return
            }
            val child = node.getChild(index)
            if (child == null) {
                budget.complete = false
                continue
            }
            try {
                findVisibleScrollables(child, "$path/$index", depth + 1, budget, matches)
            } finally {
                child.recycle()
            }
        }
    }

    private fun isActionControl(node: AccessibilityNodeInfo): Boolean {
        if (!node.isClickable) return false
        val nodeText = node.text?.toString()?.trim()?.lowercase()
        val description = node.contentDescription?.toString()?.trim()?.lowercase()
        return (nodeText != null && nodeText in ACTION_LABELS) ||
            (description != null && description in ACTION_LABELS)
    }
    private fun inspectStructureSubtree(
        node: AccessibilityNodeInfo,
        path: String,
        depth: Int,
        budget: StructureBudget,
        reports: MutableList<String>
    ): StructureMetrics {
        val result = StructureMetrics()
        if (depth > STRUCTURE_MAX_DEPTH || budget.remaining <= 0) {
            budget.complete = false
            return result
        }
        budget.remaining--
        val nodeText = node.text
        val description = node.contentDescription
        if (nodeText != null) result.textNodeCount++
        val isKnownAction =
            (nodeText != null && nodeText.toString().trim().lowercase() in ACTION_LABELS) ||
            (description != null && description.toString().trim().lowercase() in ACTION_LABELS)
        if (node.isClickable && isKnownAction) result.actionControlCount++
        val bounds = Rect().also(node::getBoundsInScreen)
        reports += "NODE path=$path class=${node.className ?: "null"} viewId=${node.viewIdResourceName ?: "null"} " +
            "bounds=${bounds.flattenToString()} visible=${node.isVisibleToUser} enabled=${node.isEnabled} " +
            "clickable=${node.isClickable} focusable=${node.isFocusable} focused=${node.isFocused} " +
            "editable=${node.isEditable} scrollable=${node.isScrollable} longClickable=${node.isLongClickable} " +
            "childCount=${node.childCount} hasText=${nodeText != null} hasContentDescription=${description != null}"

        for (index in 0 until node.childCount) {
            if (budget.remaining <= 0) {
                budget.complete = false
                break
            }
            val child = node.getChild(index)
            if (child == null) {
                budget.complete = false
                continue
            }
            try {
                val childMetrics = inspectStructureSubtree(child, "$path/$index", depth + 1, budget, reports)
                result.textNodeCount += childMetrics.textNodeCount
                result.actionControlCount += childMetrics.actionControlCount
            } finally {
                child.recycle()
            }
        }
        return result
    }

}
