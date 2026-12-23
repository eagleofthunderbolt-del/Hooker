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

    @Test fun saveOrGetReusesIdenticalCaptureForSameExecutionAndEndpoint() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val first = store.saveOrGet("workflow", "execution", "source.app", "exact payload", 10L)
            val retry = store.saveOrGet("workflow", "execution", "source.app", "exact payload", 20L)
            assertEquals(first.id, retry.id)
            assertEquals(1, store.list().size)
            assertEquals(10L, retry.capturedAtEpochMillis)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun concurrentIdenticalCaptureRetriesCreateExactlyOneRecord() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val workers = 12
            val start = java.util.concurrent.CountDownLatch(1)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(workers)
            try {
                val futures = (0 until workers).map {
                    pool.submit<StoredResponse> {
                        start.await()
                        ResponseMemoryStore(directory).saveOrGet(
                            "workflow-concurrent", "execution-concurrent", "source.app", "same exact payload"
                        )
                    }
                }
                start.countDown()
                val records = futures.map { it.get() }
                assertEquals(1, records.map { it.id }.distinct().size)
                assertEquals(1, ResponseMemoryStore(directory).list().size)
            } finally {
                pool.shutdownNow()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun saveOrGetRejectsConflictingCaptureForSameExecutionAndEndpoint() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            store.saveOrGet("workflow", "execution", "source.app", "first payload")
            try {
                store.saveOrGet("workflow", "execution", "source.app", "different payload")
                fail("Expected conflicting capture to be rejected")
            } catch (_: java.io.IOException) { }
            assertEquals(1, store.list().size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun samePayloadFromDifferentEndpointRemainsDistinct() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val source = store.saveOrGet("workflow", "execution", "source.app", "same")
            val destination = store.saveOrGet("workflow", "execution", "destination.app", "same")
            assertNotEquals(source.id, destination.id)
            assertEquals(2, store.list().size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun idempotentRetryDoesNotUnquarantineExistingResponse() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val first = store.saveOrGet("workflow", "execution", "source.app", "payload")
            store.updateTransferStatus(first.id, TransferStatus.FAILED)
            val retry = store.saveOrGet("workflow", "execution", "source.app", "payload")
            assertEquals(first.id, retry.id)
            assertEquals(TransferStatus.FAILED, retry.transferStatus)
            assertFalse(retry.transferStatus.permitsWorkflowUse)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun sourceResponseEligibilityIsPhaseSpecific() {
        assertTrue(TransferStatus.PENDING.permitsSourceUseIn(WorkflowPhase.WAITING_DESTINATION_COMPOSER))
        assertTrue(TransferStatus.PENDING.permitsSourceUseIn(WorkflowPhase.VERIFYING_DESTINATION_ENTRY))
        assertFalse(TransferStatus.PENDING.permitsSourceUseIn(WorkflowPhase.SUBMITTING_DESTINATION))
        assertFalse(TransferStatus.PENDING.permitsSourceUseIn(WorkflowPhase.VERIFYING_SUBMISSION))
        assertFalse(TransferStatus.PENDING.permitsSourceUseIn(WorkflowPhase.FINDING_DESTINATION_REPLY))

        assertFalse(TransferStatus.SENT.permitsSourceUseIn(WorkflowPhase.VERIFYING_DESTINATION_ENTRY))
        assertTrue(TransferStatus.SENT.permitsSourceUseIn(WorkflowPhase.SUBMITTING_DESTINATION))
        assertTrue(TransferStatus.SENT.permitsSourceUseIn(WorkflowPhase.FINDING_DESTINATION_REPLY))
        assertFalse(TransferStatus.FAILED.permitsSourceUseIn(WorkflowPhase.WAITING_DESTINATION_COMPOSER))
        assertFalse(TransferStatus.UNKNOWN.permitsSourceUseIn(WorkflowPhase.FINDING_DESTINATION_REPLY))
    }

    @Test fun onlyPendingOrSentResponsesMayBeUsedByAnActiveWorkflow() {
        assertTrue(TransferStatus.PENDING.permitsWorkflowUse)
        assertTrue(TransferStatus.SENT.permitsWorkflowUse)
        assertFalse(TransferStatus.FAILED.permitsWorkflowUse)
        assertFalse(TransferStatus.UNKNOWN.permitsWorkflowUse)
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

    @Test fun terminalSentStatusCannotBeDowngradedByDelayedCallback() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val saved = store.save("w", "e", "source.app", "payload")
            val sent = store.updateTransferStatus(saved.id, TransferStatus.SENT)
            assertEquals(TransferStatus.SENT, sent.transferStatus)
            try {
                store.updateTransferStatus(saved.id, TransferStatus.UNKNOWN)
                fail("Expected SENT status to remain terminal")
            } catch (_: java.io.IOException) { }
            try {
                store.updateTransferStatus(saved.id, TransferStatus.FAILED)
                fail("Expected delayed failure callback to be rejected")
            } catch (_: java.io.IOException) { }
            assertEquals(TransferStatus.SENT, store.get(saved.id)!!.transferStatus)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun failedStatusCanOnlyBePromotedToUnknownWhenLaterEvidenceIsUncertain() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val saved = store.save("w", "e", "source.app", "payload")
            val failed = store.updateTransferStatus(saved.id, TransferStatus.FAILED)
            assertEquals(TransferStatus.FAILED, failed.transferStatus)
            val uncertain = store.updateTransferStatus(saved.id, TransferStatus.UNKNOWN)
            assertEquals(TransferStatus.UNKNOWN, uncertain.transferStatus)
            try {
                store.updateTransferStatus(saved.id, TransferStatus.FAILED)
                fail("Expected UNKNOWN not to be downgraded after conservative promotion")
            } catch (_: java.io.IOException) { }
            assertEquals(TransferStatus.UNKNOWN, store.get(saved.id)!!.transferStatus)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun concurrentFailedAndUnknownUpdatesConvergeToUnknown() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val saved = store.save("w", "e", "source.app", "payload")
            val start = java.util.concurrent.CountDownLatch(1)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val failed = pool.submit {
                    start.await()
                    runCatching {
                        ResponseMemoryStore(directory).updateTransferStatus(saved.id, TransferStatus.FAILED)
                    }
                }
                val unknown = pool.submit {
                    start.await()
                    runCatching {
                        ResponseMemoryStore(directory).updateTransferStatus(saved.id, TransferStatus.UNKNOWN)
                    }
                }
                start.countDown()
                failed.get()
                unknown.get()
                assertEquals(TransferStatus.UNKNOWN, store.get(saved.id)!!.transferStatus)
            } finally {
                pool.shutdownNow()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun unknownStatusCannotBeOverwrittenByDelayedCallbackOrImplicitResolution() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val saved = store.save("w", "e", "source.app", "payload")
            val unknown = store.updateTransferStatus(saved.id, TransferStatus.UNKNOWN)
            assertEquals(TransferStatus.UNKNOWN, unknown.transferStatus)
            for (lateStatus in listOf(TransferStatus.FAILED, TransferStatus.SENT, TransferStatus.PENDING)) {
                try {
                    store.updateTransferStatus(saved.id, lateStatus)
                    fail("Expected UNKNOWN -> $lateStatus to be rejected")
                } catch (_: java.io.IOException) { }
            }
            assertEquals(TransferStatus.UNKNOWN, store.get(saved.id)!!.transferStatus)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun terminalStatusRewriteIsIdempotent() {
        val directory = Files.createTempDirectory("hooker-memory").toFile()
        try {
            val store = ResponseMemoryStore(directory)
            val saved = store.save("w", "e", "source.app", "payload")
            val failed = store.updateTransferStatus(saved.id, TransferStatus.FAILED)
            val retry = store.updateTransferStatus(saved.id, TransferStatus.FAILED)
            assertEquals(failed, retry)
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
