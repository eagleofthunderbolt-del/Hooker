package com.hooker

import org.junit.Assert.*
import java.nio.file.Files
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

    @Test fun resetAbandonsPreDispatchAndRetainsExecutionIdentity() {
        val original = WorkflowSnapshot(
            phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-1",
            executionId = "execution-1",
            sourceResponseId = "response-1"
        )
        val result = WorkflowResetPolicy.apply(original, 1234L)
        assertEquals(WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH, result.disposition)
        assertEquals(WorkflowPhase.FAILED, result.snapshot.phase)
        assertEquals("workflow-1", result.snapshot.workflowId)
        assertEquals("execution-1", result.snapshot.executionId)
        assertEquals("response-1", result.snapshot.sourceResponseId)
        assertEquals(1L, result.snapshot.resetEpoch)
    }

    @Test fun resetPreservesCommittedIntentWithoutAcknowledgementAsUnknown() {
        val original = WorkflowSnapshot(
            phase = WorkflowPhase.SUBMITTING_DESTINATION,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-2",
            executionId = "execution-2",
            sourceResponseId = "response-2"
        )
        val result = WorkflowResetPolicy.apply(original, 2345L)
        assertEquals(WorkflowResetDisposition.PRESERVED_UNRESOLVED, result.disposition)
        assertEquals(WorkflowPhase.UNKNOWN, result.snapshot.phase)
        assertEquals("workflow-2", result.snapshot.workflowId)
        assertEquals("execution-2", result.snapshot.executionId)
        assertEquals("response-2", result.snapshot.sourceResponseId)
        assertTrue(result.snapshot.failureReason.contains("unresolved"))
    }

    @Test fun resetPreservesVerifyingSubmissionAsUnknown() {
        val original = WorkflowSnapshot(
            phase = WorkflowPhase.VERIFYING_SUBMISSION,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-3",
            executionId = "execution-3"
        )
        val result = WorkflowResetPolicy.apply(original, 3456L)
        assertEquals(WorkflowResetDisposition.PRESERVED_UNRESOLVED, result.disposition)
        assertEquals(WorkflowPhase.UNKNOWN, result.snapshot.phase)
        assertEquals("execution-3", result.snapshot.executionId)
    }

    @Test fun repeatedResetAdvancesEpochWithoutErasingUnresolvedIdentity() {
        val original = WorkflowSnapshot(
            phase = WorkflowPhase.UNKNOWN,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-4",
            executionId = "execution-4",
            resetEpoch = 4L
        )
        val first = WorkflowResetPolicy.apply(original, 4567L).snapshot
        val second = WorkflowResetPolicy.apply(first, 5678L).snapshot
        assertEquals(5L, first.resetEpoch)
        assertEquals(6L, second.resetEpoch)
        assertEquals("workflow-4", second.workflowId)
        assertEquals("execution-4", second.executionId)
        assertEquals(WorkflowResetDisposition.PRESERVED_UNRESOLVED, second.resetDisposition)
    }

    @Test fun resetRetainsTerminalStateRatherThanErasingItsIdentity() {
        val original = WorkflowSnapshot(
            phase = WorkflowPhase.COMPLETED,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-5",
            executionId = "execution-5"
        )
        val result = WorkflowResetPolicy.apply(original, 6789L)
        assertEquals(WorkflowResetDisposition.TERMINAL_STATE_RETAINED, result.disposition)
        assertEquals(WorkflowPhase.COMPLETED, result.snapshot.phase)
        assertEquals("execution-5", result.snapshot.executionId)
    }

    @Test fun responseMemoryStorePreservesExactUnicodeAndWhitespace() {
        val directory = Files.createTempDirectory("hooker-workflow-memory").toFile()
        try {
            val a = "  Καλημέρα 世界\nline two  "
            val b = "Καλημέρα 世界\nline two"
            val store = ResponseMemoryStore(directory)
            val saved = store.save("workflow", "execution", "source.app", a)
            val restored = store.get(saved.id)
            assertNotNull(restored)
            assertEquals(a, restored!!.exactText)
            assertNotEquals(a, b)
            assertEquals(a.toByteArray(Charsets.UTF_8).size, restored.utf8ByteLength)
        } finally {
            directory.deleteRecursively()
        }
    }
}
