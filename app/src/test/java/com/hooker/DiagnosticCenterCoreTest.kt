package com.hooker

import com.hooker.diagnostics.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.io.ByteArrayOutputStream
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

    @Test fun stoppedSessionOnlyCanBeClearedAndCaptureRequiresRecording() {
        assertTrue(SessionAccessPolicy.canCapture(SessionState.RECORDING))
        assertFalse(SessionAccessPolicy.canCapture(SessionState.PAUSED))
        assertFalse(SessionAccessPolicy.canClear(SessionState.RECORDING))
        assertFalse(SessionAccessPolicy.canClear(SessionState.PAUSED))
        assertTrue(SessionAccessPolicy.canClear(SessionState.STOPPED))
        assertTrue(SessionAccessPolicy.canClear(SessionState.LIMIT_REACHED))
        assertFails { SessionLifecycle.resume(SessionState.LIMIT_REACHED) }
    }

    @Test fun sessionDirectoriesAreIsolatedByImmutableSessionIds() {
        val root = Files.createTempDirectory("hooker-session-test").toFile()
        val first = SessionDirectoryIdentity.resolve(root, UUID.randomUUID().toString())
        val second = SessionDirectoryIdentity.resolve(root, UUID.randomUUID().toString())
        assertNotEquals(first.absolutePath, second.absolutePath)
        first.mkdirs(); second.mkdirs()
        File(first, "marker").writeText("first")
        assertFalse(File(second, "marker").exists())
        root.deleteRecursively()
    }

    @Test fun interruptedExportDiscardsPartialArchive() {
        val result = ExportTransaction().build { output ->
            output.write("partial zip bytes".toByteArray())
            throw IOException("simulated storage failure")
        }
        assertFalse(result.completed)
        assertEquals(0, result.bytes.size)
        assertTrue(result.error!!.contains("simulated storage failure"))
    }

    @Test fun retentionBudgetCountsEveryDroppedRecord() {
        val budget = EventFileBudget(10L)
        assertTrue("first record should fit", budget.accept(6L))
        assertFalse("second record should exceed the limit", budget.accept(5L))
        assertTrue("remaining capacity should still accept four bytes", budget.accept(4L))
        assertFalse("record beyond the full budget should be counted as dropped", budget.accept(1L))
        assertEquals(10L, budget.acceptedBytes)
        assertEquals(2L, budget.droppedRecords)
    }

    @Test fun traversalLimitsExposeNodeAndDepthTruncation() {
        val nodeLimit = TraversalLimitTracker(2, 10)
        assertTrue(nodeLimit.enter(0))
        assertTrue(nodeLimit.enter(1))
        assertFalse(nodeLimit.enter(2))
        assertTrue(nodeLimit.nodesTruncated)
        val depthLimit = TraversalLimitTracker(20, 1)
        assertTrue(depthLimit.enter(0))
        assertFalse(depthLimit.enter(2))
        assertTrue(depthLimit.depthTruncated)
    }

    @Test fun textMetricsDistinguishCharactersFromUtf8Bytes() {
        val metrics = TextMeasurement.measure("A🙂")
        assertEquals(3, metrics.characterCount)
        assertEquals(5, metrics.utf8ByteCount)
    }

    @Test fun redactionPolicyRequiresExplicitAuthorization() {
        assertNull(PrivacyPolicy.storedValue("private text", false))
        assertEquals("private text", PrivacyPolicy.storedValue("private text", true))
        assertNull(PrivacyPolicy.storedValue("password123", true, forceRedact = true))
    }

    @Test fun incompleteResponseAndSubmissionNeverBecomePositive() {
        assertEquals(ObservationClass.UNKNOWN, EvidenceDecision.responseCompletion(true, true, false))
        assertEquals(ObservationClass.UNKNOWN, EvidenceDecision.responseCompletion(false, true, true))
        assertEquals(ObservationClass.UNKNOWN, EvidenceDecision.submissionVerified(true, true, false))
        assertEquals(ObservationClass.OBSERVED, EvidenceDecision.responseCompletion(true, true, true))
    }

    @Test fun sharedStorageLockPreservesEventSequenceAndTimestampOrder() {
        val pool = Executors.newFixedThreadPool(8)
        val latch = CountDownLatch(8)
        val sequences = mutableListOf<Long>()
        val timestamps = mutableListOf<Long>()
        var next = 0L
        repeat(8) { worker ->
            pool.execute {
                repeat(100) {
                    synchronized(DiagnosticStorage.LOCK) {
                        sequences += next++
                        timestamps += System.nanoTime()
                    }
                }
                latch.countDown()
            }
        }
        latch.await()
        pool.shutdown()
        assertEquals((0L until 800L).toList(), sequences)
        assertEquals(timestamps.sorted(), timestamps)
    }

    @Test fun zipInventoryAndManifestHashesAreIndependentlyVerifiable() {
        val payload = "evidence".toByteArray()
        val manifest = """{"schemaVersion":1}""".toByteArray()
        val manifestHash = Integrity.sha256(manifest)
        val sidecar = "$manifestHash  manifest.json\n".toByteArray()
        val entries = linkedMapOf(
            "events.jsonl" to payload,
            "manifest.json" to manifest,
            "manifest.sha256" to sidecar
        )
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
        }.toByteArray()
        val extracted = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                extracted[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        val errors = ArchiveIntegrityVerifier.verify(extracted, manifest, manifestHash,
            listOf(ManifestFile("events.jsonl", payload.size.toLong(), Integrity.sha256(payload))))
        assertTrue(errors.toString(), errors.isEmpty())
        val damaged = extracted.toMutableMap()
        damaged["events.jsonl"] = "tampered".toByteArray()
        assertTrue(ArchiveIntegrityVerifier.verify(damaged, manifest, manifestHash,
            listOf(ManifestFile("events.jsonl", payload.size.toLong(), Integrity.sha256(payload)))).isNotEmpty())
        val damagedSidecar = extracted.toMutableMap()
        damagedSidecar["manifest.sha256"] = "wrong  manifest.json".toByteArray()
        assertTrue(ArchiveIntegrityVerifier.verify(damagedSidecar, manifest, manifestHash,
            listOf(ManifestFile("events.jsonl", payload.size.toLong(), Integrity.sha256(payload)))).isNotEmpty())
    }

    @Test fun eventJournalVerifierChecksSequenceAndTimestampContinuity() {
        val valid = """{"sequence":0,"capturedAtElapsedRealtimeMs":10,"eventTimeUptimeMs":8}
{"sequence":1,"capturedAtElapsedRealtimeMs":11,"eventTimeUptimeMs":9}"""
        assertTrue(EventJournalOrderVerifier.verify(valid).isEmpty())
        val invalid = """{"sequence":1,"capturedAtElapsedRealtimeMs":9,"eventTimeUptimeMs":7}
{"sequence":1,"capturedAtElapsedRealtimeMs":8,"eventTimeUptimeMs":6}"""
        assertTrue(EventJournalOrderVerifier.verify(invalid).isNotEmpty())
        assertTrue(EventJournalOrderVerifier.verify("""{"sequence":0""").isNotEmpty())
    }

    @Test fun interruptedOrMissingArchiveEntryIsRejected() {
        val payload = "evidence".toByteArray()
        val manifest = "{}".toByteArray()
        val entries = mapOf("manifest.json" to manifest, "manifest.sha256" to Integrity.sha256(manifest).toByteArray())
        val errors = ArchiveIntegrityVerifier.verify(entries, manifest, Integrity.sha256(manifest),
            listOf(ManifestFile("events.jsonl", payload.size.toLong(), Integrity.sha256(payload))))
        assertTrue(errors.isNotEmpty())
    }

    private fun assertFails(block: () -> Unit) {
        try { block(); fail("Expected illegal state") } catch (_: IllegalArgumentException) { }
    }
}
