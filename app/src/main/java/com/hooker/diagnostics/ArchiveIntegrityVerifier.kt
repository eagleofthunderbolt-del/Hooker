package com.hooker.diagnostics

data class ManifestFile(val path: String, val sizeBytes: Long, val sha256: String)

object ArchiveIntegrityVerifier {
    fun verify(entries: Map<String, ByteArray>, manifestBytes: ByteArray, manifestHash: String,
               files: List<ManifestFile>): List<String> {
        val errors = mutableListOf<String>()
        if (Integrity.sha256(manifestBytes) != manifestHash) errors += "Manifest SHA-256 mismatch"
        val sidecar = entries["manifest.sha256"]?.toString(Charsets.UTF_8)?.trim()?.substringBefore(" ")
        if (sidecar != manifestHash) errors += "Manifest sidecar does not match manifest bytes"
        val expected = files.map { it.path }.toSet() + setOf("manifest.json", "manifest.sha256")
        if (entries.keys != expected) errors += "ZIP entries do not match manifest inventory"
        files.forEach { file ->
            val bytes = entries[file.path]
            if (bytes == null) errors += "Missing file: ${file.path}"
            else {
                if (bytes.size.toLong() != file.sizeBytes) errors += "Size mismatch: ${file.path}"
                if (Integrity.sha256(bytes) != file.sha256) errors += "SHA-256 mismatch: ${file.path}"
            }
        }
        return errors
    }
}
