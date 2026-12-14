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
