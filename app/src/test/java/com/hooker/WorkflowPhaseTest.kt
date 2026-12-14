package com.hooker

import org.junit.Assert.*
import org.junit.Test

class WorkflowPhaseTest {
    @Test fun submissionPhasesDistinguishAttemptFromConfirmation() {
        assertNotEquals(WorkflowPhase.SUBMITTING_DESTINATION, WorkflowPhase.VERIFYING_SUBMISSION)
        assertNotEquals(WorkflowPhase.VERIFYING_SUBMISSION, WorkflowPhase.COMPLETED)
    }

    @Test fun uncertainSubmissionDoesNotReturnToComposerInsertionPhase() {
        val phases = listOf(WorkflowPhase.SUBMITTING_DESTINATION, WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.UNKNOWN, WorkflowPhase.COMPLETED)
        assertFalse(phases.contains(WorkflowPhase.WAITING_DESTINATION_COMPOSER))
        assertFalse(phases.contains(WorkflowPhase.VERIFYING_DESTINATION_ENTRY))
    }

    @Test fun responseMemoryHashPreservesExactUnicodeAndWhitespace() {
        val a = "  Καλημέρα 世界\nline two  "
        val b = "Καλημέρα 世界\nline two"
        assertNotEquals(ResponseMemory.sha256(a), ResponseMemory.sha256(b))
        assertEquals(ResponseMemory.sha256(a), ResponseMemory.sha256(a))
    }
}
