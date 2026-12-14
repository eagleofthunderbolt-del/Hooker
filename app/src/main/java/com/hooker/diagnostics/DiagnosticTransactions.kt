package com.hooker.diagnostics

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.UUID

data class ExportTransactionResult(val bytes: ByteArray, val completed: Boolean, val error: String?)

class ExportTransaction {
    fun build(writer: (OutputStream) -> Unit): ExportTransactionResult {
        val output = ByteArrayOutputStream()
        return try {
            writer(output)
            ExportTransactionResult(output.toByteArray(), true, null)
        } catch (error: Exception) {
            // Never expose a partially written archive as a valid export.
            ExportTransactionResult(byteArrayOf(), false, "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
    }
}

object SessionAccessPolicy {
    fun canCapture(state: SessionState) = state == SessionState.RECORDING
    fun canClear(state: SessionState) = state == SessionState.STOPPED || state == SessionState.LIMIT_REACHED
}

object SessionDirectoryIdentity {
    fun resolve(root: File, sessionId: String): File =
        File(root, UUID.fromString(sessionId).toString())
}
