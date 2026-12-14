package com.hooker

import org.junit.Assert.*
import org.junit.Test

class TreeTraversalTest {
    private data class Node(val id: Int, val children: List<Node> = emptyList(), val match: Boolean = true)
    private fun walk(root: Node, maxNodes: Int = 3000, maxDepth: Int = 40) =
        TreeTraversal.walk(
            root, maxNodes, maxDepth,
            childCount = { it.children.size },
            childAt = { node, index -> node.children[index] },
            matches = { it.match },
            render = { node, depth, index, ancestor -> "${node.id}:$depth:$index:$ancestor\n" },
            release = {}
        )

    @Test fun exactlyMaxNodesWithNoRemainingReachableChildIsComplete() {
        var next = Node(3000)
        for (id in 2999 downTo 1) next = Node(id, listOf(next))
        val result = walk(next, maxNodes = 3000, maxDepth = 4000)
        assertEquals(3000, result.summary.visitedNodes)
        assertEquals(TraversalStatus.COMPLETE, result.summary.status)
        assertFalse(result.summary.truncationReasons.contains(TruncationReason.NODE_LIMIT))
    }

    @Test fun reachableNodeBeyondMaxNodesSetsNodeLimit() {
        val root = Node(1, listOf(Node(2), Node(3)))
        val result = walk(root, maxNodes = 2)
        assertEquals(2, result.summary.visitedNodes)
        assertEquals(TraversalStatus.TRUNCATED, result.summary.status)
        assertTrue(result.summary.truncationReasons.contains(TruncationReason.NODE_LIMIT))
    }

    @Test fun reachableChildBeyondDepthFortySetsDepthLimit() {
        var root = Node(41)
        for (id in 40 downTo 0) root = Node(id, listOf(root))
        val result = walk(root, maxDepth = 40)
        assertEquals(41, result.summary.visitedNodes)
        assertTrue(result.summary.truncationReasons.contains(TruncationReason.DEPTH_LIMIT))
        assertEquals(TraversalStatus.TRUNCATED, result.summary.status)
    }

    @Test fun depthFortyLeafIsComplete() {
        var root = Node(40)
        for (id in 39 downTo 0) root = Node(id, listOf(root))
        val result = walk(root, maxDepth = 40)
        assertEquals(41, result.summary.visitedNodes)
        assertEquals(TraversalStatus.COMPLETE, result.summary.status)
    }

    @Test fun filteredNodesCountAsVisitedButNotEmitted() {
        val root = Node(1, listOf(Node(2, match = false), Node(3, match = true)), match = false)
        val result = walk(root)
        assertEquals(3, result.summary.visitedNodes)
        assertEquals(2, result.summary.emittedNodes)
        assertEquals(TraversalStatus.COMPLETE, result.summary.status)
    }

    @Test fun independentNodeAndDepthLimitsCanBothBeReported() {
        val depthBranch = Node(10, listOf(Node(11)))
        val nodeBranch = Node(20, listOf(Node(21), Node(22)))
        val root = Node(0, listOf(depthBranch, nodeBranch, Node(30)))
        val result = walk(root, maxNodes = 3, maxDepth = 1)
        assertTrue(result.summary.truncationReasons.contains(TruncationReason.DEPTH_LIMIT))
        assertTrue(result.summary.truncationReasons.contains(TruncationReason.NODE_LIMIT))
    }

    @Test fun childAcquisitionFailureIsNotReportedComplete() {
        val result = TreeTraversal.walk(
            Node(1), childCount = { 1 }, childAt = { _, _ -> error("unavailable") },
            matches = { true }, render = { _, _, _, _ -> "node" }, release = {}
        )
        assertEquals(TraversalStatus.FAILED, result.summary.status)
        assertNotNull(result.summary.failure)
    }

    @Test fun acquiredChildrenAreReleasedEvenWhenTraversalFails() {
        var releases = 0
        val result = TreeTraversal.walk(
            Node(1), childCount = { 1 }, childAt = { _, _ -> Node(2) },
            matches = { if (it.id == 2) error("inspection") else true },
            render = { _, _, _, _ -> "node" }, release = { releases++ }
        )
        assertEquals(TraversalStatus.FAILED, result.summary.status)
        assertEquals(1, releases)
    }
}
