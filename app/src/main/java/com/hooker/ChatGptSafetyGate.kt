package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Read-only ChatGPT preflight. It never focuses, edits, clicks, or submits controls.
 *
 * The message list is identified dynamically as the unique visible scrollable
 * container wholly above the unique composer. Indicator text is considered a
 * context-limit banner only when it is outside that container and above composer.
 * Any incomplete or ambiguous structure fails closed.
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

    private data class Indicator(
        val phrase: String,
        val bounds: Rect
    )

    fun evaluate(root: AccessibilityNodeInfo?): Result {
        if (root == null) {
            return Result(Status.FAILED_SAFETY_CHECK, "ROOT_UNAVAILABLE")
        }

        val composers = mutableListOf<AccessibilityNodeInfo>()
        val scrollableBounds = mutableListOf<Rect>()
        val indicatorsFound = mutableListOf<Indicator>()
        val budget = intArrayOf(MAX_NODES)
        val state = ScanState()

        try {
            visit(root, 0, composers, scrollableBounds, indicatorsFound, budget, state)

            if (state.incomplete) {
                return Result(Status.FAILED_SAFETY_CHECK, "TREE_TRAVERSAL_INCOMPLETE")
            }
            if (composers.isEmpty()) {
                return Result(Status.FAILED_COMPOSER_NOT_FOUND, "COMPOSER_NOT_FOUND")
            }
            if (composers.size != 1) {
                return Result(Status.FAILED_SAFETY_CHECK, "AMBIGUOUS_COMPOSER")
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

            // A message-list candidate must be visible, scrollable, and wholly
            // above the live composer bounds. No device-specific screen coordinates.
            val messageLists = scrollableBounds.filter { bounds ->
                bounds.top < composerBounds.top &&
                    bounds.bottom <= composerBounds.top &&
                    !bounds.isEmpty
            }
            if (messageLists.size != 1) {
                return Result(
                    Status.FAILED_SAFETY_CHECK,
                    if (messageLists.isEmpty()) "MESSAGE_LIST_CONTAINER_NOT_IDENTIFIED"
                    else "AMBIGUOUS_MESSAGE_LIST_CONTAINER",
                    composerBounds
                )
            }
            val messageListBounds = Rect(messageLists.single())

            val outsideAbove = indicatorsFound.filter { indicator ->
                indicator.bounds.bottom <= composerBounds.top &&
                    !messageListBounds.contains(indicator.bounds)
            }

            if (outsideAbove.isNotEmpty()) {
                return Result(
                    Status.FAILED_CONTEXT_LIMIT,
                    "CONTEXT_INDICATOR_OUTSIDE_MESSAGE_LIST_ABOVE_COMPOSER",
                    composerBounds,
                    messageListBounds,
                    outsideAbove.size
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
                "UNIQUE_ENABLED_EDITABLE_COMPOSER_AND_NO_STRUCTURAL_CONTEXT_LIMIT_INDICATOR",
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

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
        composers: MutableList<AccessibilityNodeInfo>,
        scrollableBounds: MutableList<Rect>,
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
        if (visible && node.isScrollable) {
            scrollableBounds += Rect(bounds)
        }

        // Inspect text-bearing visible nodes regardless of widget class. Compose
        // semantics may expose text on android.view.View rather than TextView.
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
                visit(
                    child,
                    depth + 1,
                    composers,
                    scrollableBounds,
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
