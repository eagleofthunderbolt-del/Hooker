package com.hooker

import java.security.MessageDigest

object ResponseMemoryIntegrity {
    fun verify(record: StoredResponse?, exactText: String): Boolean {
        if (record == null || record.exactText != exactText) return false
        val bytes = exactText.toByteArray(Charsets.UTF_8)
        return record.utf8ByteLength == bytes.size && record.sha256 == sha256(bytes)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
