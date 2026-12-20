package com.hooker

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ResponseMemoryStoreTest {
    @Test fun persistsExactUnicodeWhitespaceAndMetadataAcrossStoreInstances() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val exact = "  Ask ChatGPT\n\n世界 🌍\tend  "
            val saved = ResponseMemoryStore(directory).save(
                workflowId = "workflow-1",
                executionId = "execution-9",
                sourceApp = "com.agogo.browser",
                exactText = exact,
                capturedAtEpochMillis = 1234L
            )

            val recovered = ResponseMemoryStore(directory).get(saved.id)
            assertNotNull(recovered)
            assertEquals(exact, recovered!!.exactText)
            assertEquals(exact.toByteArray(Charsets.UTF_8).size, recovered.utf8ByteLength)
            assertEquals(saved.sha256, recovered.sha256)
            assertEquals("workflow-1", recovered.workflowId)
            assertEquals("execution-9", recovered.executionId)
            assertEquals("com.agogo.browser", recovered.sourceApp)
            assertEquals(TransferStatus.PENDING, recovered.transferStatus)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun transferStatusCanBeUpdatedWithoutLosingResponse() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val saved = store.save("w", "e", "source.app", "payload")
            val updated = store.updateTransferStatus(saved.id, TransferStatus.SENT)
            assertEquals(TransferStatus.SENT, updated.transferStatus)
            assertEquals("payload", store.get(saved.id)!!.exactText)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun listsPendingResponsesForRecoveryInCaptureOrder() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val later = store.save("w", "e2", "app", "later", 20L)
            val earlier = store.save("w", "e1", "app", "earlier", 10L)
            assertEquals(listOf(earlier.id, later.id), store.list().map { it.id })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun rejectsBlankMetadataAndInvalidIds() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            try {
                store.save("", "e", "app", "text")
                fail("Expected blank workflow id to be rejected")
            } catch (_: IllegalArgumentException) { }
            try {
                store.get("../other")
                fail("Expected invalid id to be rejected")
            } catch (_: IllegalArgumentException) { }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun missingRecordReturnsNull() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            assertNull(ResponseMemoryStore(directory).get("00000000-0000-0000-0000-000000000000"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
