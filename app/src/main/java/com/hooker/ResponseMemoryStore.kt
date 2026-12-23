package com.hooker

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

enum class TransferStatus { PENDING, SENT, FAILED, UNKNOWN }

/**
 * PENDING is usable while a workflow is actively preparing/submitting the transfer;
 * SENT is usable for later reply capture. FAILED and UNKNOWN are quarantined and must
 * never be used to continue an old workflow after a cross-store crash.
 */
val TransferStatus.permitsWorkflowUse: Boolean
    get() = this == TransferStatus.PENDING || this == TransferStatus.SENT

/**
 * Source-response eligibility is phase-aware. PENDING is safe only before dispatch;
 * after dispatch intent, only durable SENT evidence can authorize later workflow use.
 */
fun TransferStatus.permitsSourceUseIn(phase: WorkflowPhase): Boolean = when (this) {
    TransferStatus.PENDING -> phase in setOf(
        WorkflowPhase.WAITING_DESTINATION_COMPOSER,
        WorkflowPhase.VERIFYING_DESTINATION_ENTRY
    )
    TransferStatus.SENT -> phase in setOf(
        WorkflowPhase.SUBMITTING_DESTINATION,
        WorkflowPhase.VERIFYING_SUBMISSION,
        WorkflowPhase.FINDING_DESTINATION_REPLY,
        WorkflowPhase.DESTINATION_COPY_REQUESTED,
        WorkflowPhase.CAPTURING_DESTINATION
    )
    TransferStatus.FAILED, TransferStatus.UNKNOWN -> false
}

data class StoredResponse(
    val id: String,
    val workflowId: String,
    val executionId: String,
    val sourceApp: String,
    val capturedAtEpochMillis: Long,
    val exactText: String,
    val utf8ByteLength: Int,
    val sha256: String,
    val transferStatus: TransferStatus
)

/**
 * Small, app-private, crash-tolerant response journal.
 *
 * Each response is written to a temporary file, fsynced, then renamed into place.
 * Updating delivery state rewrites the same record atomically. No response text is
 * written to logs. The caller must pass the exact acquired text without normalization.
 */
class ResponseMemoryStore(private val directory: File) {
    companion object {
        private val LOCK = Any()
        private const val MAGIC = 0x484B5253 // HKRS
        private const val VERSION = 1
        private const val MAX_FIELD_BYTES = 64 * 1024 * 1024
        private const val EXTENSION = ".hkr"
    }

