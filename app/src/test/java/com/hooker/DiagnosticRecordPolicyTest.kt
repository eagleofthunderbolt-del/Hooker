package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticRecordPolicyTest {
    @Test fun retentionAcceptsRecordAtExactBudget() {
        val result = DiagnosticRecordPolicy.retentionDecision(90, 10, 100)
        assertTrue(result.shouldAppend)
        assertEquals(0L, result.droppedRecordIncrement)
    }

    @Test fun retentionRejectsOverflowWithoutDiscardingExistingEvidence() {
        val result = DiagnosticRecordPolicy.retentionDecision(91, 10, 100)
        assertFalse(result.shouldAppend)
        assertEquals(1L, result.droppedRecordIncrement)
    }

    @Test fun retentionRejectsEverySubsequentRecordAndCountsEachDrop() {
        val first = DiagnosticRecordPolicy.retentionDecision(100, 1, 100)
        val second = DiagnosticRecordPolicy.retentionDecision(100, 1, 100)
        assertEquals(1L, first.droppedRecordIncrement)
        assertEquals(1L, second.droppedRecordIncrement)
    }

    @Test fun nodeAndDepthLimitsAreExplicitBoundaries() {
        assertFalse(DiagnosticRecordPolicy.nodesLimitReached(1199, 1200))
        assertTrue(DiagnosticRecordPolicy.nodesLimitReached(1200, 1200))
        assertFalse(DiagnosticRecordPolicy.depthLimitReached(59, 60))
        assertTrue(DiagnosticRecordPolicy.depthLimitReached(60, 60))
    }

    @Test fun textEvidenceUsesUtf16CharacterCountAndUtf8ByteCountWithoutPersistingText() {
        val evidence = DiagnosticRecordPolicy.textEvidence("A😀")
        assertEquals(3, evidence.characterCount)
        assertEquals(5, evidence.utf8ByteCount)
        assertEquals(64, evidence.sha256.length)
        assertFalse(evidence.sha256.contains("A"))
    }

    @Test fun fingerprintsAreStableAndChangeWithContent() {
        val one = DiagnosticRecordPolicy.textEvidence("secret")
        val same = DiagnosticRecordPolicy.textEvidence("secret")
        val other = DiagnosticRecordPolicy.textEvidence("secreu")
        assertEquals(one.sha256, same.sha256)
        assertTrue(one.sha256 != other.sha256)
    }
}
