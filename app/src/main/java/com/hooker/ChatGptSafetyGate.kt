package com.hooker

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Read-only ChatGPT preflight.
 *
 * Phase 1 discovers the composer and a geometrically plausible message-history
 * container. It traverses lower-screen branches first and prunes a positively
 * identified history subtree rather than walking its potentially unbounded
 * descendants.
 *
 * Phase 2 scans for fixed context-limit indicators everywhere except the
 * positively identified history subtree. The candidate node itself is still
 * inspected. If the candidate is ambiguous, Phase 2 scans the entire tree.
 *
 * This class never focuses, edits, clicks, gestures, or submits controls.
 */
internal object ChatGptSafetyGate {
    private const val MAX_NODES_PER_PHASE = 15_000
    private const val MAX_DEPTH = 50
    private const val MIN_COMPOSER_TOP_FRACTION = 0.60f
    private const val MIN_HORIZONTAL_OVERLAP_FRACTION = 0.50f
    private const val MIN_MESSAGE_REGION_HEIGHT_FRACTION = 0.20f
    private const val MAX_INDICATOR_GAP_COMPOSER_HEIGHTS = 2

    private val indicators = listOf(
        "Continue in a new chat",
        "Message too long",
        "Context limit"
    )

    enum class Status {
        PASS,
        FAILED_CONTEXT_LIMIT,
        FAILED_COMPOSER_NOT_FOUND,
        FAILED_SAFETY_CHECK
    }

    data class Result(
        val status: Status,
        val reason: String,
        val composerBounds: Rect? = null,
        val messageListBounds: Rect? = null,
        val outsideIndicatorCount: Int = 0,
        val diagnostics: List<String> = emptyList()
    )

    private data class Candidate(
        val bounds: Rect,
        val path: List<Int>,
        val className: String,
        val childCount: Int
    )

    private data class Indicator(val phrase: String, val bounds: Rect)

    private class PhaseState {
        var incomplete = false
        var visitedNodes = 0
        var maxDepthReached = 0
        var exhaustedBy = "NONE"

        fun fail(reason: String) {
            incomplete = true
            if (exhaustedBy == "NONE") exhaustedBy = reason
        }
    }

    private data class PhaseOneResult(
        val composers: List<Rect>,
        val editTextBounds: List<Rect>,
        val scrollables: List<Candidate>,
        val state: PhaseState
    )

