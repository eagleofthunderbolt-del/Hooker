package com.hooker.diagnostics

import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject

object ResponseEvidenceAnalyzer {
    fun analyze(eventType: Int, packageName: String?, hasRoot: Boolean): JSONArray {
        val rows = JSONArray()
        rows.put(EvidenceObservation(classification = ObservationClass.OBSERVED,
            subject = "accessibility_event", value = eventType.toString(),
            reason = "Android delivered an accessibility event; this does not establish response completion.",
            capturedAtEpochMs = System.currentTimeMillis()).json())
        rows.put(EvidenceObservation(classification = ObservationClass.UNKNOWN,
            subject = "assistant_generation_completion", value = null,
            reason = "Generic accessibility events do not prove that generation has completed.",
            capturedAtEpochMs = System.currentTimeMillis()).json())
        rows.put(EvidenceObservation(classification = if (hasRoot) ObservationClass.OBSERVED else ObservationClass.UNKNOWN,
            subject = "active_window_root", value = if (hasRoot) "available" else null,
            reason = if (hasRoot) "A root node was available at capture time." else "No active root was available.",
            capturedAtEpochMs = System.currentTimeMillis()).json())
        return rows
    }
}

object SubmissionEvidenceAnalyzer {
    fun analyze(): JSONArray = JSONArray().put(EvidenceObservation(
        classification = ObservationClass.UNKNOWN,
        subject = "message_submission", value = null,
        reason = "Diagnostic Center is read-only and never submits messages; no submission conclusion is made.",
        capturedAtEpochMs = System.currentTimeMillis()).json())
}

object ReliabilityAnalyzer {
    fun analyze(session: CaptureSession, inaccessibleNodes: Int, snapshotsTruncated: Boolean): JSONObject {
        val warnings = JSONArray()
        if (session.droppedEvents > 0) warnings.put("Dropped events: ${session.droppedEvents}")
        if (session.errors.isNotEmpty()) session.errors.forEach(warnings::put)
        if (session.truncationReasons.isNotEmpty()) session.truncationReasons.forEach(warnings::put)
        if (inaccessibleNodes > 0) warnings.put("Inaccessible nodes: $inaccessibleNodes")
        if (snapshotsTruncated) warnings.put("One or more accessibility snapshots were truncated.")
        return JSONObject().put("classification", if (warnings.length() == 0) "OBSERVED" else "UNKNOWN")
            .put("captureIncomplete", session.incomplete || inaccessibleNodes > 0 || snapshotsTruncated)
            .put("droppedEvents", session.droppedEvents).put("inaccessibleNodes", inaccessibleNodes)
            .put("warnings", warnings)
    }
}
