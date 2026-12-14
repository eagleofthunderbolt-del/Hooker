package com.hooker.diagnostics

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

class EventRecorder(private val context: Context) {
    fun record(event: AccessibilityEvent, snapshotFile: String?, windowJson: JSONObject?) {
        synchronized(LOCK) {
            val session = CaptureController(context).currentSession() ?: return
            if (session.state != SessionState.RECORDING) return
            val sequence = session.nextSequence
            val text = JSONArray()
            event.text?.forEach { text.put(PrivacyRedactor.describe(it, session.unredactedAuthorized)) }
            val record = JSONObject()
                .put("sessionId", session.id).put("sequence", sequence)
                .put("captureId", java.util.UUID.randomUUID().toString())
                .put("eventTimeUptimeMs", event.eventTime)
                .put("capturedAtEpochMs", System.currentTimeMillis())
                .put("capturedAtElapsedRealtimeMs", android.os.SystemClock.elapsedRealtime())
                .put("packageName", event.packageName?.toString() ?: JSONObject.NULL)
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
            if (file.length() + bytes.size > MAX_EVENT_BYTES) {
                CaptureController(context).noteDroppedEvent("events.jsonl size limit reached")
                return
            }
            try {
                FileOutputStream(file, true).use { it.write(bytes); it.fd.sync() }
                CaptureController(context).advanceSequence(sequence + 1)
            } catch (error: Exception) {
                CaptureController(context).noteError("Event write failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            }
        }
    }

    companion object {
        private val LOCK = Any()
        private const val MAX_EVENT_BYTES = 8L * 1024L * 1024L
    }
}
