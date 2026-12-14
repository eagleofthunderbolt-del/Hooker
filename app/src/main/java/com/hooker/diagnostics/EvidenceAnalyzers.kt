package com.hooker.diagnostics

import org.json.JSONArray

object ResponseEvidenceAnalyzer {
    fun analyze(eventType: Int, packageName: String?, hasRoot: Boolean): JSONArray {
        val now = System.currentTimeMillis()
        return JSONArray()
            .put(EvidenceObservation(classification = ObservationClass.OBSERVED,
                subject = "accessibility_event", value = eventType.toString(),
                reason = "Android delivered an accessibility event for ${packageName ?: "an unknown package"}; this does not establish response completion.",
                capturedAtEpochMs = now).json())
            .put(EvidenceObservation(classification = if (hasRoot) ObservationClass.OBSERVED else ObservationClass.UNKNOWN,
                subject = "active_window_root", value = if (hasRoot) "available" else null,
                reason = if (hasRoot) "A root node was available at capture time." else "No active root was available.",
                capturedAtEpochMs = now).json())
            .put(EvidenceObservation(classification = ObservationClass.UNKNOWN,
                subject = "assistant_response_identity", value = null,
                reason = "No app-specific response identity anchor is inferred by the generic collector.",
                capturedAtEpochMs = now).json())
            .put(EvidenceObservation(classification = ObservationClass.UNKNOWN,
                subject = "response_start_and_end_boundaries", value = null,
                reason = "Generic accessibility hierarchy does not establish complete response boundaries.",
                capturedAtEpochMs = now).json())
            .put(EvidenceObservation(classification = EvidenceDecision.responseCompletion(false, false, false),
                subject = "assistant_generation_completion", value = null,
                reason = "Generic accessibility events do not prove that generation has completed.",
                capturedAtEpochMs = now).json())
    }
}

object SubmissionEvidenceAnalyzer {
    fun analyze(): JSONArray = JSONArray().put(EvidenceObservation(
        classification = EvidenceDecision.submissionVerified(false, false, false),
        subject = "message_submission", value = null,
        reason = "Diagnostic Center is read-only and never submits messages; no submission conclusion is made.",
        capturedAtEpochMs = System.currentTimeMillis()).json())
}

object ReliabilityAnalyzer {
    fun analyze(session: CaptureSession, inaccessibleNodes: Int, snapshotsTruncated: Boolean): org.json.JSONObject {
        val warnings = JSONArray()
        if (session.droppedEvents > 0) warnings.put("Dropped events: ${session.droppedEvents}")
        session.errors.forEach(warnings::put)
        session.truncationReasons.forEach(warnings::put)
        if (inaccessibleNodes > 0) warnings.put("Inaccessible nodes: $inaccessibleNodes")
        if (snapshotsTruncated) warnings.put("One or more accessibility snapshots were truncated.")
        return org.json.JSONObject().put("capturedAtEpochMs", System.currentTimeMillis())
            .put("capturedAtElapsedRealtimeMs", android.os.SystemClock.elapsedRealtime())
            .put("classification", if (warnings.length() == 0) "OBSERVED" else "UNKNOWN")
            .put("captureIncomplete", session.incomplete || inaccessibleNodes > 0 || snapshotsTruncated)
            .put("droppedEvents", session.droppedEvents).put("inaccessibleNodes", inaccessibleNodes)
            .put("warnings", warnings)
    }
}
