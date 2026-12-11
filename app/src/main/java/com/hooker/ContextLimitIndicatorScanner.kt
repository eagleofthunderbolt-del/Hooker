package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/** Searches only for known context-limit phrases; arbitrary conversation text is never copied. */
internal object ContextLimitIndicatorScanner {
    private val indicators = listOf("Continue in a new chat", "Message too long", "Context limit")

    data class Result(val hasIndicator: Boolean, val report: String)

    fun scan(root: AccessibilityNodeInfo?): Result {
        if (root == null) return Result(false, "CONTEXT_LIMIT_SCAN root=null")
        val found = linkedSetOf<String>()
        val metadata = mutableListOf<String>()
        val budget = intArrayOf(5_000)
        visit(root, 0, budget, found, metadata)
        val report = buildString {
            appendLine("CONTEXT_LIMIT_SCAN_BEGIN")
            appendLine("visitedWithinBudget=" + (5_000 - budget[0]))
            appendLine("truncated=" + (budget[0] <= 0))
            if (found.isEmpty()) appendLine("indicators=none")
            else {
                appendLine("indicators=" + found.joinToString(" | "))
                metadata.forEach { appendLine(it) }
            }
            append("CONTEXT_LIMIT_SCAN_END")
        }
        return Result(found.isNotEmpty(), report)
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: IntArray,
        found: MutableSet<String>,
        metadata: MutableList<String>
    ) {
        if (depth > 40 || budget[0]-- <= 0) return
        val text = node.text?.toString()
        if (!text.isNullOrBlank()) {
            val normalized = text.lowercase(Locale.ROOT)
            for (indicator in indicators) {
                if (normalized.contains(indicator.lowercase(Locale.ROOT)) && found.add(indicator)) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    metadata += "indicatorNode phrase=" + indicator +
                        " class=" + (node.className ?: "null") +
                        " viewId=" + (node.viewIdResourceName ?: "null") +
                        " visible=" + node.isVisibleToUser +
                        " enabled=" + node.isEnabled +
                        " bounds=[" + bounds.left + "," + bounds.top + "," +
                        bounds.right + "," + bounds.bottom + "]"
                }
            }
        }
        for (index in 0 until node.childCount) {
            if (budget[0] <= 0) return
            val child = node.getChild(index) ?: continue
            try { visit(child, depth + 1, budget, found, metadata) }
            finally { child.recycle() }
        }
    }
}
