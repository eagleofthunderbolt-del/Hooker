package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraversalBoundsTest {
    private data class FakeNode(val children: List<FakeNode> = emptyList())

    private fun walk(node: FakeNode, depth: Int, state: TraversalState) {
        if (!state.enter(depth)) return
        for (child in node.children) {
            if (!state.canVisitAnotherChild()) break
            walk(child, depth + 1, state)
        }
    }

    private fun chain(depth: Int): FakeNode {
        var node = FakeNode()
        repeat(depth) { node = FakeNode(listOf(node)) }
        return node
    }

    @Test fun actualRecursiveWalkVisitsDepth80WithoutTruncation() {
        val state = TraversalState()
        walk(chain(80), 0, state)
        assertEquals(81, state.visited)
        assertFalse(state.truncated)
        assertEquals(null, state.truncationReason)
    }

    @Test fun actualRecursiveWalkReportsReachableDepth81() {
        val state = TraversalState()
        walk(chain(81), 0, state)
        assertEquals(81, state.visited)
        assertTrue(state.truncated)
        assertEquals("MAX_DEPTH", state.truncationReason)
    }

    @Test fun exactNodeLimitWithNoUnvisitedChildIsNotTruncated() {
        val state = TraversalState()
        walk(FakeNode(List(TraversalBounds.MAX_NODES - 1) { FakeNode() }), 0, state)
        assertEquals(TraversalBounds.MAX_NODES, state.visited)
        assertFalse(state.truncated)
        assertEquals(null, state.truncationReason)
    }

    @Test fun nodeBeyondExactLimitReportsMaxNodes() {
        val state = TraversalState()
        walk(FakeNode(List(TraversalBounds.MAX_NODES) { FakeNode() }), 0, state)
        assertEquals(TraversalBounds.MAX_NODES, state.visited)
        assertTrue(state.truncated)
        assertEquals("MAX_NODES", state.truncationReason)
    }
}
