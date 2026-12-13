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
    private const val STRUCTURE_MAX_SCROLLABLES = 12

    private data class StructureBudget(
        var remaining: Int = STRUCTURE_MAX_NODES,
        var complete: Boolean = true,
        var incompleteReason: String = "NONE"
    ) {
        fun exhaust(reason: String) {
            complete = false
            if (incompleteReason == "NONE") incompleteReason = reason
        }
    }

    private data class ScrollableCandidate(
        val node: AccessibilityNodeInfo,
        val path: String
    )

    private data class StructureMetrics(
        var textNodeCount: Int = 0,
        var actionableControlCount: Int = 0,
        var visitedNodes: Int = 0
    )

    private data class InteractionCandidateSummary(
        val editableCount: Int,
        val lowerActionCount: Int,
        val reportLines: List<String>,
        val complete: Boolean,
        val incompleteReason: String
    )

    /**
     * Reports all visible scrollable candidates, not an assumed unique message list.
     * Nested candidates are retained with their hierarchy relationship. Only the last
     * three direct children of each candidate are expanded.
     *
     * Text is checked only as a null/non-null structural property. No text or content
     * description is converted, copied, compared, retained, or emitted.
     */
    fun dumpStructure(
        packageName: String,
        root: AccessibilityNodeInfo?,
        expectedPackage: String,
        windowActive: Boolean? = null,
        windowFocused: Boolean? = null
    ): String? {
        if (root == null || packageName != expectedPackage ||
            root.packageName?.toString() != expectedPackage
        ) return null

        val rootBounds = Rect().also(root::getBoundsInScreen)
        val searchBudget = StructureBudget()
        val scrollables = mutableListOf<ScrollableCandidate>()
        collectVisibleScrollables(root, "root", 0, searchBudget, scrollables)

        val captureBudget = StructureBudget()
        val candidateReports = mutableListOf<String>()
        val nodeReports = mutableListOf<String>()
        val candidatePaths = scrollables.map { it.path }
        val interactionCandidates = collectInteractionCandidates(root, rootBounds)

        try {
            for ((candidateNumber, candidate) in scrollables.withIndex()) {
                val container = candidate.node
                val containerBounds = Rect().also(container::getBoundsInScreen)
                val childCount = container.childCount
                val firstIndex = lastThreeDirectChildStartIndex(childCount)
                val directChildren = mutableListOf<Pair<Int, AccessibilityNodeInfo?>>()
                val directReports = mutableListOf<String>()

                try {
                    for (index in firstIndex until childCount) {
                        if (captureBudget.remaining <= 0) {
                            captureBudget.exhaust("NODE_BUDGET")
                            break
                        }
                        captureBudget.remaining--
                        val child = try { container.getChild(index) } catch (_: Exception) { null }
                        directChildren += index to child
                        if (child == null) {
                            captureBudget.exhaust("DIRECT_CHILD_UNAVAILABLE")
                            directReports += "DIRECT_CHILD index=$index unavailable=true"
                        } else {
                            val bounds = Rect().also(child::getBoundsInScreen)
                            directReports +=
                                "DIRECT_CHILD index=$index class=${child.className ?: "null"} " +
                                "viewId=${child.viewIdResourceName ?: "null"} path=${candidate.path}/$index " +
                                "bounds=${bounds.flattenToString()} relativeToWindow=${relativeBounds(bounds, rootBounds)} " +
                                "visible=${child.isVisibleToUser} childCount=${child.childCount}"
                        }
                    }

                    var directChildActionControls = 0
                    for ((_, child) in directChildren) {
                        if (child != null && isActionControlCandidate(child)) {
                            directChildActionControls++
                        }
                    }

                    var textNodeCount = 0
                    var actionControlCount = 0
                    for ((index, child) in directChildren) {
                        if (child == null) continue
                        val metrics = inspectStructureSubtree(
                            child, "${candidate.path}/$index", 0, containerBounds,
                            rootBounds, captureBudget, nodeReports
                        )
                        textNodeCount += metrics.textNodeCount
                        actionControlCount += metrics.actionableControlCount
                    }

                    val ancestor = nearestScrollableAncestorPath(candidate.path, candidatePaths)
                    val relation = if (ancestor == null) "TOP_LEVEL_CANDIDATE" else "NESTED_UNDER:$ancestor"
                    val candidateRange = if (childCount == 0) "EMPTY" else "$firstIndex..${childCount - 1}"
                    val bounds = Rect().also(container::getBoundsInScreen)
                    candidateReports +=
                        "SCROLLABLE_CANDIDATE id=$candidateNumber path=${candidate.path} relation=$relation " +
                        "class=${container.className ?: "null"} viewId=${container.viewIdResourceName ?: "null"} " +
                        "bounds=${bounds.flattenToString()} relativeToWindow=${relativeBounds(bounds, rootBounds)} " +
                        "visible=${container.isVisibleToUser} enabled=${container.isEnabled} " +
                        "clickable=${container.isClickable} focusable=${container.isFocusable} " +
                        "childCount=$childCount directChildrenReported=${directReports.size} " +
                        "candidateRange=$candidateRange " +
                        "textNodeCount=$textNodeCount actionableControlCandidates=$actionControlCount " +
                        "actionableDirectChildRootsAmongLastThree=$directChildActionControls " +
                        "classification=UNVERIFIED confidence=LOW"
                    directReports.forEach { candidateReports += it }
                } finally {
                    directChildren.forEach { it.second?.recycle() }
                }
            }

            return buildString {
                appendLine("HOOKER_LAST_MESSAGE_STRUCTURE_BEGIN")
                appendLine("package=$packageName")
                appendLine("windowId=${root.windowId}")
                appendLine("windowBounds=${rootBounds.flattenToString()}")
                appendLine("windowActive=${windowActive?.toString() ?: "NOT_REPORTED"}")
                appendLine("windowFocused=${windowFocused?.toString() ?: "NOT_REPORTED"}")
                appendLine("editableNodeCandidateCount=${interactionCandidates.editableCount}")
                appendLine("lowerActionControlCandidateCount=${interactionCandidates.lowerActionCount}")
                appendLine("interactionCandidateTraversalComplete=${interactionCandidates.complete}")
                appendLine("interactionCandidateTraversalIncompleteReason=${interactionCandidates.incompleteReason}")
                interactionCandidates.reportLines.forEach(::appendLine)
                appendLine("scrollableCandidateCount=${scrollables.size}")
                appendLine("containerStatus=" + when {
                    scrollables.isEmpty() -> "NO_VISIBLE_SCROLLABLE_CANDIDATE"
                    scrollables.size == 1 -> "ONE_CANDIDATE_NOT_VERIFIED"
                    else -> "MULTIPLE_CANDIDATES_REPORTED"
                })
                appendLine("containerSelection=ALL_VISIBLE_SCROLLABLE_CANDIDATES; NO_UNIQUE_CONTAINER_ASSUMED")
                appendLine("candidateSelectionRule=LAST_THREE_DIRECT_CHILDREN_PER_SCROLLABLE_IN_ACCESSIBILITY_CHILD_ORDER")
                appendLine("senderClassification=NOT_PERFORMED")
                appendLine("messageBoundaryClassification=NOT_PERFORMED")
                appendLine("privacy=text is checked only for null/non-null; raw text and content descriptions are never converted or emitted")
                candidateReports.forEach(::appendLine)
                nodeReports.forEach(::appendLine)
                appendLine("candidateReportLines=${candidateReports.size}")
                appendLine("nodeStructureLines=${nodeReports.size}")
                appendLine("containerSearchNodes=${STRUCTURE_MAX_NODES - searchBudget.remaining}")
                appendLine("containerSearchComplete=${searchBudget.complete}")
                appendLine("containerSearchIncompleteReason=${searchBudget.incompleteReason}")
                appendLine("candidateTraversalNodes=${STRUCTURE_MAX_NODES - captureBudget.remaining}")
                appendLine("candidateTraversalComplete=${captureBudget.complete}")
                appendLine("candidateTraversalIncompleteReason=${captureBudget.incompleteReason}")
                appendLine("traversalComplete=${searchBudget.complete && captureBudget.complete}")
                appendLine("traversalLimit=nodes:$STRUCTURE_MAX_NODES,depth:$STRUCTURE_MAX_DEPTH,scrollables:$STRUCTURE_MAX_SCROLLABLES")
                appendLine("HOOKER_LAST_MESSAGE_STRUCTURE_END")
            }
        } finally {
            scrollables.forEach { it.node.recycle() }
        }
    }

    /**
     * Finds composer-like and lower-screen action candidates without reading node text,
     * hints, or content descriptions. Candidate identity is deliberately unverified.
     */
    private fun collectInteractionCandidates(
        root: AccessibilityNodeInfo,
        windowBounds: Rect
    ): InteractionCandidateSummary {
        val budget = StructureBudget()
        val lines = mutableListOf<String>()
        var editableCount = 0
        var lowerActionCount = 0
        fun visit(node: AccessibilityNodeInfo, path: String, depth: Int) {
            if (depth > STRUCTURE_MAX_DEPTH) { budget.exhaust("DEPTH_LIMIT"); return }
            if (budget.remaining <= 0) { budget.exhaust("NODE_BUDGET"); return }
            budget.remaining--
            val bounds = Rect().also(node::getBoundsInScreen)
            if (node.isVisibleToUser && node.isEditable) {
                editableCount++
                if (lines.count { it.startsWith("EDITABLE_NODE_CANDIDATE") } < 20) {
                    lines += "EDITABLE_NODE_CANDIDATE path=$path class=${node.className ?: "null"} " +
                        "viewId=${node.viewIdResourceName ?: "null"} bounds=${bounds.flattenToString()} " +
                        "relativeToWindow=${relativeBounds(bounds, windowBounds)} enabled=${node.isEnabled} " +
                        "focused=${node.isFocused} candidateRole=COMPOSER_UNVERIFIED"
                }
            }
            val lowerRegionTop = windowBounds.top + (windowBounds.height() * 0.60f).toInt()
            val overlapsWindow = bounds.left < windowBounds.right &&
                bounds.right > windowBounds.left && bounds.top < windowBounds.bottom &&
                bounds.bottom > windowBounds.top
            if (isActionControlCandidate(node) && bounds.right > bounds.left &&
                bounds.bottom > bounds.top && overlapsWindow && bounds.top >= lowerRegionTop
            ) {
                lowerActionCount++
                if (lines.count { it.startsWith("LOWER_ACTION_CONTROL_CANDIDATE") } < 20) {
                    lines += "LOWER_ACTION_CONTROL_CANDIDATE path=$path class=${node.className ?: "null"} " +
                        "viewId=${node.viewIdResourceName ?: "null"} bounds=${bounds.flattenToString()} " +
                        "relativeToWindow=${relativeBounds(bounds, windowBounds)} enabled=${node.isEnabled} " +
                        "clickable=${node.isClickable} candidateRole=SEND_OR_OTHER_ACTION_UNVERIFIED"
                }
            }
            for (index in 0 until node.childCount) {
                if (budget.remaining <= 0) { budget.exhaust("NODE_BUDGET"); break }
                val child = try { node.getChild(index) } catch (_: Exception) { null }
                if (child == null) { budget.exhaust("CHILD_UNAVAILABLE"); continue }
                try { visit(child, "$path/$index", depth + 1) } finally { child.recycle() }
            }
        }
        visit(root, "root", 0)
        return InteractionCandidateSummary(
            editableCount, lowerActionCount, lines, budget.complete, budget.incompleteReason
        )
    }

    private fun collectVisibleScrollables(
        node: AccessibilityNodeInfo,
        path: String,
        depth: Int,
        budget: StructureBudget,
        matches: MutableList<ScrollableCandidate>
    ) {
        if (depth > STRUCTURE_MAX_DEPTH) {
            budget.exhaust("DEPTH_LIMIT")
            return
        }
        if (budget.remaining <= 0) {
            budget.exhaust("NODE_BUDGET")
            return
        }
        budget.remaining--

        if (node.isVisibleToUser && node.isScrollable) {
            if (matches.size >= STRUCTURE_MAX_SCROLLABLES) {
                budget.exhaust("SCROLLABLE_CANDIDATE_LIMIT")
                return
            }
            matches += ScrollableCandidate(AccessibilityNodeInfo.obtain(node), path)
        }

        for (index in 0 until node.childCount) {
            if (budget.remaining <= 0) {
                budget.exhaust("NODE_BUDGET")
                return
            }
            val child = try { node.getChild(index) } catch (_: Exception) { null }
            if (child == null) {
                budget.exhaust("CHILD_UNAVAILABLE")
                continue
            }
            try {
                collectVisibleScrollables(child, "$path/$index", depth + 1, budget, matches)
            } finally {
                child.recycle()
            }
        }
    }

    private fun isActionControlCandidate(node: AccessibilityNodeInfo): Boolean =
        node.isVisibleToUser && node.isEnabled && node.isClickable &&
            !node.isEditable && !node.isScrollable

    private fun inspectStructureSubtree(
        node: AccessibilityNodeInfo,
        path: String,
        depth: Int,
        parentBounds: Rect,
        windowBounds: Rect,
        budget: StructureBudget,
        reports: MutableList<String>
    ): StructureMetrics {
        val result = StructureMetrics()
        if (depth > STRUCTURE_MAX_DEPTH) {
            budget.exhaust("DEPTH_LIMIT")
            return result
        }
        if (budget.remaining <= 0) {
            budget.exhaust("NODE_BUDGET")
            return result
        }
        budget.remaining--
        result.visitedNodes++

        val hasText = node.text != null
        if (hasText) result.textNodeCount++
        val actionCandidate = isActionControlCandidate(node)
        if (actionCandidate) result.actionableControlCount++

        val bounds = Rect().also(node::getBoundsInScreen)
        reports +=
            "NODE path=$path class=${node.className ?: "null"} viewId=${node.viewIdResourceName ?: "null"} " +
            "bounds=${bounds.flattenToString()} relativeToScrollableContainer=${relativeBounds(bounds, parentBounds)} " +
            "relativeToWindow=${relativeBounds(bounds, windowBounds)} visible=${node.isVisibleToUser} " +
            "enabled=${node.isEnabled} clickable=${node.isClickable} focusable=${node.isFocusable} " +
            "focused=${node.isFocused} editable=${node.isEditable} scrollable=${node.isScrollable} " +
            "longClickable=${node.isLongClickable} childCount=${node.childCount} hasTextNode=$hasText " +
            "actionableControlCandidate=$actionCandidate"

        for (index in 0 until node.childCount) {
            if (budget.remaining <= 0) {
                budget.exhaust("NODE_BUDGET")
                break
            }
            val child = try { node.getChild(index) } catch (_: Exception) { null }
            if (child == null) {
                budget.exhaust("CHILD_UNAVAILABLE")
                continue
            }
            try {
                val childMetrics = inspectStructureSubtree(
                    child, "$path/$index", depth + 1, parentBounds,
                    windowBounds, budget, reports
                )
                result.textNodeCount += childMetrics.textNodeCount
                result.actionableControlCount += childMetrics.actionableControlCount
                result.visitedNodes += childMetrics.visitedNodes
            } finally {
                child.recycle()
            }
        }
        return result
    }

    private fun relativeBounds(bounds: Rect, origin: Rect): String =
        "[${bounds.left - origin.left},${bounds.top - origin.top}," +
            "${bounds.right - origin.left},${bounds.bottom - origin.top}]"

}
