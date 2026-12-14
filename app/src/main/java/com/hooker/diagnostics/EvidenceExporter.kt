package com.hooker.diagnostics

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ExportResult(val bytes: ByteArray, val complete: Boolean, val validationPassed: Boolean, val errors: List<String>)

class EvidenceExporter(private val context: Context) {
    fun export(sessionId: String): ExportResult {
        val dir = CaptureController.sessionDirectory(context, sessionId)
        require(dir.isDirectory) { "Unknown diagnostic session." }
        val session = CaptureController(context).listSessions().firstOrNull { it.id == sessionId }
            ?: error("Session metadata is unavailable.")
        val payload = linkedMapOf<String, ByteArray>()
        dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { file ->
            payload[file.relativeTo(dir).invariantSeparatorsPath] = file.readBytes()
        }
        val errors = mutableListOf<String>()
        var complete = !session.incomplete && session.droppedEvents == 0L
        val files = JSONArray()
        payload.forEach { (name, bytes) ->
            files.put(JSONObject().put("path", name).put("sizeBytes", bytes.size)
                .put("sha256", sha256(bytes)))
        }
        val manifest = JSONObject().put("schemaVersion", 1).put("sessionId", sessionId)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("complete", complete).put("truncated", session.incomplete)
            .put("droppedEvents", session.droppedEvents)
            .put("manifestExclusion", "manifest.json is excluded from its own file list to avoid a recursive self-hash; manifest.sha256 hashes the manifest bytes.")
            .put("files", files)
        val manifestBytes = manifest.toString(2).toByteArray(Charsets.UTF_8)
        val manifestHash = sha256(manifestBytes)
        val output = ByteArrayOutputStream()
        try {
            ZipOutputStream(output).use { zip ->
                payload.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
                zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifestBytes); zip.closeEntry()
                zip.putNextEntry(ZipEntry("manifest.sha256")); zip.write("$manifestHash  manifest.json\n".toByteArray()); zip.closeEntry()
            }
        } catch (error: Exception) {
            errors += "ZIP creation failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            complete = false
            return ExportResult(byteArrayOf(), false, false, errors)
        }
        val bytes = output.toByteArray()
        val valid = validate(bytes, errors)
        if (!valid) complete = false
        return ExportResult(bytes, complete, valid, errors)
    }

    fun validate(zipBytes: ByteArray, errors: MutableList<String> = mutableListOf()): Boolean {
        return try {
            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(zipBytes.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes()
                    zip.closeEntry()
                }
            }
            val manifestBytes = entries["manifest.json"] ?: error("manifest.json missing")
            val manifest = JSONObject(manifestBytes.toString(Charsets.UTF_8))
            val sidecar = entries["manifest.sha256"]?.toString(Charsets.UTF_8)?.trim()?.substringBefore(" ")
            if (sidecar != sha256(manifestBytes)) error("Manifest sidecar hash mismatch")
            val listed = manifest.getJSONArray("files")
            for (i in 0 until listed.length()) {
                val row = listed.getJSONObject(i)
                val content = entries[row.getString("path")] ?: error("Missing file: ${row.getString("path")}")
                if (content.size != row.getLong("sizeBytes")) error("Size mismatch: ${row.getString("path")}")
                if (sha256(content) != row.getString("sha256")) error("SHA-256 mismatch: ${row.getString("path")}")
            }
            true
        } catch (error: Exception) {
            errors += "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            false
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