    fun save(
        workflowId: String,
        executionId: String,
        sourceApp: String,
        exactText: String,
        capturedAtEpochMillis: Long = System.currentTimeMillis()
    ): StoredResponse = synchronized(LOCK) {
        require(workflowId.isNotBlank()) { "workflowId must not be blank" }
        require(executionId.isNotBlank()) { "executionId must not be blank" }
        require(sourceApp.isNotBlank()) { "sourceApp must not be blank" }
        val bytes = exactText.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_FIELD_BYTES) { "Response exceeds storage limit" }
        val record = StoredResponse(
            id = UUID.randomUUID().toString(),
            workflowId = workflowId,
            executionId = executionId,
            sourceApp = sourceApp,
            capturedAtEpochMillis = capturedAtEpochMillis,
            exactText = exactText,
            utf8ByteLength = bytes.size,
            sha256 = sha256(bytes),
            transferStatus = TransferStatus.PENDING
        )
        writeAtomically(record)
        record
    }

    /**
     * Idempotent capture boundary: one response record per workflow/execution/source app.
     * A callback retry with identical bytes reuses the durable record; conflicting bytes
     * for the same capture identity are refused rather than silently creating a second record.
     */
    fun saveOrGet(
        workflowId: String,
        executionId: String,
        sourceApp: String,
        exactText: String,
        capturedAtEpochMillis: Long = System.currentTimeMillis()
    ): StoredResponse = synchronized(LOCK) {
        require(workflowId.isNotBlank()) { "workflowId must not be blank" }
        require(executionId.isNotBlank()) { "executionId must not be blank" }
        require(sourceApp.isNotBlank()) { "sourceApp must not be blank" }
        val digest = sha256(exactText.toByteArray(Charsets.UTF_8))
        val matches = list().filter {
            it.workflowId == workflowId && it.executionId == executionId && it.sourceApp == sourceApp
        }
        if (matches.size > 1) {
            throw IOException("Multiple response records already exist for this workflow capture identity")
        }
        val existing = matches.singleOrNull()
        if (existing != null) {
            if (existing.sha256 != digest || existing.exactText != exactText) {
                throw IOException("Conflicting response already exists for this workflow capture identity")
            }
            return@synchronized existing
        }
        save(workflowId, executionId, sourceApp, exactText, capturedAtEpochMillis)
    }

    /** Returns null only when the requested record does not exist. */
    fun get(id: String): StoredResponse? = synchronized(LOCK) {
        requireValidId(id)
        val file = recordFile(id)
        if (file.exists()) readRecord(file) else null
    }

    /**
     * Transfer status is monotonic at this boundary. A status may be written repeatedly,
     * PENDING may resolve to a known status or become UNKNOWN. FAILED may be promoted
     * to UNKNOWN if later evidence makes delivery uncertain. SENT and UNKNOWN are sticky
     * until a future explicit, evidence-bearing reconciliation API is introduced.
     */
    fun updateTransferStatus(id: String, status: TransferStatus): StoredResponse = synchronized(LOCK) {
        val current = get(id) ?: throw IOException("Response record not found")
        if (current.transferStatus == status) return@synchronized current
        val allowed = when (current.transferStatus) {
            TransferStatus.PENDING -> true
            TransferStatus.FAILED -> status == TransferStatus.UNKNOWN
            TransferStatus.SENT, TransferStatus.UNKNOWN -> false
        }
        if (!allowed) {
            throw IOException(
                "Refusing transfer status regression or implicit resolution: ${current.transferStatus} -> $status"
            )
        }
        val updated = current.copy(transferStatus = status)
        writeAtomically(updated)
        updated
    }

    /** Oldest first, so a caller can recover pending transfers after process death. */
    fun list(): List<StoredResponse> = synchronized(LOCK) {
        if (!directory.exists()) {
            emptyList()
        } else {
            directory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(EXTENSION) }
                ?.map { readRecord(it) }
                ?.sortedWith(compareBy<StoredResponse> { it.capturedAtEpochMillis }.thenBy { it.id })
                ?: emptyList()
        }
    }

    private fun writeAtomically(record: StoredResponse) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create response memory directory")
        }
        val target = recordFile(record.id)
        val temp = File(directory, ".${record.id}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { fileOutput ->
                DataOutputStream(BufferedOutputStream(fileOutput)).use { output ->
                    output.writeInt(MAGIC)
                    output.writeInt(VERSION)
                    output.writeString(record.id)
                    output.writeString(record.workflowId)
                    output.writeString(record.executionId)
                    output.writeString(record.sourceApp)
                    output.writeLong(record.capturedAtEpochMillis)
                    output.writeInt(record.utf8ByteLength)
                    output.writeString(record.sha256)
                    output.writeInt(record.transferStatus.ordinal)
                    output.writeString(record.exactText)
                    output.flush()
                    fileOutput.fd.sync()
                }
            }
            if (!temp.renameTo(target)) {
                throw IOException("Could not atomically publish response record")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun readRecord(file: File): StoredResponse {
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            if (input.readInt() != MAGIC) throw IOException("Invalid response record")
            if (input.readInt() != VERSION) throw IOException("Unsupported response record version")
            val id = input.readString()
            val workflowId = input.readString()
            val executionId = input.readString()
            val sourceApp = input.readString()
            val capturedAt = input.readLong()
            val byteLength = input.readInt()
            val digest = input.readString()
            val statusOrdinal = input.readInt()
            val text = input.readString()
            if (statusOrdinal !in TransferStatus.values().indices) {
                throw IOException("Invalid transfer status")
            }
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (byteLength != bytes.size || digest != sha256(bytes)) {
                throw IOException("Response integrity check failed")
            }
            if (id != file.name.removeSuffix(EXTENSION)) {
                throw IOException("Response record identity mismatch")
            }
            return StoredResponse(
                id, workflowId, executionId, sourceApp, capturedAt,
                text, byteLength, digest, TransferStatus.values()[statusOrdinal]
            )
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FIELD_BYTES) throw IOException("Stored field exceeds size limit")
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readString(): String {
        val length = readInt()
        if (length < 0 || length > MAX_FIELD_BYTES) throw IOException("Invalid stored field length")
        val bytes = ByteArray(length)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun recordFile(id: String): File = File(directory, "$id$EXTENSION")

    private fun requireValidId(id: String) {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) {
            "Invalid response id"
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
