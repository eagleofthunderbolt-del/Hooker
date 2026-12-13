package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Test

class LastMessageDumperGeometryTest {

    @Test
    fun recordsCandidateGeometryAcrossMultipleUserAssistantPairsWithoutClassifyingSenders() {
        val root = DiagnosticBounds(0, 0, 1200, 1800)
        val observedPairs = listOf(
            Pair(
                DiagnosticBounds(24, 1180, 510, 1290),
                DiagnosticBounds(690, 1320, 1176, 1490)
            ),
            Pair(
                DiagnosticBounds(28, 720, 505, 835),
                DiagnosticBounds(700, 870, 1172, 1030)
            ),
            Pair(
                DiagnosticBounds(32, 1420, 520, 1530),
                DiagnosticBounds(680, 1570, 1168, 1735)
            )
        )

        observedPairs.forEach { (firstBubble, secondBubble) ->
            assertEquals("LEFT_OF_ROOT_CENTER", firstBubble.horizontalPositionCandidate(root))
            assertEquals("RIGHT_OF_ROOT_CENTER", secondBubble.horizontalPositionCandidate(root))
        }
    }

    @Test
    fun recordsCrossCenterAndUnavailableGeometryAsUnclassifiedCandidates() {
        val root = DiagnosticBounds(0, 0, 1200, 1800)
        assertEquals(
            "CROSSES_ROOT_CENTER",
            DiagnosticBounds(540, 300, 660, 390).horizontalPositionCandidate(root)
        )
        assertEquals(
            "UNAVAILABLE",
            DiagnosticBounds(10, 10, 10, 50).horizontalPositionCandidate(root)
        )
    }

    @Test
    fun findsDeepestCommonAncestorForMultipleTextNodes() {
        assertEquals(
            listOf(2, 4),
            commonAncestorPath(listOf(listOf(2, 4, 1), listOf(2, 4, 3), listOf(2, 4, 8, 0)))
        )
        assertEquals(
            listOf(1, 2, 3),
            commonAncestorPath(listOf(listOf(1, 2, 3), listOf(1, 2, 3)))
        )
        assertEquals(emptyList<Int>(), commonAncestorPath(listOf(listOf(1), listOf(2))))
        assertEquals(null, commonAncestorPath(emptyList()))
    }

    @Test
    fun computesTextNodeBoundsRelativeToEachParentMessage() {
        val fixtures = listOf(
            Triple(
                DiagnosticBounds(100, 200, 500, 500),
                DiagnosticBounds(120, 240, 300, 280),
                DiagnosticBounds(20, 40, 200, 80)
            ),
            Triple(
                DiagnosticBounds(650, 700, 1150, 1000),
                DiagnosticBounds(690, 750, 1050, 810),
                DiagnosticBounds(40, 50, 400, 110)
            ),
            Triple(
                DiagnosticBounds(40, 1100, 480, 1400),
                DiagnosticBounds(64, 1140, 420, 1200),
                DiagnosticBounds(24, 40, 380, 100)
            )
        )

        fixtures.forEach { (parent, child, expectedRelative) ->
            assertEquals(expectedRelative, child.relativeTo(parent))
        }
    }
}
