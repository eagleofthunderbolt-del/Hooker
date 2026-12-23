package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraversalBoundsTest {
    private data class FakeNode(
        val children: List<FakeNode> = emptyList(),
        private val reportedChildCount: Int? = null,
        override val className: String? = "FakeNode",
        override val viewId: String? = null,
        override val contentDescription: String? = null,
        override val editable: Boolean = false,
        override val clickable: Boolean = true,
        override val scrollable: Boolean = false,
        override val visible: Boolean = true,
        override val enabled: Boolean = true,
        override val bounds: String = "[0,0,1,1]"
    ) : DiagnosticNode {
        override val childCount: Int get() = reportedChildCount ?: children.size
        override fun childAt(index: Int): DiagnosticNode? = children.getOrNull(index)
        override fun recycle() = Unit
    }

    private fun chain(depth: Int): FakeNode {
        var node = FakeNode()
        repeat(depth) { node = FakeNode(children = listOf(node)) }
        return node
    }

    private fun metadata(dump: String, key: String): String =
        dump.lineSequence().first { it.startsWith("$key=") }.substringAfter("=")

    @Test fun productionSerializerAcceptsDepth80() {
        val dump = AccessibilityTreeDumper.dumpNodes("synthetic", chain(80))
        assertEquals("81", metadata(dump, "visitedNodes"))
        assertEquals("81", metadata(dump, "emittedNodes"))
        assertEquals("false", metadata(dump, "truncated"))
        assertEquals("NONE", metadata(dump, "truncationReason"))
        assertTrue(dump.contains("node depth=80"))
    }

    @Test fun productionSerializerReportsReachableDepth81() {
        val dump = AccessibilityTreeDumper.dumpNodes("synthetic", chain(81))
        assertEquals("81", metadata(dump, "visitedNodes"))
        assertEquals("81", metadata(dump, "emittedNodes"))
        assertEquals("true", metadata(dump, "truncated"))
        assertEquals("MAX_DEPTH", metadata(dump, "truncationReason"))
        assertFalse(dump.contains("node depth=81"))
    }

    @Test fun productionSerializerDoesNotTruncateAtExactly3000WithoutAnotherChild() {
        val root = FakeNode(children = List(TraversalBounds.MAX_NODES - 1) { FakeNode() })
        val dump = AccessibilityTreeDumper.dumpNodes("synthetic", root)
        assertEquals("3000", metadata(dump, "visitedNodes"))
        assertEquals("3000", metadata(dump, "emittedNodes"))
        assertEquals("false", metadata(dump, "truncated"))
        assertEquals("NONE", metadata(dump, "truncationReason"))
    }

    @Test fun productionSerializerReportsReachable3001stNode() {
        val root = FakeNode(children = List(TraversalBounds.MAX_NODES) { FakeNode() })
        val dump = AccessibilityTreeDumper.dumpNodes("synthetic", root)
        assertEquals("3000", metadata(dump, "visitedNodes"))
        assertEquals("3000", metadata(dump, "emittedNodes"))
        assertEquals("true", metadata(dump, "truncated"))
        assertEquals("MAX_NODES", metadata(dump, "truncationReason"))
    }


    @Test fun productionSerializerReportsUnavailableChildAsIncomplete() {
        val root = FakeNode(children = emptyList(), reportedChildCount = 1)
        val dump = AccessibilityTreeDumper.dumpNodes("synthetic", root)
        assertEquals("1", metadata(dump, "visitedNodes"))
        assertEquals("true", metadata(dump, "truncated"))
        assertEquals("CHILD_UNAVAILABLE", metadata(dump, "truncationReason"))
    }

    @Test fun serializedDescriptionIsRedactedWithoutLengthSideChannel() {
        val dump = AccessibilityTreeDumper.dumpNodes(
            "synthetic", FakeNode(contentDescription = "private conversation detail")
        )
        assertTrue(dump.contains("contentDescription=[REDACTED]"))
        assertFalse(dump.contains("private conversation detail"))
        assertFalse(dump.contains("contentDescriptionLength"))
    }
}
