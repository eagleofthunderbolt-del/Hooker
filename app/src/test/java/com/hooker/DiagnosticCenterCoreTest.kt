package com.hooker

import com.hooker.diagnostics.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class DiagnosticCenterCoreTest {
    @Test fun pauseResumePreservesSessionAndStopIsTerminal() {
        assertEquals(SessionState.PAUSED, SessionLifecycle.pause(SessionState.RECORDING))
        assertEquals(SessionState.RECORDING, SessionLifecycle.resume(SessionState.PAUSED))
        assertEquals(SessionState.STOPPED, SessionLifecycle.stop(SessionState.PAUSED))
        assertFails { SessionLifecycle.resume(SessionState.STOPPED) }
    }

    @Test fun retentionBudgetCountsEveryDroppedRecord() {
        val budget = EventFileBudget(10)
        assertTrue(budget.accept(6))
        assertFalse(budget.accept(5))
        assertFalse(budget.accept(1))
        assertEquals(6L, budget.acceptedBytes)
        assertEquals(2L, budget.droppedRecords)
    }

    @Test fun textMetricsDistinguishCharactersFromUtf8Bytes() {
        val metrics = TextMeasurement.measure("A🙂")
        assertEquals(3, metrics.characterCount)
        assertEquals(5, metrics.utf8ByteCount)
    }

    @Test fun redactionPolicyRequiresExplicitAuthorization() {
        assertNull(PrivacyPolicy.storedValue("private text", false))
        assertEquals("private text", PrivacyPolicy.storedValue("private text", true))
    }

    @Test fun incompleteResponseAndSubmissionNeverBecomePositive() {
        assertEquals(ObservationClass.UNKNOWN, EvidenceDecision.responseCompletion(true, true, false))
        assertEquals(ObservationClass.UNKNOWN, EvidenceDecision.responseCompletion(false, true, true))
        assertEquals(ObservationClass.UNKNOWN, EvidenceDecision.submissionVerified(true, true, false))
        assertEquals(ObservationClass.OBSERVED, EvidenceDecision.responseCompletion(true, true, true))
    }

    @Test fun sharedStorageLockSerializesConcurrentWriters() {
        val pool = Executors.newFixedThreadPool(8)
        val latch = CountDownLatch(8)
        val values = mutableListOf<Int>()
        repeat(8) { worker ->
            pool.execute {
                repeat(100) { index ->
                    synchronized(DiagnosticStorage.LOCK) { values.add(worker * 100 + index) }
                }
                latch.countDown()
            }
        }
        latch.await()
        pool.shutdown()
        assertEquals(800, values.size)
        assertEquals(800, values.toSet().size)
    }

    @Test fun zipEntriesAndSha256CanBeIndependentlyVerified() {
        val payload = "evidence".toByteArray()
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("events.jsonl"))
                zip.write(payload)
                zip.closeEntry()
            }
        }.toByteArray()
        var extracted: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "events.jsonl") extracted = zip.readBytes()
                zip.closeEntry()
            }
        }
        assertArrayEquals(payload, extracted)
        assertEquals(Integrity.sha256(payload),
            MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) })
    }

    private fun assertFails(block: () -> Unit) {
        try { block(); fail("Expected illegal state") } catch (_: IllegalArgumentException) { }
    }
}
