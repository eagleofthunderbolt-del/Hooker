package com.hooker.diagnostics

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class EventRecorder(private val context: Context) {
    fun record(event: AccessibilityEvent, captureId: String, snapshotFile: String?, windowJson: JSONObject?) =
        synchronized(DiagnosticStorage.LOCK) {
            val controller = CaptureController(context)
            val session = controller.currentSession() ?: return@synchronized
            if (session.state != SessionState.RECORDING) return@synchronized
            val sequence = session.nextSequence
            val text = JSONArray()
            event.text?.forEach { text.put(PrivacyRedactor.describe(it, session.unredactedAuthorized)) }
            val record = JSONObject()
                .put("sessionId", session.id).put("sequence", sequence)
                .put("captureId", captureId)
                .put("eventTimeUptimeMs", event.eventTime)
                .put("capturedAtEpochMs", System.currentTimeMillis())
                .put("capturedAtElapsedRealtimeMs", android.os.SystemClock.elapsedRealtime())
                .put("packageName", event.packageName?.toString() ?: JSONObject.NULL)
                .put("application", ApplicationCollector.collect(context, event.packageName?.toString()))
                .put("windowId", event.windowId).put("eventType", event.eventType)
                .put("contentChangeTypes", event.contentChangeTypes)
                .put("scrollX", event.scrollX).put("scrollY", event.scrollY)
                .put("fromIndex", event.fromIndex).put("toIndex", event.toIndex)
                .put("itemCount", event.itemCount).put("eventTextEvidence", text)
                .put("snapshotFile", snapshotFile ?: JSONObject.NULL)
                .put("windows", windowJson ?: JSONObject.NULL)
                .put("classification", "OBSERVED")
            val dir = CaptureController.sessionDirectory(context, session.id)
            val file = File(dir, "events.jsonl")
            val bytes = (record.toString() + "\n").toByteArray(Charsets.UTF_8)
            val sessionBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            if (file.length() + bytes.size > MAX_EVENT_BYTES || sessionBytes + bytes.size > MAX_SESSION_BYTES) {
                controller.noteDroppedEvent(if (file.length() + bytes.size > MAX_EVENT_BYTES)
                    "events.jsonl reached its 8 MiB retention limit"
                else "Session storage reached its 32 MiB retention limit")
                return@synchronized
            }
            try {
                FileOutputStream(file, true).use { it.write(bytes); it.fd.sync() }
                controller.advanceSequence(sequence + 1)
            } catch (error: Exception) {
                controller.noteError("Event write failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            }
        }

    companion object {
        private const val MAX_EVENT_BYTES = 8L * 1024L * 1024L
        private const val MAX_SESSION_BYTES = 32L * 1024L * 1024L
    }
}
