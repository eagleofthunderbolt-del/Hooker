package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Test

class StructureDiagnosticPolicyTest {
    @Test
    fun lastThreeChildrenAreSelectedInOriginalOrder() {
        assertEquals(0, lastThreeDirectChildStartIndex(0))
        assertEquals(0, lastThreeDirectChildStartIndex(1))
        assertEquals(0, lastThreeDirectChildStartIndex(3))
        assertEquals(1, lastThreeDirectChildStartIndex(4))
        assertEquals(7, lastThreeDirectChildStartIndex(10))
    }

    @Test
    fun nearestNestedScrollableAncestorIsSelected() {
        assertEquals(
            "root/1/4",
            nearestScrollableAncestorPath(
                "root/1/4/2",
                listOf("root/1", "root/1/4", "root/3")
            )
        )
    }

    @Test
    fun unrelatedAndSiblingPathsHaveNoAncestor() {
        assertEquals(
            null,
            nearestScrollableAncestorPath("root/10/2", listOf("root/1", "root/3"))
        )
        assertEquals(
            null,
            nearestScrollableAncestorPath("root/1/2", listOf("root/1/2", "root/3"))
        )
    }

    @Test
    fun onlyStrictPathPrefixesCountAsAncestors() {
        assertEquals(
            "root/2",
            nearestScrollableAncestorPath("root/2/5", listOf("root", "root/2"))
        )
        assertEquals(
            "root",
            nearestScrollableAncestorPath("root/20/5", listOf("root", "root/2"))
        )
    }
}
