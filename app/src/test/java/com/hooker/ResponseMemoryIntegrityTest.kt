package com.hooker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseMemoryIntegrityTest {
    @Test fun verifiesExactTextLengthAndDigest() {
        val text = "  exact\n世界 🌍\t"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        val record = StoredResponse(
            id = "record-id",
            workflowId = "workflow",
            executionId = "execution",
            sourceApp = "source.app",
            capturedAtEpochMillis = 1L,
            exactText = text,
            utf8ByteLength = bytes.size,
            sha256 = digest,
            transferStatus = TransferStatus.PENDING
        )
        assertTrue(ResponseMemoryIntegrity.verify(record, text))
        assertFalse(ResponseMemoryIntegrity.verify(record, text + "changed"))
    }
}
