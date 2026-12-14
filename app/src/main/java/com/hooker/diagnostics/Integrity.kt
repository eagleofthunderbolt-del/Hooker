package com.hooker.diagnostics

import java.security.MessageDigest

object Integrity {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
