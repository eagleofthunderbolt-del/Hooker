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
        override val bounds: String = "[0,0,1,1]",
        private val onRecycle: () -> Unit = {}
    ) : DiagnosticNode {
        override val childCount: Int get() = reportedChildCount ?: children.size
        override fun childAt(index: Int): DiagnosticNode? = children.getOrNull(index)
        override fun recycle() = onRecycle()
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


    @Test fun unavailableChildMarksDumpIncompleteAndRecyclesRetrievedNodes() {
        var rootRecycles = 0
        var childRecycles = 0
        val child = FakeNode(onRecycle = { childRecycles++ })
        val root = FakeNode(
            children = listOf(child),
            reportedChildCount = 2,
            onRecycle = { rootRecycles++ }
        )
        val dump = AccessibilityTreeDumper.dumpNodes("synthetic", root)
        assertEquals("true", metadata(dump, "truncated"))
        assertEquals("CHILD_UNAVAILABLE", metadata(dump, "truncationReason"))
        assertTrue(dump.contains("node depth=1"))
        assertEquals(1, childRecycles)
        assertEquals(1, rootRecycles)
    }

    @Test fun serializedDescriptionIsRedactedWithoutLengthSideChannel() {
        val dump = AccessibilityTreeDumper.dumpNodes(
            "synthetic", FakeNode(contentDescription = "private conversation detail")
        )
        assertTrue(dump.contains("contentDescription=[REDACTED]"))
        assertFalse(dump.contains("private conversation detail"))
        assertFalse(dump.contains("contentDescriptionLength"))
    }

    private class WorkflowFakeNode(
        val children: List<WorkflowFakeNode> = emptyList(),
        private val reportedCount: Int = children.size,
        private val throwOnCount: Boolean = false,
        private val throwOnChild: Boolean = false,
        private val onRecycle: () -> Unit = {}
    ) {
        var recycleCount: Int = 0
        val childCount: Int
            get() {
                if (throwOnCount) error("childCount revoked")
                return reportedCount
            }
        fun childAt(index: Int): WorkflowFakeNode? {
            if (throwOnChild) error("getChild revoked")
            return children.getOrNull(index)
        }
        fun recycle() {
            recycleCount++
            onRecycle()
        }
    }

    @Test fun callbackCleanupAttemptsRemainingNodesAfterOrdinaryRecycleException() {
        val attempted = mutableListOf<String>()
        val nodes = listOf("first", "throws", "last")
        AccessibilityNodeCleanup.recycleAll(nodes) { node ->
            attempted += node
            if (node == "throws") throw IllegalStateException("recycle failed")
        }
        assertEquals(listOf("last", "throws", "first"), attempted)
    }

    @Test fun callbackCleanupRethrowsFatalFailureAfterAttemptingRemainingNodes() {
        val attempted = mutableListOf<String>()
        val fatal = AssertionError("fatal recycle failure")
        var observed: Throwable? = null
        try {
            AccessibilityNodeCleanup.recycleAll(listOf("first", "fatal", "last")) { node ->
                attempted += node
                if (node == "fatal") throw fatal
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === fatal)
        assertEquals(listOf("last", "fatal", "first"), attempted)
    }

    @Test fun activeWorkflowCollectorReportsUnavailableChildAndLeavesAdmittedNodesToCaller() {
        val sibling = WorkflowFakeNode()
        val root = WorkflowFakeNode(children = listOf(sibling), reportedCount = 2)
        val admitted = mutableListOf<WorkflowFakeNode>()
        val failure = AccessibilityWorkflowTraversal.collect(
            root, admitted, 0, { it.childCount }, { node, index -> node.childAt(index) }, { it.recycle() }
        )
        assertEquals("child unavailable at parent depth 0, index 1 (reported childCount=2)", failure)
        assertEquals(2, admitted.size)
        admitted.asReversed().forEach { it.recycle() }
        assertEquals(1, root.recycleCount)
        assertEquals(1, sibling.recycleCount)
    }

    @Test fun activeWorkflowCollectorLeavesNodeOwnedForCleanupWhenChildCountThrows() {
        val root = WorkflowFakeNode(throwOnCount = true)
        val admitted = mutableListOf<WorkflowFakeNode>()
        try {
            AccessibilityWorkflowTraversal.collect(
                root, admitted, 0, { it.childCount }, { node, index -> node.childAt(index) }, { it.recycle() }
            )
        } catch (_: IllegalStateException) {
            // Mirrors the event callback catch; its finally block owns admitted nodes.
        } finally {
            admitted.asReversed().forEach { it.recycle() }
        }
        assertEquals(1, root.recycleCount)
    }

    @Test fun activeWorkflowCollectorLeavesParentOwnedForCleanupWhenChildRetrievalThrows() {
        val root = WorkflowFakeNode(reportedCount = 1, throwOnChild = true)
        val admitted = mutableListOf<WorkflowFakeNode>()
        try {
            AccessibilityWorkflowTraversal.collect(
                root, admitted, 0, { it.childCount }, { node, index -> node.childAt(index) }, { it.recycle() }
            )
        } catch (_: IllegalStateException) {
            // Mirrors the event callback catch; its finally block owns admitted nodes.
        } finally {
            admitted.asReversed().forEach { it.recycle() }
        }
        assertEquals(1, root.recycleCount)
    }

    @Test fun activeWorkflowCollectorAcceptsDepth80AndRecyclesRejectedDepth81Node() {
        val admitted = mutableListOf<WorkflowFakeNode>()
        var rejectedRecycles = 0
        val rejected = WorkflowFakeNode(onRecycle = { rejectedRecycles++ })
        var root = WorkflowFakeNode(children = listOf(rejected))
        // Place the rejected child at depth 81, with the deepest admitted node at depth 80.
        repeat(AccessibilityTreeTraversalPolicy.MAX_DEPTH) {
            root = WorkflowFakeNode(children = listOf(root))
        }

        val failure = AccessibilityWorkflowTraversal.collect(
            root, admitted, 0, { it.childCount }, { parent, index -> parent.childAt(index) },
            { it.recycle() }
        )
        assertEquals("maximum depth 80 exceeded", failure)
        assertEquals(AccessibilityTreeTraversalPolicy.MAX_DEPTH + 1, admitted.size)
        assertEquals(1, rejectedRecycles)
        admitted.asReversed().forEach { it.recycle() }
        assertTrue(admitted.all { it.recycleCount == 1 })
    }

    @Test fun activeWorkflowCollectorAcceptsExactly3000AndRecyclesFirstRejectedNode() {
        val admitted = mutableListOf<WorkflowFakeNode>()
        var rejectedRecycles = 0
        val children = MutableList(AccessibilityTreeTraversalPolicy.MAX_NODES) { WorkflowFakeNode() }
        val rejected = WorkflowFakeNode(onRecycle = { rejectedRecycles++ })
        children[AccessibilityTreeTraversalPolicy.MAX_NODES - 1] = rejected
        val root = WorkflowFakeNode(children = children)

        val failure = AccessibilityWorkflowTraversal.collect(
            root, admitted, 0, { it.childCount }, { parent, index -> parent.childAt(index) },
            { it.recycle() }
        )
        assertEquals("maximum node count 3000 reached", failure)
        assertEquals(AccessibilityTreeTraversalPolicy.MAX_NODES, admitted.size)
        assertEquals(1, rejectedRecycles)
        admitted.asReversed().forEach { it.recycle() }
        assertTrue(admitted.all { it.recycleCount == 1 })
    }

    @Test fun callbackCleanupRethrowsFirstFatalAndSuppressesLaterFatalFailures() {
        val attempted = mutableListOf<String>()
        val fatalEncounteredFirst = AssertionError("first fatal during reverse cleanup")
        val fatalEncounteredLater = LinkageError("later fatal during reverse cleanup")
        var observed: Throwable? = null
        try {
            AccessibilityNodeCleanup.recycleAll(listOf("first", "fatal-one", "fatal-two", "last")) { node ->
                attempted += node
                when (node) {
                    // recycleAll walks in reverse order: fatal-two is encountered first.
                    "fatal-one" -> throw fatalEncounteredLater
                    "fatal-two" -> throw fatalEncounteredFirst
                }
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === fatalEncounteredFirst)
        assertEquals(listOf(fatalEncounteredLater), fatalEncounteredFirst.suppressed.toList())
        assertEquals(listOf("last", "fatal-two", "fatal-one", "first"), attempted)
    }

    @Test fun callbackCleanupAttachesFatalCleanupFailureToExistingPrimaryFailure() {
        val primary = AssertionError("original callback failure")
        val cleanupFatal = LinkageError("fatal recycle failure")
        AccessibilityNodeCleanup.recycleAll(listOf("first", "fatal", "last"), primary) { node ->
            if (node == "fatal") throw cleanupFatal
        }
        assertEquals(listOf(cleanupFatal), primary.suppressed.toList())
    }

    @Test fun callbackCleanupFatalFailureOutranksOrdinaryPrimaryException() {
        val primary = IllegalStateException("ordinary callback failure")
        val cleanupFatal = LinkageError("fatal recycle failure")
        var observed: Throwable? = null
        try {
            AccessibilityNodeCleanup.recycleAll(listOf("first", "fatal", "last"), primary) { node ->
                if (node == "fatal") throw cleanupFatal
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === cleanupFatal)
        assertEquals(listOf(primary), cleanupFatal.suppressed.toList())
    }

    @Test fun callbackCleanupDoesNotSelfSuppressRepeatedFatalInstance() {
        val attempted = mutableListOf<String>()
        val fatal = AssertionError("repeated fatal recycle failure")
        var observed: Throwable? = null
        try {
            AccessibilityNodeCleanup.recycleAll(listOf("first", "fatal-one", "fatal-two", "last")) { node ->
                attempted += node
                if (node == "fatal-one" || node == "fatal-two") throw fatal
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === fatal)
        assertTrue(fatal.suppressed.isEmpty())
        assertEquals(listOf("last", "fatal-two", "fatal-one", "first"), attempted)
    }

    @Test fun diagnosticsChildCleanupPreservesFatalTraversalFailure() {
        val primary = AssertionError("fatal child traversal")
        val cleanupFatal = LinkageError("fatal child recycle")
        var observed: Throwable? = null
        try {
            DiagnosticsNodeCleanup.withRecycled("child", {
                throw primary
            }) {
                throw cleanupFatal
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === primary)
        assertEquals(listOf(cleanupFatal), primary.suppressed.toList())
    }

    @Test fun diagnosticsChildCleanupPropagatesFatalRecycleFailureWithoutPrimary() {
        val cleanupFatal = LinkageError("fatal child recycle")
        var observed: Throwable? = null
        try {
            DiagnosticsNodeCleanup.withRecycled("child", { "completed" }) {
                throw cleanupFatal
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === cleanupFatal)
    }

    @Test fun diagnosticsChildCleanupIgnoresOrdinaryRecycleException() {
        DiagnosticsNodeCleanup.withRecycled("child", { "completed" }) {
            throw IllegalStateException("ordinary recycle exception")
        }
    }

    @Test fun diagnosticsFatalRecycleOutranksOrdinaryTraversalException() {
        val traversalException = IllegalStateException("ordinary child traversal failure")
        val cleanupFatal = LinkageError("fatal child recycle")
        var observed: Throwable? = null
        try {
            DiagnosticsNodeCleanup.withRecycled("child", {
                throw traversalException
            }) {
                throw cleanupFatal
            }
        } catch (error: Throwable) {
            observed = error
        }
        assertTrue(observed === cleanupFatal)
        assertEquals(listOf(traversalException), cleanupFatal.suppressed.toList())
    }
}