package com.hooker.diagnostics

import org.json.JSONObject
import java.util.UUID

enum class ObservationClass { OBSERVED, DERIVED, UNKNOWN, ERROR }
enum class SessionState { RECORDING, PAUSED, STOPPED, LIMIT_REACHED }

data class EvidenceObservation(
    val id: String = UUID.randomUUID().toString(),
    val classification: ObservationClass,
    val subject: String,
    val value: String?,
    val reason: String,
    val capturedAtEpochMs: Long
) {
    fun json() = JSONObject()
        .put("id", id).put("classification", classification.name)
        .put("subject", subject).put("value", value ?: JSONObject.NULL)
        .put("reason", reason).put("capturedAtEpochMs", capturedAtEpochMs)
}

data class CaptureSession(
    val id: String,
    val createdAtEpochMs: Long,
    val createdAtElapsedMs: Long,
    val state: SessionState,
    val unredactedAuthorized: Boolean,
    val nextSequence: Long,
    val droppedEvents: Long,
    val incomplete: Boolean,
    val truncationReasons: List<String>,
    val errors: List<String>,
    val stateHistory: List<String>,
    val droppedEventDetails: List<String>,
    val droppedDetailsOmitted: Long
) {
    fun json() = JSONObject()
        .put("sessionId", id).put("createdAtEpochMs", createdAtEpochMs)
        .put("createdAtElapsedMs", createdAtElapsedMs).put("state", state.name)
        .put("unredactedAuthorized", unredactedAuthorized)
        .put("nextSequence", nextSequence).put("droppedEvents", droppedEvents)
        .put("captureIncomplete", incomplete)
        .put("truncationReasons", org.json.JSONArray(truncationReasons))
        .put("errors", org.json.JSONArray(errors))
        .put("stateHistory", org.json.JSONArray(stateHistory))
        .put("droppedEventDetails", org.json.JSONArray(droppedEventDetails.map { JSONObject(it) }))
        .put("droppedDetailsOmitted", droppedDetailsOmitted)
}
