package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Read-only ChatGPT preflight. It never focuses, edits, clicks, or submits controls.
 *
 * A positive context-limit result requires a known indicator in a visible TextView
 * outside every scrollable subtree and geometrically above the unique composer.
 * Incomplete or ambiguous trees fail closed.
 */
internal object ChatGptSafetyGate {
    private const val MAX_NODES = 5_000
    private const val MAX_DEPTH = 50

    private val indicators = listOf(
        "Continue in a new chat",
        "Message too long",
        "Context limit"
    )

    enum class Status {
        PASS,
        FAILED_CONTEXT_LIMIT,
        FAILED_SAFETY_CHECK
    }

    data class Result(
        val status: Status,
        val reason: String,
        val composerBounds: Rect? = null,
        val scrollableContainerCount: Int = 0,
        val outsideIndicatorCount: Int = 0
    )

    private data class Indicator(
        val phrase: String,
        val bounds: Rect,
        val insideScrollableSubtree: Boolean
    )

    fun evaluate(root: AccessibilityNodeInfo?): Result {
        if (root == null) {
            return Result(Status.FAILED_SAFETY_CHECK, "ROOT_UNAVAILABLE")
        }

        val composers = mutableListOf<AccessibilityNodeInfo>()
        val indicatorsFound = mutableListOf<Indicator>()
        val budget = intArrayOf(MAX_NODES)
        val state = ScanState()
        try {
            visit(
                node = root,
                depth = 0,
                insideScrollableSubtree = false,
                composers = composers,
                indicatorsFound = indicatorsFound,
                budget = budget,
                state = state
            )

            if (state.incomplete) {
                return Result(Status.FAILED_SAFETY_CHECK, "TREE_TRAVERSAL_INCOMPLETE")
            }
            if (state.scrollableContainerCount != 1) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    if (state.scrollableContainerCount == 0) {
                        "MESSAGE_LIST_CONTAINER_NOT_IDENTIFIED"
                    } else {
                        "AMBIGUOUS_SCROLLABLE_CONTAINER"
                    },
                    scrollableContainerCount = state.scrollableContainerCount
                )
            }
            if (composers.size != 1) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    if (composers.isEmpty()) "COMPOSER_NOT_FOUND" else "AMBIGUOUS_COMPOSER",
                    scrollableContainerCount = state.scrollableContainerCount
                )
            }

            val composer = composers.single()
            val composerBounds = Rect().also(composer::getBoundsInScreen)
            if (composerBounds.isEmpty) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "COMPOSER_BOUNDS_INVALID",
                    composerBounds,
                    state.scrollableContainerCount
                )
            }

            val outsideAbove = indicatorsFound.filter { indicator ->
                !indicator.insideScrollableSubtree &&
                    indicator.bounds.bottom <= composerBounds.top
            }

            if (outsideAbove.isNotEmpty()) {
                return Result(
                    Status.FAILED_CONTEXT_LIMIT,
                    "CONTEXT_INDICATOR_OUTSIDE_MESSAGE_LIST_ABOVE_COMPOSER",
                    composerBounds,
                    state.scrollableContainerCount,
                    outsideAbove.size
                )
            }

            if (!composer.isEnabled || !composer.isEditable) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "COMPOSER_DISABLED_OR_NOT_EDITABLE",
                    composerBounds,
                    state.scrollableContainerCount
                )
            }

            return Result(
                Status.PASS,
                "UNIQUE_ENABLED_EDITABLE_COMPOSER_AND_NO_STRUCTURAL_CONTEXT_LIMIT_INDICATOR",
                composerBounds,
                state.scrollableContainerCount,
                0
            )
        } finally {
            composers.forEach { it.recycle() }
        }
    }

    private class ScanState {
        var incomplete: Boolean = false
        var scrollableContainerCount: Int = 0
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
        insideScrollableSubtree: Boolean,
        composers: MutableList<AccessibilityNodeInfo>,
        indicatorsFound: MutableList<Indicator>,
        budget: IntArray,
        state: ScanState
    ) {
        if (depth > MAX_DEPTH || budget[0] <= 0) {
            state.incomplete = true
            return
        }
        budget[0]--

        val className = node.className?.toString().orEmpty()
        val bounds = Rect().also(node::getBoundsInScreen)
        val visible = node.isVisibleToUser && !bounds.isEmpty
        val scrollableHere = node.isScrollable && visible
        if (scrollableHere) {
            state.scrollableContainerCount++
        }
        val insideScrollable = insideScrollableSubtree || scrollableHere

        if (visible && className == "android.widget.EditText") {
            composers += AccessibilityNodeInfo.obtain(node)
        }

        if (visible && className.endsWith("TextView")) {
            val text = node.text?.toString()
            if (!text.isNullOrBlank()) {
                val normalized = text.lowercase(Locale.ROOT)
                for (phrase in indicators) {
                    if (normalized.contains(phrase.lowercase(Locale.ROOT))) {
                        indicatorsFound += Indicator(
                            phrase = phrase,
                            bounds = Rect(bounds),
                            insideScrollableSubtree = insideScrollable
                        )
                    }
                }
            }
        }

        val childCount = node.childCount
        for (index in 0 until childCount) {
            if (budget[0] <= 0) {
                state.incomplete = true
                return
            }
            val child = node.getChild(index)
            if (child == null) {
                state.incomplete = true
                continue
            }
            try {
                visit(
                    child,
                    depth + 1,
                    insideScrollable,
                    composers,
                    indicatorsFound,
                    budget,
                    state
                )
            } finally {
                child.recycle()
            }
        }
    }
}
