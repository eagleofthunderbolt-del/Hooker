package com.hooker.diagnostics

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ExportResult(val bytes: ByteArray, val complete: Boolean, val validationPassed: Boolean, val errors: List<String>)

class EvidenceExporter(private val context: Context) {
    fun export(sessionId: String): ExportResult = synchronized(DiagnosticStorage.LOCK) {
        val dir = CaptureController.sessionDirectory(context, sessionId)
        require(dir.isDirectory) { "Unknown diagnostic session." }
        val session = CaptureController(context).listSessions().firstOrNull { it.id == sessionId }
            ?: error("Session metadata is unavailable.")
        val payload = linkedMapOf<String, ByteArray>()
        dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { file ->
            payload[file.relativeTo(dir).invariantSeparatorsPath] = file.readBytes()
        }
        // Session metadata may lag the append-only journal after a process interruption.
        payload["session.json"] = session.json().toString(2).toByteArray(Charsets.UTF_8)
        val analysis = payload["evidence-analysis.json"]?.toString(Charsets.UTF_8)
            ?.let { JSONObject(it).optJSONArray("observations") } ?: JSONArray()
        val responseEvidence = JSONArray()
        val submissionEvidence = JSONArray()
        for (i in 0 until analysis.length()) {
            val row = analysis.optJSONObject(i) ?: continue
            when (row.optString("subject")) {
                "message_submission" -> submissionEvidence.put(row)
                else -> responseEvidence.put(row)
            }
        }
        payload["response-evidence.json"] = JSONObject().put("observations", responseEvidence)
            .toString(2).toByteArray(Charsets.UTF_8)
        payload["submission-evidence.json"] = JSONObject().put("observations", submissionEvidence)
            .toString(2).toByteArray(Charsets.UTF_8)
        val requiredFiles = listOf("session.json", "device.json", "windows.json", "events.jsonl", "evidence-analysis.json", "reliability-report.json")
        val missingFiles = requiredFiles.filterNot(payload::containsKey)
        val journalErrors = payload["events.jsonl"]?.toString(Charsets.UTF_8)?.let { EventJournalOrderVerifier.verify(it) }
            ?: listOf("Event journal is missing.")
        val collectionErrors = JSONArray()
        session.errors.forEach { message ->
            collectionErrors.put(EvidenceObservation(classification = ObservationClass.ERROR,
                subject = "collection_error", value = message, reason = "Collector reported an error.",
                capturedAtEpochMs = System.currentTimeMillis()).json())
        }
        session.truncationReasons.forEach { reason ->
            collectionErrors.put(EvidenceObservation(classification = ObservationClass.OBSERVED,
                subject = "evidence_retention_or_truncation", value = reason,
                reason = "A collection limit or incomplete capture was explicitly recorded.",
                capturedAtEpochMs = System.currentTimeMillis()).json())
        }
        session.droppedEventDetails.forEach { detail ->
            collectionErrors.put(runCatching { JSONObject(detail) }.getOrElse {
                EvidenceObservation(classification = ObservationClass.ERROR,
                    subject = "dropped_event_detail", value = null,
                    reason = "Dropped-event metadata could not be decoded.",
                    capturedAtEpochMs = System.currentTimeMillis()).json()
            })
        }
        if (session.droppedEvents > 0) collectionErrors.put(EvidenceObservation(
            classification = ObservationClass.OBSERVED, subject = "dropped_event_count",
            value = session.droppedEvents.toString(), reason = "The collector counted events it could not retain.",
            capturedAtEpochMs = System.currentTimeMillis()).json())
        journalErrors.forEach { message ->
            collectionErrors.put(EvidenceObservation(classification = ObservationClass.ERROR,
                subject = "event_journal_integrity", value = message,
                reason = "Event ordering or journal integrity could not be established.",
                capturedAtEpochMs = System.currentTimeMillis()).json())
        }
        if (session.droppedDetailsOmitted > 0) collectionErrors.put(EvidenceObservation(
            classification = ObservationClass.UNKNOWN, subject = "dropped_event_detail_overflow",
            value = session.droppedDetailsOmitted.toString(),
            reason = "Only the most recent 100 dropped-event details are retained; the total dropped count remains available.",
            capturedAtEpochMs = System.currentTimeMillis()).json())
        payload["collection-errors.json"] = JSONObject().put("observations", collectionErrors)
            .toString(2).toByteArray(Charsets.UTF_8)

        val hasSnapshotTruncation = payload.filterKeys { it.startsWith("accessibility-snapshots/") }
            .values.any { bytes ->
                runCatching { JSONObject(bytes.toString(Charsets.UTF_8)).optBoolean("captureIncomplete") }.getOrDefault(true)
            }
        val complete = !session.incomplete && session.droppedEvents == 0L && session.errors.isEmpty() &&
            session.truncationReasons.isEmpty() && !hasSnapshotTruncation && missingFiles.isEmpty() &&
            journalErrors.isEmpty() && session.state == SessionState.STOPPED
        val warnings = JSONArray()
        session.errors.forEach(warnings::put)
        session.truncationReasons.forEach(warnings::put)
        if (hasSnapshotTruncation) warnings.put("One or more accessibility snapshots are incomplete.")
        missingFiles.forEach { warnings.put("Required export file missing: $it") }
        journalErrors.forEach(warnings::put)
        if (session.droppedEvents > 0) warnings.put("Dropped events: ${session.droppedEvents}")
        if (session.state != SessionState.STOPPED) warnings.put("Session was not stopped; this export is a live snapshot.")
        payload["diagnostic-report.json"] = JSONObject()
            .put("sessionId", sessionId)
            .put("classification", if (complete) "OBSERVED" else "UNKNOWN")
            .put("complete", complete)
            .put("captureIncomplete", !complete)
            .put("unredactedAuthorized", session.unredactedAuthorized)
            .put("warnings", warnings)
            .put("limitations", JSONArray(listOf(
                "Generic accessibility observation does not prove assistant response identity or completion.",
                "Message submission is never performed or verified by Diagnostic Center.",
                "SHA-256 digests are integrity aids, not anonymization."
            )))
            .toString(2).toByteArray(Charsets.UTF_8)

        val files = JSONArray()
        payload.forEach { (name, bytes) ->
            files.put(JSONObject().put("path", name).put("sizeBytes", bytes.size).put("sha256", sha256(bytes)))
        }
        val manifestBytes = JSONObject()
            .put("schemaVersion", 1).put("sessionId", sessionId)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("complete", complete).put("completenessStatus", if (complete) "COMPLETE" else "INCOMPLETE")
            .put("truncated", !complete).put("droppedEvents", session.droppedEvents)
            .put("droppedDetailsOmitted", session.droppedDetailsOmitted)
            .put("privacyMode", if (session.unredactedAuthorized) "UNREDACTED_AUTHORIZED_PASSWORD_FIELDS_STILL_REDACTED" else "REDACTED_DEFAULT")
            .put("manifestExclusion", "manifest.json is excluded from its own file list to avoid a recursive self-hash; manifest.sha256 hashes the manifest bytes.")
            .put("files", files).toString(2).toByteArray(Charsets.UTF_8)
        val manifestHash = sha256(manifestBytes)
        val output = ByteArrayOutputStream()
        val errors = mutableListOf<String>()
        try {
            ZipOutputStream(output).use { zip ->
                payload.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
                zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifestBytes); zip.closeEntry()
                zip.putNextEntry(ZipEntry("manifest.sha256"))
                zip.write("$manifestHash  manifest.json\n".toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
        } catch (error: Exception) {
            errors += "ZIP creation failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            return@synchronized ExportResult(byteArrayOf(), false, false, errors)
        }
        val bytes = output.toByteArray()
        val valid = validate(bytes, errors)
        ExportResult(bytes, complete && valid, valid, errors)
    }

    fun validate(zipBytes: ByteArray, errors: MutableList<String> = mutableListOf()): Boolean {
        return try {
            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(zipBytes.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entries.containsKey(entry.name)) error("Duplicate ZIP entry: ${entry.name}")
                    entries[entry.name] = zip.readBytes()
                    zip.closeEntry()
                }
            }
            val manifestBytes = entries["manifest.json"] ?: error("manifest.json missing")
            val manifest = JSONObject(manifestBytes.toString(Charsets.UTF_8))
            val sidecar = entries["manifest.sha256"]?.toString(Charsets.UTF_8)?.trim()?.substringBefore(" ")
                ?: error("manifest.sha256 missing")
            if (sidecar != sha256(manifestBytes)) error("Manifest sidecar hash mismatch")
            val listed = manifest.getJSONArray("files")
            val files = (0 until listed.length()).map { i ->
                val row = listed.getJSONObject(i)
                ManifestFile(row.getString("path"), row.getLong("sizeBytes"), row.getString("sha256"))
            }
            val verificationErrors = ArchiveIntegrityVerifier.verify(entries, manifestBytes, sidecar, files)
            if (verificationErrors.isNotEmpty()) error(verificationErrors.joinToString("; "))
            true
        } catch (error: Exception) {
            errors += "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            false
        }
    }

    private fun sha256(bytes: ByteArray) = Integrity.sha256(bytes)
}
