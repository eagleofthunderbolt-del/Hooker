package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

internal data class VisibleTextSnapshot(
    val textViewCount: Int,
    val exactPayloadCount: Int
)

/**
 * Counts visible TextViews in the conversation region and detects an exact
 * payload match. Message-body text is never logged or retained in diagnostics.
 *
 * This is UI evidence, not proof of backend delivery.
 */
internal object VisibleTextEvidence {
    fun capture(
        root: AccessibilityNodeInfo,
        window: AdapterWindow,
        payload: String
    ): AdapterResult<VisibleTextSnapshot> {
        if (!window.hasValidBounds || payload.isEmpty()) {
            return AdapterResult.Failed("INVALID_VISIBLE_TEXT_EVIDENCE_INPUT")
        }

        val bounds = window.asRect()
        val conversationBottom = bounds.bottom - (bounds.height() * 0.18f).toInt()
        val nodes = when (
            val result = AccessibilityTree.findAll(root) { node ->
                val nodeBounds = Rect().also(node::getBoundsInScreen)
                node.className?.toString() == "android.widget.TextView" &&
                    node.isVisibleToUser &&
                    !nodeBounds.isEmpty &&
                    bounds.contains(nodeBounds) &&
                    nodeBounds.bottom <= conversationBottom &&
                    !node.text.isNullOrBlank()
            }
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }

        try {
            val exactMatches = nodes.count { node ->
                node.text?.toString()?.trim() == payload
            }
            return AdapterResult.Ready(
                VisibleTextSnapshot(
                    textViewCount = nodes.size,
                    exactPayloadCount = exactMatches
                )
            )
        } finally {
            nodes.forEach { it.recycle() }
        }
    }
}
