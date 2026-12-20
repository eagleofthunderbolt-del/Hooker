package com.hooker

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticRecordStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun appendPersistsExactUtf8JsonlAndSnapshotCountsRecords() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val store = DiagnosticRecordStore(records, File(directory, "retention.json"), 10_000)
        val line = """{"message":"A😀","captureIncomplete":false}"""

        assertTrue(store.append(line) is DiagnosticRecordStore.AppendResult.Appended)
        val snapshot = store.snapshot()
        assertEquals("$line\n", snapshot.records)
        assertEquals(1, snapshot.recordCount)
        assertEquals(1, store.recordCount())
    }

    @Test fun persistedEvidenceContainsFingerprintButNeverRawText() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val store = DiagnosticRecordStore(records, File(directory, "retention.json"), 10_000)
        val secret = "private conversation fragment"
        val evidence = DiagnosticRecordPolicy.textEvidence(secret)
        val line = """{"characterCount":${evidence.characterCount},"utf8ByteCount":${evidence.utf8ByteCount},"sha256":"${evidence.sha256}"}"""

        assertTrue(store.append(line) is DiagnosticRecordStore.AppendResult.Appended)
        val persisted = records.readText()
        assertFalse(persisted.contains(secret))
        assertTrue(persisted.contains(evidence.sha256))
    }

    @Test fun retentionPreservesExistingJsonlAndPersistsEveryDroppedRecord() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val retention = File(directory, "retention.json")
        val line = """{"n":1}"""
        val maxBytes = line.toByteArray(Charsets.UTF_8).size + 1L
        val firstStore = DiagnosticRecordStore(records, retention, maxBytes)
        assertTrue(firstStore.append(line) is DiagnosticRecordStore.AppendResult.Appended)
        assertTrue(firstStore.append("""{"n":2}""") is DiagnosticRecordStore.AppendResult.Dropped)

        val secondStore = DiagnosticRecordStore(records, retention, maxBytes)
        assertTrue(secondStore.append("""{"n":3}""") is DiagnosticRecordStore.AppendResult.Dropped)
        val snapshot = secondStore.snapshot()

        assertEquals("$line\n", snapshot.records)
        assertEquals(1, snapshot.recordCount)
        assertEquals(2L, snapshot.retention.droppedRecords)
        assertTrue(retention.readText().contains("\"droppedRecords\":2"))
        assertEquals("INCOMPLETE_RECORDS_DROPPED", snapshot.retentionStatus)
    }

    @Test fun retentionMetadataWriteFailureIsReturnedInsteadOfSilentlyAccepted() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val blockedParent = File(directory, "not-a-directory")
        blockedParent.writeText("blocks child creation")
        val retention = File(blockedParent, "retention.json")
        val store = DiagnosticRecordStore(records, retention, 0)

        val result = store.append("""{"dropped":true}""")
        assertTrue(result is DiagnosticRecordStore.AppendResult.Failed)
        assertEquals("RETENTION_METADATA_WRITE", (result as DiagnosticRecordStore.AppendResult.Failed).operation)
    }

    @Test fun concurrentAppendSnapshotAndClearNeverExposePartialJsonlLines() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val retention = File(directory, "retention.json")
        val stores = (0..2).map { DiagnosticRecordStore(records, retention, 1_000_000) }
        val executor = Executors.newFixedThreadPool(5)
        val start = CountDownLatch(1)
        val failures = java.util.Collections.synchronizedList(mutableListOf<Throwable>())

        val tasks = mutableListOf<java.util.concurrent.Future<*>>()
        for (worker in 0..1) {
            tasks += executor.submit {
                try {
                    start.await()
                    repeat(100) { sequence ->
                        val line = """{"worker":$worker,"seq":$sequence}"""
                        assertTrue(stores[worker].append(line) is DiagnosticRecordStore.AppendResult.Appended)
                    }
                } catch (error: Throwable) { failures += error }
            }
        }
        tasks += executor.submit {
            try {
                start.await()
                repeat(150) {
                    val text = stores[2].snapshot().records
                    if (text.isNotEmpty()) {
                        assertTrue("snapshot must end on a complete line", text.endsWith("\n"))
                        text.lineSequence().filter { it.isNotEmpty() }.forEach { line ->
                            assertTrue("partial or malformed line: $line", Regex("""\{"worker":\d+,"seq":\d+}""").matches(line))
                        }
                    }
                }
            } catch (error: Throwable) { failures += error }
        }
        tasks += executor.submit {
            try {
                start.await()
                repeat(25) { stores[2].clear() }
            } catch (error: Throwable) { failures += error }
        }

        start.countDown()
        tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        executor.shutdown()
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
        assertTrue("concurrent operation failed: $failures", failures.isEmpty())

        // The racing clear worker is not guaranteed to be the final operation.
        // Reset only after every worker has joined, then assert deterministic state.
        stores[2].clear()
        assertTrue(stores[0].append("""{"final":true}""") is DiagnosticRecordStore.AppendResult.Appended)
        assertEquals("""{"final":true}""" + "\n", stores[1].snapshot().records)
        assertEquals(1, stores[2].recordCount())
    }

    @Test fun corruptRetentionMetadataIsReportedAsUnavailable() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val retention = File(directory, "retention.json")
        retention.writeText("{not-json")
        val store = DiagnosticRecordStore(records, retention, 10_000)

        val snapshot = store.snapshot()
        assertEquals("ERROR_UNREADABLE", snapshot.retentionMetadataStatus)
        assertEquals("UNKNOWN_RETENTION_METADATA", snapshot.retentionStatus)
        assertEquals("RETENTION_METADATA_UNREADABLE", snapshot.retention.reason)
    }


    @Test fun failedAppendIsReportedWhenPartialWriteCannotBeRolledBack() {
        val directory = temporaryFolder.newFolder()
        val recordsDirectory = File(directory, "records.jsonl")
        assertTrue(recordsDirectory.mkdir())
        val store = DiagnosticRecordStore(recordsDirectory, File(directory, "retention.json"), 10_000)

        val result = store.append("""{"record":1}""")
        assertTrue(result is DiagnosticRecordStore.AppendResult.Failed)
        assertEquals("RECORD_APPEND_AND_ROLLBACK", (result as DiagnosticRecordStore.AppendResult.Failed).operation)
    }

    @Test fun unreadableJsonlIsNotMisreportedAsAnEmptyCapture() {
        val directory = temporaryFolder.newFolder()
        val recordsDirectory = File(directory, "records.jsonl")
        assertTrue(recordsDirectory.mkdir())
        val store = DiagnosticRecordStore(recordsDirectory, File(directory, "retention.json"), 10_000)

        val snapshot = store.snapshot()
        assertEquals("ERROR_READ", snapshot.recordsReadStatus)
        assertEquals(-1, snapshot.recordCount)
        assertEquals("UNKNOWN_RECORDS_READ", snapshot.retentionStatus)
    }

    @Test fun clearRemovesBothRecordsAndRetentionMetadata() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val retention = File(directory, "retention.json")
        val store = DiagnosticRecordStore(records, retention, 8)
        assertTrue(store.append("""{"n":1}""") is DiagnosticRecordStore.AppendResult.Appended)
        assertTrue(store.append("""{"n":2}""") is DiagnosticRecordStore.AppendResult.Dropped)
        assertTrue(records.exists())
        assertTrue(retention.exists())

        store.clear()

        assertFalse(records.exists())
        assertFalse(retention.exists())
        assertEquals(0, store.recordCount())
        assertEquals(0L, store.snapshot().retention.droppedRecords)
    }


    @Test fun unreadableRetentionMetadataIsNotSilentlyResetByAnotherDrop() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val retention = File(directory, "retention.json")
        val corruptContent = "{broken-retention-state"
        retention.writeText(corruptContent)
        val store = DiagnosticRecordStore(records, retention, 0)

        val result = store.append("""{"dropped":true}""")

        assertTrue(result is DiagnosticRecordStore.AppendResult.Failed)
        assertEquals("RETENTION_METADATA_READ", (result as DiagnosticRecordStore.AppendResult.Failed).operation)
        assertEquals(corruptContent, retention.readText())
    }


    @Test fun incompleteTrailingJsonlLineIsPreservedButNotCountedAsACompleteRecord() {
        val directory = temporaryFolder.newFolder()
        val records = File(directory, "records.jsonl")
        val partial = """{"eventType":"""
        records.writeText(partial)
        val store = DiagnosticRecordStore(records, File(directory, "retention.json"), 10_000)

        val snapshot = store.snapshot()

        assertEquals(partial, snapshot.records)
        assertEquals(0, snapshot.recordCount)
        assertEquals("ERROR_INCOMPLETE_FINAL_LINE", snapshot.recordsReadStatus)
    }

}
