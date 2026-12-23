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

    @Test fun resetPreservesEveryPostDispatchDestinationPhaseAsUnknown() {
        val postDispatchPhases = listOf(
            WorkflowPhase.SUBMITTING_DESTINATION,
            WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.FINDING_DESTINATION_REPLY,
            WorkflowPhase.DESTINATION_COPY_REQUESTED,
            WorkflowPhase.CAPTURING_DESTINATION,
            WorkflowPhase.UNKNOWN
        )
        postDispatchPhases.forEachIndexed { index, phase ->
            val original = WorkflowSnapshot(
                phase = phase,
                sourcePackage = "source.app",
                destinationPackage = "destination.app",
                workflowId = "workflow-post-$index",
                executionId = "execution-post-$index",
                sourceResponseId = "response-post-$index"
            )
            val result = WorkflowResetPolicy.apply(original, 3000L + index)
            assertEquals("phase=$phase", WorkflowResetDisposition.PRESERVED_UNRESOLVED, result.disposition)
            assertEquals("phase=$phase", WorkflowPhase.UNKNOWN, result.snapshot.phase)
            assertEquals("phase=$phase", original.executionId, result.snapshot.executionId)
        }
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

    @Test fun dispatchRequiresCurrentPreDispatchSnapshotAndMatchingEpoch() {
        val current = WorkflowSnapshot(
            phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-dispatch",
            executionId = "execution-dispatch",
            sourceResponseId = "response-dispatch",
            resetEpoch = 4L
        )
        assertTrue(WorkflowSavePolicy.mayDispatch(current, current))
        assertFalse(WorkflowSavePolicy.mayDispatch(
            current, current.copy(resetEpoch = 3L)
        ))
        assertFalse(WorkflowSavePolicy.mayDispatch(
            current, current.copy(workflowId = "different-workflow")
        ))
        assertFalse(WorkflowSavePolicy.mayDispatch(
            current.copy(phase = WorkflowPhase.FAILED), current
        ))
    }

    @Test fun dispatchIsRefusedAfterResetQuarantinesExecution() {
        val reset = WorkflowSnapshot(
            phase = WorkflowPhase.UNKNOWN,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-dispatch",
            executionId = "execution-dispatch",
            sourceResponseId = "response-dispatch",
            resetEpoch = 5L,
            resetDisposition = WorkflowResetDisposition.PRESERVED_UNRESOLVED
        )
        val stalePreDispatch = reset.copy(
            phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
            resetEpoch = 4L,
            resetDisposition = WorkflowResetDisposition.NONE
        )
        assertFalse(WorkflowSavePolicy.mayDispatch(reset, stalePreDispatch))
    }

    @Test fun dispatchRequiresMatchingPackagesAndNoResetDisposition() {
        val current = WorkflowSnapshot(
            phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-dispatch",
            executionId = "execution-dispatch",
            sourceResponseId = "response-dispatch",
            resetEpoch = 4L
        )
        assertFalse(WorkflowSavePolicy.mayDispatch(
            current, current.copy(destinationPackage = "other.destination")
        ))
        assertFalse(WorkflowSavePolicy.mayDispatch(
            current.copy(resetDisposition = WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH),
            current
        ))
    }

    @Test fun abandonedPreDispatchWorkflowCannotBeRevivedBySameEpochSave() {
        val abandoned = WorkflowSnapshot(
            phase = WorkflowPhase.FAILED,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-abandoned",
            executionId = "execution-abandoned",
            sourceResponseId = "response-abandoned",
            resetEpoch = 7L,
            resetDisposition = WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH
        )
        assertFalse(WorkflowSavePolicy.maySave(
            abandoned,
            abandoned.copy(phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY)
        ))
    }

    @Test fun staleCallbackCannotOverwriteResetEpoch() {
        val reset = WorkflowSnapshot(
            phase = WorkflowPhase.UNKNOWN,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-reset",
            executionId = "execution-reset",
            sourceResponseId = "response-reset",
            resetEpoch = 2L,
            resetDisposition = WorkflowResetDisposition.PRESERVED_UNRESOLVED
        )
        val stale = reset.copy(phase = WorkflowPhase.VERIFYING_SUBMISSION, resetEpoch = 1L)
        assertFalse(WorkflowSavePolicy.maySave(reset, stale))
    }

    @Test fun ordinaryCallbackCannotClearUnresolvedResetOrChangeIdentity() {
        val reset = WorkflowSnapshot(
            phase = WorkflowPhase.UNKNOWN,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-reset",
            executionId = "execution-reset",
            sourceResponseId = "response-reset",
            resetEpoch = 2L,
            resetDisposition = WorkflowResetDisposition.PRESERVED_UNRESOLVED
        )
        assertFalse(WorkflowSavePolicy.maySave(reset, reset.copy(phase = WorkflowPhase.FAILED)))
        assertFalse(WorkflowSavePolicy.maySave(reset, reset.copy(executionId = "other-execution")))
        assertTrue(WorkflowSavePolicy.maySave(reset, reset.copy(failureReason = "additional diagnostic")))
    }

    @Test fun newExecutionCannotReplaceUnresolvedReset() {
        val reset = WorkflowSnapshot(
            phase = WorkflowPhase.UNKNOWN,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-reset",
            executionId = "execution-reset",
            resetDisposition = WorkflowResetDisposition.PRESERVED_UNRESOLVED
        )
        val next = WorkflowSnapshot(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-next",
            executionId = "execution-next"
        )
        assertFalse(WorkflowSavePolicy.maySave(reset, next))
    }

    @Test fun newWorkflowStartRequiresValidFreshIdentityAndEndpoints() {
        val incoming = WorkflowSnapshot(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-new",
            executionId = "execution-new"
        )
        assertTrue(WorkflowSavePolicy.mayStartNewWorkflow(null, incoming))
        assertFalse(WorkflowSavePolicy.mayStartNewWorkflow(null, incoming.copy(sourcePackage = "")))
        assertFalse(WorkflowSavePolicy.mayStartNewWorkflow(null, incoming.copy(destinationPackage = "source.app")))
        assertFalse(WorkflowSavePolicy.mayStartNewWorkflow(null, incoming.copy(sourceResponseId = "already-captured")))
        val malformedTerminal = incoming.copy(
            phase = WorkflowPhase.FAILED,
            workflowId = "",
            executionId = "old-execution"
        )
        assertFalse(WorkflowSavePolicy.mayStartNewWorkflow(malformedTerminal, incoming))
    }

    @Test fun newWorkflowStartOnlyReplacesValidTerminalWorkflow() {
        val terminal = WorkflowSnapshot(
            phase = WorkflowPhase.FAILED,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-old",
            executionId = "execution-old",
            resetEpoch = 3L,
            resetDisposition = WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH
        )
        val next = WorkflowSnapshot(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-next",
            executionId = "execution-next"
        )
        assertTrue(WorkflowSavePolicy.mayStartNewWorkflow(terminal, next))
        assertFalse(WorkflowSavePolicy.mayStartNewWorkflow(
            terminal.copy(phase = WorkflowPhase.UNKNOWN), next
        ))
        assertFalse(WorkflowSavePolicy.mayStartNewWorkflow(
            terminal.copy(phase = WorkflowPhase.FINDING_SOURCE_LATEST), next
        ))
    }

    @Test fun ordinarySaveCannotReplaceTerminalWorkflowIdentity() {
        val terminal = WorkflowSnapshot(
            phase = WorkflowPhase.FAILED,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-old",
            executionId = "execution-old",
            resetEpoch = 3L,
            resetDisposition = WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH
        )
        val next = WorkflowSnapshot(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-next",
            executionId = "execution-next"
        )
        assertFalse(WorkflowSavePolicy.maySave(terminal, next))
    }

    @Test fun unknownWorkflowCannotBeRevivedBySameExecutionCallback() {
        val unknown = WorkflowSnapshot(
            phase = WorkflowPhase.UNKNOWN,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-unknown",
            executionId = "execution-unknown",
            sourceResponseId = "response-unknown",
            resetEpoch = 2L
        )
        assertFalse(WorkflowSavePolicy.maySave(
            unknown,
            unknown.copy(phase = WorkflowPhase.VERIFYING_SUBMISSION)
        ))
        assertFalse(WorkflowSavePolicy.maySave(
            unknown,
            unknown.copy(phase = WorkflowPhase.FAILED)
        ))
        assertTrue(WorkflowSavePolicy.maySave(
            unknown,
            unknown.copy(failureReason = "more diagnostic detail")
        ))
    }

    @Test fun postDispatchUncertaintyClassificationCoversAllSixPhasesOnly() {
        val unresolved = listOf(
            WorkflowPhase.SUBMITTING_DESTINATION,
            WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.FINDING_DESTINATION_REPLY,
            WorkflowPhase.DESTINATION_COPY_REQUESTED,
            WorkflowPhase.CAPTURING_DESTINATION,
            WorkflowPhase.UNKNOWN
        )
        unresolved.forEach { assertTrue("phase=$it", it.isPostDispatchUnresolved) }
        listOf(
            WorkflowPhase.IDLE,
            WorkflowPhase.FINDING_SOURCE_LATEST,
            WorkflowPhase.SOURCE_COPY_REQUESTED,
            WorkflowPhase.CAPTURING_SOURCE,
            WorkflowPhase.WAITING_DESTINATION_COMPOSER,
            WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
            WorkflowPhase.COMPLETED,
            WorkflowPhase.FAILED
        ).forEach { assertFalse("phase=$it", it.isPostDispatchUnresolved) }
    }

    @Test fun stalePriorWorkflowCannotReplaceNewPreDispatchExecution() {
        val current = WorkflowSnapshot(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-new",
            executionId = "execution-new"
        )
        val staleCallback = WorkflowSnapshot(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            sourcePackage = "source.app",
            destinationPackage = "destination.app",
            workflowId = "workflow-old",
            executionId = "execution-old"
        )
        assertFalse(WorkflowSavePolicy.maySave(current, staleCallback))
        assertFalse(WorkflowSavePolicy.maySave(current, current.copy(executionId = "other-execution")))
        assertFalse(WorkflowSavePolicy.maySave(current, current.copy(sourcePackage = "other.source")))
        assertFalse(WorkflowSavePolicy.maySave(current, current.copy(destinationPackage = "other.destination")))
        assertFalse(WorkflowSavePolicy.maySave(current.copy(phase = WorkflowPhase.FAILED), current.copy(
            phase = WorkflowPhase.FINDING_SOURCE_LATEST,
            workflowId = "workflow-next",
            executionId = "execution-next"
        )))
    }

    @Test fun newExecutionCannotReplaceAnyPostDispatchPhase() {
        val postDispatchPhases = listOf(
            WorkflowPhase.SUBMITTING_DESTINATION,
            WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.FINDING_DESTINATION_REPLY,
            WorkflowPhase.DESTINATION_COPY_REQUESTED,
            WorkflowPhase.CAPTURING_DESTINATION,
            WorkflowPhase.UNKNOWN
        )
        postDispatchPhases.forEach { phase ->
            val current = WorkflowSnapshot(
                phase = phase,
                sourcePackage = "source.app",
                destinationPackage = "destination.app",
                workflowId = "workflow-existing",
                executionId = "execution-existing",
                sourceResponseId = "response-existing"
            )
            val next = WorkflowSnapshot(
                phase = WorkflowPhase.FINDING_SOURCE_LATEST,
                sourcePackage = "source.app",
                destinationPackage = "destination.app",
                workflowId = "workflow-next",
                executionId = "execution-next"
            )
            assertFalse("phase=$phase", WorkflowSavePolicy.maySave(current, next))
        }
    }


    @Test fun accessibilityTraversalRejectsDepthBeyondConfiguredBound() {
        assertTrue(AccessibilityTreeTraversalPolicy.mayVisit(0, 0))
        assertTrue(AccessibilityTreeTraversalPolicy.mayVisit(80, 2999))
        assertFalse(AccessibilityTreeTraversalPolicy.mayVisit(81, 0))
        assertFalse(AccessibilityTreeTraversalPolicy.mayVisit(-1, 0))
    }

    @Test fun accessibilityTraversalRejectsNodeBeyondConfiguredBound() {
        assertTrue(AccessibilityTreeTraversalPolicy.mayVisit(20, 2999))
        assertFalse(AccessibilityTreeTraversalPolicy.mayVisit(20, 3000))
        assertFalse(AccessibilityTreeTraversalPolicy.mayVisit(20, -1))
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