    fun evaluate(root: AccessibilityNodeInfo?, windowBounds: Rect?): Result {
        if (root == null) return Result(Status.FAILED_SAFETY_CHECK, "ROOT_UNAVAILABLE")
        if (windowBounds == null || windowBounds.isEmpty) {
            return Result(Status.FAILED_SAFETY_CHECK, "ACTIVE_WINDOW_BOUNDS_UNAVAILABLE")
        }

        val window = Rect(windowBounds)
        val diagnostics = mutableListOf<String>()
        val scanStartedAt = SystemClock.uptimeMillis()

        try {
            diagnostics += "activeWindowBounds=${window.flattenToString()}"
            val phaseOne = discoverComposerAndHistory(root, window, diagnostics)

            if (phaseOne.state.incomplete) {
                appendPhaseDiagnostics("phase1", phaseOne.state, diagnostics)
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "PHASE1_TRAVERSAL_INCOMPLETE",
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }

            val composer = phaseOne.composers.singleOrNull()
            val plausibleHistory = if (composer == null) {
                emptyList()
            } else {
                phaseOne.scrollables.filter { isPlausibleMessageRegion(it.bounds, composer, window, it.childCount) }
            }

            diagnostics += "phase1ComposerCount=${phaseOne.composers.size}"
            diagnostics += "phase1ScrollableCount=${phaseOne.scrollables.size}"
            diagnostics += "plausibleMessageHistoryCount=${plausibleHistory.size}"
            phaseOne.scrollables.forEachIndexed { index, candidate ->
                val overlap = composer?.let { horizontalOverlap(candidate.bounds, it) } ?: 0
                val overlapFraction = overlap.toFloat() /
                    (composer?.width()?.coerceAtLeast(1) ?: 1).toFloat()
                val plausible = composer != null &&
                    isPlausibleMessageRegion(candidate.bounds, composer, window, candidate.childCount)
                diagnostics += "scrollable[$index] bounds=${candidate.bounds.flattenToString()}" +
                    ";class=${candidate.className};childCount=${candidate.childCount}" +
                    ";horizontalOverlapFraction=${"%.2f".format(Locale.ROOT, overlapFraction)}" +
                    ";decision=${if (plausible) "MESSAGE_HISTORY_CANDIDATE" else "REJECT"}" +
                    ";reason=${if (plausible) "VISIBLE_SCROLLABLE_WITH_CHILDREN_AND_COMPOSER_GEOMETRY" else "STRUCTURE_OR_GEOMETRY_NOT_MATCHED"}"
            }

            val uniqueHistory = plausibleHistory.singleOrNull()
            if (uniqueHistory != null) {
                diagnostics += "messageHistoryCandidate=bounds:${uniqueHistory.bounds.flattenToString()};path=${formatPath(uniqueHistory.path)};class=${uniqueHistory.className};childCount=${uniqueHistory.childCount}"
            } else {
                diagnostics += "messageHistoryCandidate=NONE_OR_AMBIGUOUS"
            }

            // Always complete the context scan before composer/container acceptance.
            // An ambiguous candidate causes a full scan with no subtree skipped.
            val phaseTwo = scanContextIndicators(root, window, uniqueHistory, diagnostics)
            appendPhaseDiagnostics("phase1", phaseOne.state, diagnostics)
            appendPhaseDiagnostics("phase2", phaseTwo.state, diagnostics)

            if (phaseTwo.state.incomplete) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "PHASE2_TRAVERSAL_INCOMPLETE",
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }

            val contextAnchor = phaseOne.editTextBounds.maxByOrNull { it.bottom }
            val maxContextGap = (contextAnchor?.height() ?: (window.height() / 20))
                .coerceAtLeast(1) * MAX_INDICATOR_GAP_COMPOSER_HEIGHTS
            val activeIndicators = phaseTwo.indicators.filter { indicator ->
                val lowerWindowOverlay = contextAnchor == null &&
                    indicator.bounds.centerY() >=
                    window.top + (window.height() * MIN_COMPOSER_TOP_FRACTION).toInt()
                val adjacentAboveAnchor = contextAnchor != null &&
                    indicator.bounds.bottom <= contextAnchor.top &&
                    contextAnchor.top - indicator.bounds.bottom <= maxContextGap
                lowerWindowOverlay || adjacentAboveAnchor
            }

            if (activeIndicators.isNotEmpty()) {
                diagnostics += "activeContextIndicatorCount=${activeIndicators.size};classification=BEFORE_COMPOSER_VALIDATION"
                return Result(
                    Status.FAILED_CONTEXT_LIMIT,
                    "CONTEXT_INDICATOR_IN_COMPOSER_REGION_OR_ACTIVE_WINDOW_OVERLAY",
                    contextAnchor,
                    outsideIndicatorCount = activeIndicators.size,
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }

            if (phaseOne.composers.isEmpty()) {
                return Result(
                    Status.FAILED_COMPOSER_NOT_FOUND,
                    "NO_QUALIFYING_COMPOSER_AFTER_COMPLETE_SCAN",
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }
            if (phaseOne.composers.size != 1) {
                diagnostics += "composerCandidateCount=${phaseOne.composers.size};decision=AMBIGUOUS"
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "AMBIGUOUS_COMPOSER",
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }
            if (plausibleHistory.isEmpty()) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "MESSAGE_CONTAINER_NOT_FOUND",
                    Rect(composer!!),
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }
            if (plausibleHistory.size != 1) {
                diagnostics += "plausibleMessageHistoryCandidateCount=${plausibleHistory.size};decision=AMBIGUOUS"
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "AMBIGUOUS_MESSAGE_CONTAINER",
                    Rect(composer!!),
                    diagnostics = diagnostics + totalDuration(scanStartedAt)
                )
            }

            return Result(
                Status.PASS,
                "UNIQUE_COMPOSER_AND_MESSAGE_HISTORY_WITH_COMPLETE_CONTEXT_SCAN",
                Rect(composer!!),
                Rect(uniqueHistory!!.bounds),
                diagnostics = diagnostics + totalDuration(scanStartedAt)
            )
        } catch (error: Exception) {
            diagnostics += "scanException=${error.javaClass.simpleName}"
            return Result(
                Status.FAILED_SAFETY_CHECK,
                "ACCESSIBILITY_SCAN_EXCEPTION",
                diagnostics = diagnostics + totalDuration(scanStartedAt)
            )
        }
    }

    private fun discoverComposerAndHistory(
        root: AccessibilityNodeInfo,
        window: Rect,
        diagnostics: MutableList<String>
    ): PhaseOneResult {
        val composers = mutableListOf<Rect>()
        val editTextBounds = mutableListOf<Rect>()
        val scrollables = mutableListOf<Candidate>()
        val state = PhaseState()
        val budget = intArrayOf(MAX_NODES_PER_PHASE - 1)

        visitDiscovery(
            root, 0, emptyList(), window, composers, editTextBounds,
            scrollables, diagnostics, budget, state
        )
        return PhaseOneResult(composers, editTextBounds, scrollables, state)
    }

    private fun visitDiscovery(
        node: AccessibilityNodeInfo,
        depth: Int,
        path: List<Int>,
        window: Rect,
        composers: MutableList<Rect>,
        editTextBounds: MutableList<Rect>,
        scrollables: MutableList<Candidate>,
        diagnostics: MutableList<String>,
        budget: IntArray,
        state: PhaseState
    ) {
        if (depth > MAX_DEPTH) {
            state.fail("DEPTH")
            return
        }
        state.visitedNodes++
        state.maxDepthReached = maxOf(state.maxDepthReached, depth)

        try {
        val className = node.className?.toString().orEmpty()
        val bounds = Rect().also(node::getBoundsInScreen)
        val visible = node.isVisibleToUser && !bounds.isEmpty && Rect.intersects(window, bounds)
        val fullyInsideWindow = !bounds.isEmpty &&
            bounds.left >= window.left && bounds.top >= window.top &&
            bounds.right <= window.right && bounds.bottom <= window.bottom

        if (visible && className == "android.widget.EditText") {
            editTextBounds += Rect(bounds)
            val enabled = node.isEnabled
            val editable = node.isEditable
            val clickable = node.isClickable
            val belowThreshold = bounds.top.toFloat() >
                window.top.toFloat() + window.height().toFloat() * MIN_COMPOSER_TOP_FRACTION
            val accepted = fullyInsideWindow && enabled && editable && clickable && belowThreshold
            val rejectionReasons = buildList {
                if (!fullyInsideWindow) add("NOT_FULLY_CONTAINED_IN_ACTIVE_WINDOW")
                if (!enabled) add("DISABLED")
                if (!editable) add("NOT_EDITABLE")
                if (!clickable) add("NOT_CLICKABLE")
                if (!belowThreshold) add("NOT_BELOW_60_PERCENT_WINDOW_THRESHOLD")
            }
            diagnostics += "editText bounds=${bounds.flattenToString()};visible=$visible;enabled=$enabled;editable=$editable;clickable=$clickable;fullyInsideWindow=$fullyInsideWindow;decision=${if (accepted) "ACCEPT" else "REJECT"};rejectionReasons=${if (rejectionReasons.isEmpty()) "NONE" else rejectionReasons.joinToString(",")}"
            if (accepted) composers += Rect(bounds)
        }

        val isScrollable = visible && node.isScrollable
        val childCount = node.childCount
        if (isScrollable) scrollables += Candidate(Rect(bounds), path, className, childCount)

        // Prune only after positive identification using a unique composer and
        // the established scrollable geometry. The candidate node itself was read.
        if (isScrollable && composers.size == 1 &&
            isPlausibleMessageRegion(bounds, composers.single(), window, childCount)) {
            diagnostics += "skipped_subtree=scrollable_message_history;phase=1;path=${formatPath(path)};bounds=${bounds.flattenToString()};reason=unique_composer_geometry_and_scrollable_structure"
            return
        }

        visitChildrenLowerFirst(node, depth, path, window, diagnostics, budget, state) {
                child, childDepth, childPath ->
            visitDiscovery(
                child, childDepth, childPath, window, composers, editTextBounds,
                scrollables, diagnostics, budget, state
            )
        }
        } catch (_: Exception) {
            state.fail("NODE_ACCESS_EXCEPTION")
            diagnostics += "nodeAccessExceptionAtPath=${formatPath(path)}"
        }
    }

    private data class ChildRef(
        val node: AccessibilityNodeInfo,
        val bounds: Rect,
        val index: Int
    )

    private inline fun visitChildrenLowerFirst(
        node: AccessibilityNodeInfo,
        depth: Int,
        path: List<Int>,
        window: Rect,
        diagnostics: MutableList<String>,
        budget: IntArray,
        state: PhaseState,
        visit: (AccessibilityNodeInfo, Int, List<Int>) -> Unit
    ) {
        val children = mutableListOf<ChildRef>()
        try {
            val childCount = node.childCount
            for (index in 0 until childCount) {
                if (budget[0] <= 0) {
                    state.fail("NODES")
                    break
                }
                // Consume before Binder acquisition, including null/throwing results.
                budget[0]--
                val child = try {
                    node.getChild(index)
                } catch (_: Exception) {
                    state.fail("CHILD_EXCEPTION")
                    null
                }
                if (child == null) {
                    state.fail("CHILD_UNAVAILABLE")
                    continue
                }
                val childBounds = Rect()
                // Register ownership before reading bounds so finally recycles even
                // if getBoundsInScreen() throws.
                children += ChildRef(child, childBounds, index)
                child.getBoundsInScreen(childBounds)
            }

            val lowerRegionTop = window.top +
                (window.height() * MIN_COMPOSER_TOP_FRACTION).toInt()
            val ordered = children.sortedWith(
                compareBy<ChildRef> {
                    when {
                        it.bounds.isEmpty -> 2
                        it.bounds.centerY() >= lowerRegionTop -> 0
                        else -> 1
                    }
                }.thenByDescending { it.bounds.centerY() }
            )
            for (child in ordered) {
                visit(child.node, depth + 1, path + child.index)
            }
        } catch (_: Exception) {
            state.fail("TREE_ACCESS_EXCEPTION")
            diagnostics += "treeAccessExceptionAtPath=${formatPath(path)}"
        } finally {
            children.forEach {
                try { it.node.recycle() } catch (_: Exception) { }
            }
        }
    }

    private data class PhaseTwoResult(
        val indicators: List<Indicator>,
        val state: PhaseState
    )

    private fun scanContextIndicators(
        root: AccessibilityNodeInfo,
        window: Rect,
        historyToSkip: Candidate?,
        diagnostics: MutableList<String>
    ): PhaseTwoResult {
        val found = mutableListOf<Indicator>()
        val state = PhaseState()
        val budget = intArrayOf(MAX_NODES_PER_PHASE - 1)
        visitIndicators(
            root, 0, emptyList(), window, historyToSkip,
            found, diagnostics, budget, state
        )
        return PhaseTwoResult(found, state)
    }

    private fun visitIndicators(
        node: AccessibilityNodeInfo,
        depth: Int,
        path: List<Int>,
        window: Rect,
        historyToSkip: Candidate?,
        found: MutableList<Indicator>,
        diagnostics: MutableList<String>,
        budget: IntArray,
        state: PhaseState
    ) {
        if (depth > MAX_DEPTH) {
            state.fail("DEPTH")
            return
        }
        state.visitedNodes++
        state.maxDepthReached = maxOf(state.maxDepthReached, depth)

        try {
        val bounds = Rect().also(node::getBoundsInScreen)
        val visible = node.isVisibleToUser && !bounds.isEmpty && Rect.intersects(window, bounds)
        if (visible) {
            // Read text transiently only for fixed-phrase matching. Never retain
            // arbitrary UI text in diagnostics or logs.
            val text = node.text?.toString()
            if (!text.isNullOrBlank()) {
                val normalized = text.lowercase(Locale.ROOT)
                indicators.forEach { phrase ->
                    if (normalized.contains(phrase.lowercase(Locale.ROOT))) {
                        found += Indicator(phrase, Rect(bounds))
                        diagnostics += "contextIndicatorCandidate=$phrase;bounds=${bounds.flattenToString()};path=${formatPath(path)}"
                    }
                }
            }
        }

        if (historyToSkip != null && path == historyToSkip.path) {
            val sameCandidate = node.isScrollable &&
                bounds == historyToSkip.bounds &&
                node.className?.toString() == historyToSkip.className
            if (!sameCandidate) {
                state.fail("SKIP_TARGET_CHANGED")
                diagnostics += "historySkipValidation=FAILED;path=${formatPath(path)};decision=DO_NOT_SKIP"
            } else {
                diagnostics += "skipped_subtree=scrollable_message_history;phase=2;path=${formatPath(path)};bounds=${bounds.flattenToString()};reason=validated_unique_history_candidate;candidateNodeTextInspected=true"
                return
            }
        }

        visitChildrenLowerFirst(node, depth, path, window, diagnostics, budget, state) {
                child, childDepth, childPath ->
            visitIndicators(
                child, childDepth, childPath, window, historyToSkip,
                found, diagnostics, budget, state
            )
        }
        } catch (_: Exception) {
            state.fail("NODE_ACCESS_EXCEPTION")
            diagnostics += "indicatorNodeAccessExceptionAtPath=${formatPath(path)}"
        }
    }

    private fun isPlausibleMessageRegion(candidate: Rect, composer: Rect, window: Rect, childCount: Int): Boolean {
        val overlap = horizontalOverlap(candidate, composer)
        val overlapFraction = overlap.toFloat() / composer.width().coerceAtLeast(1).toFloat()
        val clippedTop = maxOf(candidate.top, window.top)
        val clippedBottom = minOf(candidate.bottom, composer.top, window.bottom)
        val regionAboveComposer = (clippedBottom - clippedTop).coerceAtLeast(0)
        val minRegionHeight = (window.height() * MIN_MESSAGE_REGION_HEIGHT_FRACTION).toInt()
        return childCount > 0 &&
            candidate.width() > 0 &&
            candidate.top < composer.top &&
            regionAboveComposer >= minRegionHeight &&
            overlapFraction >= MIN_HORIZONTAL_OVERLAP_FRACTION
    }

    private fun horizontalOverlap(first: Rect, second: Rect): Int =
        (minOf(first.right, second.right) - maxOf(first.left, second.left)).coerceAtLeast(0)

    private fun formatPath(path: List<Int>): String =
        if (path.isEmpty()) "root" else path.joinToString("/")

    private fun appendPhaseDiagnostics(
        phase: String,
        state: PhaseState,
        diagnostics: MutableList<String>
    ) {
        diagnostics += "$phase;traversalComplete=${!state.incomplete}" +
            ";visitedNodes=${state.visitedNodes}" +
            ";maxDepthReached=${state.maxDepthReached}" +
            ";exhaustedBy=${state.exhaustedBy}"
    }

    private fun totalDuration(startedAt: Long): String =
        "scanDurationMs=${SystemClock.uptimeMillis() - startedAt}"
}
