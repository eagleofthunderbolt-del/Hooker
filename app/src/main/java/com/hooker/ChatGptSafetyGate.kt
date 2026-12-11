package com.hooker

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Read-only ChatGPT preflight. It inspects accessibility metadata only and never
 * focuses, edits, clicks, gestures, or submits controls.
 */
internal object ChatGptSafetyGate {
    private const val MAX_NODES = 15_000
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

    private data class Indicator(val phrase: String, val bounds: Rect)

    private class ScanState {
        var incomplete: Boolean = false
        var visitedNodes: Int = 0
        var maxDepthReached: Int = 0
        var exhaustedBy: String = "NONE"
    }

    /**
     * windowBounds is the active ChatGPT window's screen-coordinate rectangle.
     */
    fun evaluate(root: AccessibilityNodeInfo?, windowBounds: Rect?): Result {
        if (root == null) return Result(Status.FAILED_SAFETY_CHECK, "ROOT_UNAVAILABLE")
        if (windowBounds == null || windowBounds.isEmpty) {
            return Result(Status.FAILED_SAFETY_CHECK, "ACTIVE_WINDOW_BOUNDS_UNAVAILABLE")
        }

        val window = Rect(windowBounds)
        val composers = mutableListOf<Rect>()
        val editTextBounds = mutableListOf<Rect>()
        val indicatorsFound = mutableListOf<Indicator>()
        val scrollableNodes = mutableListOf<Rect>()
        val diagnostics = mutableListOf<String>()
        // Reserve one slot for the already-acquired root. Each getChild() attempt consumes one slot.
        val budget = intArrayOf(MAX_NODES - 1)
        val state = ScanState()
        val scanStartedAt = SystemClock.uptimeMillis()

        try {
            diagnostics += "activeWindowBounds=${window.flattenToString()}"
            visit(
                root, 0, window, composers, editTextBounds, indicatorsFound, scrollableNodes,
                diagnostics, budget, state
            )
            val scanDurationMs = SystemClock.uptimeMillis() - scanStartedAt
            diagnostics += "traversalComplete=${!state.incomplete}" +
                ";visitedNodes=${state.visitedNodes}" +
                ";maxDepthReached=${state.maxDepthReached}" +
                ";exhaustedBy=${state.exhaustedBy}" +
                ";scanDurationMs=$scanDurationMs"

            // No negative conclusion is valid until the bounded traversal completes.
            if (state.incomplete) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "TREE_TRAVERSAL_INCOMPLETE",
                    diagnostics = diagnostics
                )
            }
            // Context-limit classification precedes composer/container validity checks.
            // Prefer the lowest visible EditText bounds as the composer-region anchor,
            // even when that EditText is disabled or otherwise rejected as a composer.
            // If no EditText exists, only a lower-window indicator is treated as an
            // active-window overlay; historical text higher in the conversation is ignored.
            val contextAnchor = editTextBounds.maxByOrNull { it.bottom }
            val maxContextGap = (contextAnchor?.height() ?: (window.height() / 20))
                .coerceAtLeast(1) * MAX_INDICATOR_GAP_COMPOSER_HEIGHTS
            val activeIndicators = indicatorsFound.filter { indicator ->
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
                    diagnostics = diagnostics
                )
            }

            if (composers.isEmpty()) {
                scrollableNodes.forEachIndexed { index, bounds ->
                    diagnostics += "scrollable[$index] bounds=${bounds.flattenToString()}" +
                        ";overlap=NOT_COMPUTABLE_WITHOUT_COMPOSER;decision=NOT_A_MESSAGE_CONTAINER"
                }
                return Result(
                    Status.FAILED_COMPOSER_NOT_FOUND,
                    "NO_QUALIFYING_COMPOSER_AFTER_COMPLETE_TRAVERSAL",
                    diagnostics = diagnostics
                )
            }
            if (composers.size != 1) {
                diagnostics += "composerCandidateCount=${composers.size};decision=AMBIGUOUS"
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "AMBIGUOUS_COMPOSER",
                    diagnostics = diagnostics
                )
            }

            val composerBounds = Rect(composers.single())
            if (composerBounds.isEmpty) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "COMPOSER_BOUNDS_INVALID",
                    composerBounds,
                    diagnostics = diagnostics
                )
            }

            val plausibleScrollables = mutableListOf<Rect>()
            val minRegionHeight = (window.height() * MIN_MESSAGE_REGION_HEIGHT_FRACTION).toInt()
            for ((index, candidate) in scrollableNodes.withIndex()) {
                val overlap = horizontalOverlap(candidate, composerBounds)
                // Measure overlap against the composer width, so a narrow unrelated
                // scrollable child cannot pass merely by being fully overlapped.
                val denominator = composerBounds.width().coerceAtLeast(1)
                val overlapFraction = overlap.toFloat() / denominator.toFloat()
                val clippedTop = maxOf(candidate.top, window.top)
                val clippedBottom = minOf(candidate.bottom, composerBounds.top, window.bottom)
                val regionAboveComposer = (clippedBottom - clippedTop).coerceAtLeast(0)
                val accepted = candidate.width() > 0 &&
                    candidate.top < composerBounds.top &&
                    regionAboveComposer >= minRegionHeight &&
                    overlapFraction >= MIN_HORIZONTAL_OVERLAP_FRACTION
                val rejectionReasons = buildList {
                    if (candidate.width() <= 0) add("EMPTY_WIDTH")
                    if (candidate.top >= composerBounds.top) add("NOT_ABOVE_COMPOSER")
                    if (regionAboveComposer < minRegionHeight) add("INSUFFICIENT_REGION_HEIGHT")
                    if (overlapFraction < MIN_HORIZONTAL_OVERLAP_FRACTION) add("INSUFFICIENT_HORIZONTAL_OVERLAP")
                }
                diagnostics += "scrollable[$index] bounds=${candidate.flattenToString()}" +
                    ";horizontalOverlapFraction=${"%.2f".format(Locale.ROOT, overlapFraction)}" +
                    ";requiredOverlapFraction=$MIN_HORIZONTAL_OVERLAP_FRACTION" +
                    ";regionAboveComposer=$regionAboveComposer;requiredRegionHeight=$minRegionHeight" +
                    ";decision=${if (accepted) "ACCEPT" else "REJECT"}" +
                    ";rejectionReasons=${if (rejectionReasons.isEmpty()) "NONE" else rejectionReasons.joinToString(",")}"
                if (accepted) plausibleScrollables += Rect(candidate)
            }

            if (plausibleScrollables.isEmpty()) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "MESSAGE_CONTAINER_NOT_FOUND",
                    composerBounds,
                    diagnostics = diagnostics
                )
            }
            if (plausibleScrollables.size != 1) {
                diagnostics += "plausibleScrollableCandidateCount=${plausibleScrollables.size};decision=AMBIGUOUS"
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "AMBIGUOUS_MESSAGE_CONTAINER",
                    composerBounds,
                    diagnostics = diagnostics
                )
            }

            val messageListBounds = plausibleScrollables.single()
            return Result(
                Status.PASS,
                "UNIQUE_WINDOW_CONTAINED_EDITABLE_COMPOSER_AND_UNAMBIGUOUS_MESSAGE_REGION",
                composerBounds,
                messageListBounds,
                diagnostics = diagnostics
            )
        } catch (error: Exception) {
            diagnostics += "scanException=${error.javaClass.simpleName}"
            return Result(
                Status.FAILED_SAFETY_CHECK,
                "ACCESSIBILITY_SCAN_EXCEPTION",
                diagnostics = diagnostics
            )
        }
    }

    private fun horizontalOverlap(first: Rect, second: Rect): Int =
        (minOf(first.right, second.right) - maxOf(first.left, second.left)).coerceAtLeast(0)

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
        window: Rect,
        composers: MutableList<Rect>,
        editTextBounds: MutableList<Rect>,
        indicatorsFound: MutableList<Indicator>,
        scrollableNodes: MutableList<Rect>,
        diagnostics: MutableList<String>,
        budget: IntArray,
        state: ScanState
    ) {
        if (depth > MAX_DEPTH) {
            state.incomplete = true
            if (state.exhaustedBy == "NONE") state.exhaustedBy = "DEPTH"
            return
        }
        state.visitedNodes++
        state.maxDepthReached = maxOf(state.maxDepthReached, depth)

        val className = node.className?.toString().orEmpty()
        val bounds = Rect().also(node::getBoundsInScreen)
        val visible = node.isVisibleToUser && !bounds.isEmpty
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
                if (!belowThreshold) {
                    val threshold = window.top.toFloat() +
                        window.height().toFloat() * MIN_COMPOSER_TOP_FRACTION
                    add("TOP_${bounds.top}_NOT_GREATER_THAN_THRESHOLD_${"%.1f".format(Locale.ROOT, threshold)}")
                }
            }
            diagnostics += "editText bounds=${bounds.flattenToString()}" +
                ";visible=$visible;enabled=$enabled;editable=$editable;clickable=$clickable" +
                ";fullyInsideWindow=$fullyInsideWindow;below60Percent=$belowThreshold" +
                ";resourceIdPresent=${!node.viewIdResourceName.isNullOrBlank()}" +
                ";contentDescriptionPresent=${!node.contentDescription.isNullOrBlank()}" +
                ";decision=${if (accepted) "ACCEPT" else "REJECT"}" +
                ";rejectionReasons=${if (rejectionReasons.isEmpty()) "NONE" else rejectionReasons.joinToString(",")}"
            if (accepted) composers += Rect(bounds)
        }

        if (visible && node.isScrollable) scrollableNodes += Rect(bounds)

        // Inspect text only in memory for fixed safety phrases; never log field or chat text.
        if (visible) {
            val text = node.text?.toString()
            if (!text.isNullOrBlank()) {
                val normalized = text.lowercase(Locale.ROOT)
                for (phrase in indicators) {
                    if (normalized.contains(phrase.lowercase(Locale.ROOT))) {
                        indicatorsFound += Indicator(phrase, Rect(bounds))
                    }
                }
            }
        }

        // Visit lower-screen branches first so the composer subtree is reached
        // before large historical message subtrees. Acquisition attempts, including
        // null getChild() results, consume the shared node budget before the Binder call.
        // This bounds Binder work and native AccessibilityNodeInfo references.
        val children = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        try {
            val childCount = node.childCount
            for (index in 0 until childCount) {
                if (budget[0] <= 0) {
                    state.incomplete = true
                    if (state.exhaustedBy == "NONE") state.exhaustedBy = "NODES"
                    break
                }

                // Consume before getChild(): even a null result or thrown Binder call
                // must not allow an unbounded number of acquisition attempts.
                budget[0]--
                val child = node.getChild(index)
                if (child == null) {
                    state.incomplete = true
                    if (state.exhaustedBy == "NONE") state.exhaustedBy = "CHILD_UNAVAILABLE"
                    continue
                }

                // Register ownership before reading bounds so finally recycles this
                // reference even if getBoundsInScreen() throws.
                val childBounds = Rect()
                children += child to childBounds
                child.getBoundsInScreen(childBounds)
            }

            val lowerRegionTop = window.top +
                (window.height() * MIN_COMPOSER_TOP_FRACTION).toInt()
            val orderedChildren = children.sortedWith(
                compareBy<Pair<AccessibilityNodeInfo, Rect>> {
                    when {
                        it.second.isEmpty -> 2
                        it.second.centerY() >= lowerRegionTop -> 0
                        else -> 1
                    }
                }.thenByDescending { it.second.centerY() }
            )

            // The budget is consumed at acquisition, not here. Every successfully
            // acquired child is still visited, even if the acquisition budget is now
            // exhausted; any unexplored descendants will mark the scan incomplete.
            for ((child, _) in orderedChildren) {
                visit(
                    child, depth + 1, window, composers, editTextBounds, indicatorsFound,
                    scrollableNodes, diagnostics, budget, state
                )
            }
        } finally {
            // Every successfully obtained child is owned by this frame, including
            // siblings not visited after a fail-closed budget/depth condition.
            children.forEach { (child, _) ->
                try { child.recycle() } catch (_: Exception) { }
            }
        }
    }
}
