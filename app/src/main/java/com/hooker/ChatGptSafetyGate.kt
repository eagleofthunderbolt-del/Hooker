package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Read-only ChatGPT preflight. It never focuses, edits, clicks, or submits controls.
 *
 * The composer is discovered independently of message-list geometry. The relevant
 * scrollable container is the closest visible scrollable ancestor of that composer;
 * it may cover the full screen. Context indicators are considered active only when
 * they are inside that container and visually adjacent to the composer. This avoids
 * treating distant historical conversation text as an active limit banner.
 */
internal object ChatGptSafetyGate {
    private const val MAX_NODES = 5_000
    private const val MAX_DEPTH = 50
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
        val outsideIndicatorCount: Int = 0
    )

    private data class Indicator(val phrase: String, val bounds: Rect)

    fun evaluate(root: AccessibilityNodeInfo?): Result {
        if (root == null) {
            return Result(Status.FAILED_SAFETY_CHECK, "ROOT_UNAVAILABLE")
        }

        val composers = mutableListOf<AccessibilityNodeInfo>()
        val indicatorsFound = mutableListOf<Indicator>()
        val budget = intArrayOf(MAX_NODES)
        val state = ScanState()

        try {
            // Complete the bounded scan before concluding that no composer exists.
            // An incomplete scan can never produce PASS or COMPOSER_NOT_FOUND.
            visit(root, 0, composers, indicatorsFound, budget, state)

            if (composers.isEmpty()) {
                return if (state.incomplete) {
                    Result(Status.FAILED_SAFETY_CHECK, "TREE_TRAVERSAL_INCOMPLETE")
                } else {
                    Result(Status.FAILED_COMPOSER_NOT_FOUND, "COMPOSER_NOT_FOUND")
                }
            }
            if (composers.size != 1) {
                return Result(Status.FAILED_SAFETY_CHECK, "AMBIGUOUS_COMPOSER")
            }
            if (state.incomplete) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "TREE_TRAVERSAL_INCOMPLETE",
                    Rect().also(composers.single()::getBoundsInScreen)
                )
            }

            val composer = composers.single()
            val composerBounds = Rect().also(composer::getBoundsInScreen)
            if (composerBounds.isEmpty) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "COMPOSER_BOUNDS_INVALID",
                    composerBounds
                )
            }

            val messageListBounds = findClosestScrollableAncestor(composer)
                ?: return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "SCROLLABLE_COMPOSER_ANCESTOR_NOT_FOUND",
                    composerBounds
                )

            // A screen-sized ancestor is valid. Do not require it to end above or
            // avoid intersecting the composer. To avoid historical-text false
            // positives in a full-screen container, require the indicator to be
            // visually adjacent to the composer as well.
            val maxGap = composerBounds.height().coerceAtLeast(1) *
                MAX_INDICATOR_GAP_COMPOSER_HEIGHTS
            val activeIndicators = indicatorsFound.filter { indicator ->
                val visuallyAdjacentToComposer =
                    indicator.bounds.bottom <= composerBounds.top &&
                        composerBounds.top - indicator.bounds.bottom <= maxGap
                messageListBounds.contains(indicator.bounds) || visuallyAdjacentToComposer
            }

            if (activeIndicators.isNotEmpty()) {
                return Result(
                    Status.FAILED_CONTEXT_LIMIT,
                    "CONTEXT_INDICATOR_WITHIN_SCROLLABLE_ANCESTOR_ABOVE_COMPOSER",
                    composerBounds,
                    messageListBounds,
                    activeIndicators.size
                )
            }

            if (!composer.isEnabled || !composer.isEditable) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    "COMPOSER_DISABLED_OR_NOT_EDITABLE",
                    composerBounds,
                    messageListBounds
                )
            }

            return Result(
                Status.PASS,
                "UNIQUE_ENABLED_EDITABLE_COMPOSER_AND_NO_ACTIVE_CONTEXT_LIMIT_INDICATOR",
                composerBounds,
                messageListBounds
            )
        } finally {
            composers.forEach { it.recycle() }
        }
    }

    private class ScanState {
        var incomplete: Boolean = false
    }

    /**
     * Walk upward from the composer and return the first visible, non-empty
     * scrollable ancestor. Parent copies are always recycled.
     */
    private fun findClosestScrollableAncestor(composer: AccessibilityNodeInfo): Rect? {
        var parent = composer.parent ?: return null
        try {
            while (true) {
                val bounds = Rect().also(parent::getBoundsInScreen)
                if (parent.isVisibleToUser && parent.isScrollable && !bounds.isEmpty) {
                    return bounds
                }
                val next = parent.parent
                parent.recycle()
                parent = next ?: return null
            }
        } catch (_: Exception) {
            return null
        } finally {
            // The loop recycles each parent before advancing. This covers an
            // exception while obtaining the next ancestor.
            try {
                parent.recycle()
            } catch (_: Exception) {
                // Already recycled or framework-owned wrapper.
            }
        }
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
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

        if (visible && className == "android.widget.EditText") {
            composers += AccessibilityNodeInfo.obtain(node)
        }

        // Compose may expose semantics text on generic android.view.View nodes.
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

        for (index in 0 until node.childCount) {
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
                visit(child, depth + 1, composers, indicatorsFound, budget, state)
            } finally {
                child.recycle()
            }
        }
    }
}
