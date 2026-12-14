package com.hooker

internal enum class TraversalStatus { COMPLETE, TRUNCATED, FAILED }
internal enum class TruncationReason { NODE_LIMIT, DEPTH_LIMIT }

internal data class TreeTraversalSummary(
    val status: TraversalStatus,
    val visitedNodes: Int,
    val emittedNodes: Int,
    val truncationReasons: Set<TruncationReason>,
    val failure: String? = null
)

internal data class TreeTraversalOutput(
    val text: String,
    val summary: TreeTraversalSummary
)

/**
 * Platform-independent bounded tree walker. Child handles are always released exactly once.
 * Root depth is zero; a reachable child beyond the configured depth is truncation.
 */
internal object TreeTraversal {
    fun <N : Any> walk(
        root: N,
        maxNodes: Int = 3000,
        maxDepth: Int = 40,
        childCount: (N) -> Int,
        childAt: (N, Int) -> N?,
        matches: (N) -> Boolean,
        render: (N, Int, Int, Boolean) -> String,
        release: (N) -> Unit
    ): TreeTraversalOutput {
        require(maxNodes > 0)
        require(maxDepth >= 0)

        var visited = 0
        var emitted = 0
        val reasons = linkedSetOf<TruncationReason>()
        var failure: String? = null

        data class NodeResult(val text: String, val included: Boolean)

        fun visit(node: N, depth: Int, index: Int): NodeResult {
            visited++
            val ownMatch = matches(node)
            val childText = StringBuilder()
            var includedDescendant = false
            val count = childCount(node)

            for (childIndex in 0 until count) {
                if (depth >= maxDepth) {
                    reasons += TruncationReason.DEPTH_LIMIT
                    break
                }
                if (visited >= maxNodes) {
                    reasons += TruncationReason.NODE_LIMIT
                    break
                }
                val child = childAt(node, childIndex)
                    ?: throw IllegalStateException("child_unavailable")
                try {
                    val result = visit(child, depth + 1, childIndex)
                    if (result.included) {
                        includedDescendant = true
                        childText.append(result.text)
                    }
                } finally {
                    release(child)
                }
            }

            val include = ownMatch || includedDescendant
            if (!include) return NodeResult("", false)
            emitted++
            val ownText = render(node, depth, index, !ownMatch)
            return NodeResult(buildString {
                append(ownText)
                append(childText)
            }, true)
        }

        val text = try {
            visit(root, 0, 0).text
        } catch (error: Exception) {
            failure = error.javaClass.simpleName.ifBlank { "TraversalException" }
            ""
        }

        val status = when {
            failure != null -> TraversalStatus.FAILED
            reasons.isNotEmpty() -> TraversalStatus.TRUNCATED
            else -> TraversalStatus.COMPLETE
        }
        return TreeTraversalOutput(
            text,
            TreeTraversalSummary(status, visited, emitted, reasons.toSet(), failure)
        )
    }
}
