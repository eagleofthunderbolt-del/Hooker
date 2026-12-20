package com.hooker

import java.security.MessageDigest

/**
 * Pure diagnostic policy shared by the Android collector and JVM unit tests.
 * It deliberately stores fingerprints and lengths, never the supplied text.
 */
internal object DiagnosticRecordPolicy {
    data class TextEvidence(
        val characterCount: Int,
        val utf8ByteCount: Int,
        val sha256: String
    )

    data class RetentionDecision(
        val shouldAppend: Boolean,
        val droppedRecordIncrement: Long
    )

    fun retentionDecision(currentBytes: Long, recordBytes: Long, maxBytes: Long): RetentionDecision {
        require(currentBytes >= 0L && recordBytes >= 0L && maxBytes >= 0L)
        val fits = recordBytes <= maxBytes - currentBytes
        return RetentionDecision(shouldAppend = fits, droppedRecordIncrement = if (fits) 0L else 1L)
    }

    fun nodesLimitReached(currentNodeCount: Int, maxNodes: Int): Boolean {
        require(currentNodeCount >= 0 && maxNodes >= 0)
        return currentNodeCount >= maxNodes
    }

    fun depthLimitReached(currentDepth: Int, maxDepth: Int): Boolean {
        require(currentDepth >= 0 && maxDepth >= 0)
        return currentDepth >= maxDepth
    }

    fun textEvidence(value: String): TextEvidence {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return TextEvidence(value.length, bytes.size, hash)
    }
}
