package com.hooker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraversalBoundsTest {
    @Test fun permitsComposeDepthBeyondPreviousLimit() {
        assertFalse(TraversalBounds.depthExceeded(40))
        assertFalse(TraversalBounds.depthExceeded(41))
        assertFalse(TraversalBounds.depthExceeded(80))
    }

    @Test fun truncatesOnlyAfterConfiguredMaximumDepth() {
        assertTrue(TraversalBounds.depthExceeded(81))
    }

    @Test fun enforcesNodeLimitAtExactlyThreeThousand() {
        assertFalse(TraversalBounds.nodeLimitReached(2999))
        assertTrue(TraversalBounds.nodeLimitReached(3000))
        assertTrue(TraversalBounds.nodeLimitReached(3001))
    }

    @Test fun deepTraversalRemainsBoundedByBothLimits() {
        var visited = 0
        var depth = 0
        while (!TraversalBounds.depthExceeded(depth) &&
            !TraversalBounds.nodeLimitReached(visited)) {
            visited++
            depth++
        }

        assertEquals(81, visited)
        assertTrue(TraversalBounds.depthExceeded(depth))
        assertFalse(TraversalBounds.nodeLimitReached(visited))
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
