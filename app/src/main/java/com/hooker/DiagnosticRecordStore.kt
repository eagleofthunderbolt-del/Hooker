package com.hooker

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * File-backed JSONL persistence isolated from Android APIs so its real file
 * behavior can be exercised by local JVM tests.
 *
 * All instances use the same process lock. The lock covers append, export
 * snapshots, and clear so readers never observe a partially written line.
 */
internal class DiagnosticRecordStore(
    private val recordsFile: File,
    private val retentionFile: File,
    private val maxBytes: Long
) {
    internal data class RetentionState(val droppedRecords: Long = 0L, val reason: String = "NONE")
    internal data class Snapshot(
        val records: String,
        val recordCount: Int,
        val retention: RetentionState,
        val retentionStatus: String,
        val retentionMetadataStatus: String,
        val recordsReadStatus: String
    )
    internal sealed class AppendResult {
        object Appended : AppendResult()
        data class Dropped(val state: RetentionState) : AppendResult()
        data class Failed(val operation: String, val errorType: String) : AppendResult()
    }

    fun append(line: String): AppendResult = synchronized(STORAGE_LOCK) {
        val bytes = line.toByteArray(StandardCharsets.UTF_8).size + 1L
        val currentBytes = if (recordsFile.exists()) recordsFile.length() else 0L
        val decision = DiagnosticRecordPolicy.retentionDecision(currentBytes, bytes, maxBytes)
        if (!decision.shouldAppend) {
            val previous = readRetentionState()
            if (previous.reason == "RETENTION_METADATA_UNREADABLE") {
                return@synchronized AppendResult.Failed("RETENTION_METADATA_READ", "IOException")
            }
            val updated = previous.copy(
                droppedRecords = previous.droppedRecords + decision.droppedRecordIncrement,
                reason = "MAX_FILE_BYTES_REACHED; existing records preserved; subsequent records dropped"
            )
            return@synchronized if (writeRetentionState(updated)) AppendResult.Dropped(updated)
            else AppendResult.Failed("RETENTION_METADATA_WRITE", "IOException")
        }
        try {
            recordsFile.parentFile?.mkdirs()
            FileOutputStream(recordsFile, true).bufferedWriter(StandardCharsets.UTF_8).use {
                it.append(line)
                it.newLine()
            }
            AppendResult.Appended
        } catch (error: Exception) {
            val rolledBack = runCatching {
                if (recordsFile.exists()) {
                    check(recordsFile.isFile) { "Record path is not a regular file" }
                    RandomAccessFile(recordsFile, "rw").use { it.setLength(currentBytes) }
                }
            }.isSuccess
            AppendResult.Failed(
                if (rolledBack) "RECORD_APPEND" else "RECORD_APPEND_AND_ROLLBACK",
                error.javaClass.simpleName
            )
        }
    }

    fun snapshot(): Snapshot = synchronized(STORAGE_LOCK) {
        val state = readRetentionState()
        val status = if (state.reason == "RETENTION_METADATA_UNREADABLE") "ERROR_UNREADABLE" else "AVAILABLE"
        val recordsRead = if (!recordsFile.exists()) {
            Triple("", 0, "AVAILABLE")
        } else {
            runCatching {
                val content = recordsFile.readText(StandardCharsets.UTF_8)
                val completeLines = content.count { it == '\n' }
                val framingStatus = if (content.isNotEmpty() && !content.endsWith('\n')) {
                    "ERROR_INCOMPLETE_FINAL_LINE"
                } else {
                    "AVAILABLE"
                }
                Triple(content, completeLines, framingStatus)
            }.getOrElse { Triple("", -1, "ERROR_READ") }
        }
        Snapshot(
            records = recordsRead.first,
            recordCount = recordsRead.second,
            retention = state,
            retentionStatus = when {
                status != "AVAILABLE" -> "UNKNOWN_RETENTION_METADATA"
                recordsRead.third != "AVAILABLE" -> "UNKNOWN_RECORDS_READ"
                state.droppedRecords > 0L -> "INCOMPLETE_RECORDS_DROPPED"
                else -> "COMPLETE_WITHIN_CONFIGURED_LIMIT"
            },
            retentionMetadataStatus = status,
            recordsReadStatus = recordsRead.third
        )
    }

    fun clear() = synchronized(STORAGE_LOCK) {
        recordsFile.delete()
        retentionFile.delete()
        File(retentionFile.parentFile, retentionFile.name + ".tmp").delete()
    }

    fun recordCount(): Int = synchronized(STORAGE_LOCK) {
        if (!recordsFile.exists()) 0 else runCatching {
            recordsFile.readText(StandardCharsets.UTF_8).count { it == '\n' }
        }.getOrDefault(-1)
    }

    private fun readRetentionState(): RetentionState {
        if (!retentionFile.exists()) return RetentionState()
        return runCatching {
            val content = retentionFile.readText(StandardCharsets.UTF_8)
            val dropped = Regex("\\\"droppedRecords\\\"\\s*:\\s*(\\d+)").find(content)?.groupValues?.get(1)?.toLong()
                ?: error("Missing droppedRecords")
            val reason = Regex("\\\"reason\\\"\\s*:\\s*\\\"([^\\\"]*)\\\"").find(content)?.groupValues?.get(1) ?: "UNKNOWN"
            RetentionState(dropped, reason)
        }.getOrDefault(RetentionState(reason = "RETENTION_METADATA_UNREADABLE"))
    }

    private fun writeRetentionState(state: RetentionState): Boolean = runCatching {
        retentionFile.parentFile?.mkdirs()
        val temp = File(retentionFile.parentFile, retentionFile.name + ".tmp")
        val json = "{\"droppedRecords\":${state.droppedRecords},\"reason\":\"${state.reason}\",\"updatedAtEpochMs\":${System.currentTimeMillis()}}"
        temp.writeText(json, StandardCharsets.UTF_8)
        if (!temp.renameTo(retentionFile)) {
            temp.delete()
            false
        } else {
            true
        }
    }.getOrDefault(false)

    private companion object {
        val STORAGE_LOCK = Any()
    }
}