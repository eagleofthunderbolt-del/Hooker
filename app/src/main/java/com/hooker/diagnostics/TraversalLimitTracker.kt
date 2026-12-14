package com.hooker.diagnostics

class TraversalLimitTracker(private val maxNodes: Int, private val maxDepth: Int) {
    var visited: Int = 0
        private set
    var nodesTruncated: Boolean = false
        private set
    var depthTruncated: Boolean = false
        private set
    var inaccessibleCount: Int = 0

    fun markNodesTruncated() { nodesTruncated = true }

    fun enter(depth: Int): Boolean {
        if (depth > maxDepth) { depthTruncated = true; return false }
        if (visited >= maxNodes) { nodesTruncated = true; return false }
        visited++
        return true
    }
}
