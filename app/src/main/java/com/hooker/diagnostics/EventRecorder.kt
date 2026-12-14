package com.hooker.diagnostics

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class EventRecorder(private val context: Context) {
    fun record(event: AccessibilityEvent, captureId: String, snapshotFile: String?, snapshotStatus: String, windowJson: JSONObject?) =
        synchronized(DiagnosticStorage.LOCK) {
            val controller = CaptureController(context)
            val session = controller.currentSession() ?: return@synchronized
            if (!SessionAccessPolicy.canCapture(session.state)) return@synchronized
            val sequence = session.nextSequence
            val sourceAttempt = runCatching { event.source }
            val sourceNode = sourceAttempt.getOrNull()
            val sourcePassword = runCatching { sourceNode?.isPassword == true }.getOrDefault(false)
            val sourceEvidence = when {
                sourceAttempt.isFailure -> JSONObject().put("classification", "ERROR")
                    .put("reason", "Event source retrieval failed: ${sourceAttempt.exceptionOrNull()?.javaClass?.simpleName}")
                sourceNode == null -> JSONObject().put("classification", "UNKNOWN")
                    .put("reason", "Android did not expose a source node for this event.")
                else -> try {
                    val bounds = Rect()
                    sourceNode.getBoundsInScreen(bounds)
                    val actions = JSONArray().apply { sourceNode.actionList.forEach { put(it.id) } }
                    JSONObject().put("classification", "OBSERVED")
                        .put("className", sourceNode.className?.toString() ?: JSONObject.NULL)
                        .put("viewIdResourceName", sourceNode.viewIdResourceName ?: JSONObject.NULL)
                        .put("bounds", JSONObject().put("left", bounds.left).put("top", bounds.top)
                            .put("right", bounds.right).put("bottom", bounds.bottom))
                        .put("visibleToUser", sourceNode.isVisibleToUser)
                        .put("enabled", sourceNode.isEnabled).put("clickable", sourceNode.isClickable)
                        .put("focusable", sourceNode.isFocusable).put("focused", sourceNode.isFocused)
                        .put("editable", sourceNode.isEditable).put("password", sourcePassword)
                        .put("actions", actions)
                        .put("textEvidence", PrivacyRedactor.describe(sourceNode.text, session.unredactedAuthorized, sourcePassword))
                        .put("contentDescriptionEvidence", PrivacyRedactor.describe(sourceNode.contentDescription, session.unredactedAuthorized, sourcePassword))
                } catch (error: Exception) {
                    JSONObject().put("classification", "ERROR")
                        .put("reason", "Event source properties failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                } finally { runCatching { sourceNode.recycle() } }
            }
            val text = JSONArray()
            event.text?.forEach { text.put(PrivacyRedactor.describe(it, session.unredactedAuthorized, sourcePassword)) }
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
                .put("sourceNode", sourceEvidence)
                .put("snapshotFile", snapshotFile ?: JSONObject.NULL)
                .put("snapshotCaptureStatus", snapshotStatus)
                .put("windows", windowJson ?: JSONObject.NULL)
                .put("classification", "OBSERVED")
            val dir = CaptureController.sessionDirectory(context, session.id)
            val file = File(dir, "events.jsonl")
            val bytes = (record.toString() + "\n").toByteArray(Charsets.UTF_8)
            if (file.length() + bytes.size > MAX_EVENT_BYTES) {
                controller.noteDroppedEvent(
                    if (bytes.size > MAX_EVENT_BYTES) "Single event exceeded the 8 MiB journal limit" else "Insufficient remaining space in the 8 MiB event journal",
                    captureId, event.eventTime, terminal = bytes.size > MAX_EVENT_BYTES)
                return@synchronized
            }
            try {
                FileOutputStream(file, true).use { it.write(bytes); it.fd.sync() }
            } catch (error: Exception) {
                controller.noteError("Event write failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            }
        }

    companion object { private const val MAX_EVENT_BYTES = 8L * 1024L * 1024L }
}
