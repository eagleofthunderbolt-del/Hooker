package com.hooker

import android.content.Context

enum class WorkflowPhase {
    IDLE, FINDING_SOURCE_LATEST, SOURCE_COPY_REQUESTED, CAPTURING_SOURCE,
    WAITING_DESTINATION_COMPOSER, VERIFYING_DESTINATION_ENTRY, SUBMITTING_DESTINATION,
    VERIFYING_SUBMISSION, FINDING_DESTINATION_REPLY, DESTINATION_COPY_REQUESTED,
    CAPTURING_DESTINATION, COMPLETED, FAILED, UNKNOWN
}

data class WorkflowSnapshot(
    val phase: WorkflowPhase,
    val sourcePackage: String,
    val destinationPackage: String,
    val scrollSteps: Int = 0,
    val previousViewport: String = "",
    val clipboardBeforeCopyHash: String = "",
    val failureReason: String = "",
    val workflowId: String = "",
    val executionId: String = "",
    val sourceResponseId: String = "",
    val destinationResponseId: String = ""
)

/** Small durable journal. SUBMITTING is persisted before dispatch to prevent blind resubmission. */
class WorkflowStore(context: Context) {
    private val prefs = context.getSharedPreferences("workflow_journal", Context.MODE_PRIVATE)

    fun load(): WorkflowSnapshot? {
        val phase = prefs.getString("phase", null) ?: return null
        return WorkflowSnapshot(
            WorkflowPhase.valueOf(phase),
            prefs.getString("source", "") ?: "",
            prefs.getString("destination", "") ?: "",
            prefs.getInt("scrollSteps", 0),
            prefs.getString("previousViewport", "") ?: "",
            prefs.getString("clipboardBeforeCopyHash", "") ?: "",
            prefs.getString("failureReason", "") ?: "",
            prefs.getString("workflowId", "") ?: "",
            prefs.getString("executionId", "") ?: "",
            prefs.getString("sourceResponseId", "") ?: "",
            prefs.getString("destinationResponseId", "") ?: ""
        )
    }

    fun save(snapshot: WorkflowSnapshot) {
        check(prefs.edit()
            .putString("phase", snapshot.phase.name)
            .putString("source", snapshot.sourcePackage)
            .putString("destination", snapshot.destinationPackage)
            .putInt("scrollSteps", snapshot.scrollSteps)
            .putString("previousViewport", snapshot.previousViewport)
            .putString("clipboardBeforeCopyHash", snapshot.clipboardBeforeCopyHash)
            .putString("failureReason", snapshot.failureReason)
            .putString("workflowId", snapshot.workflowId)
            .putString("executionId", snapshot.executionId)
            .putString("sourceResponseId", snapshot.sourceResponseId)
            .putString("destinationResponseId", snapshot.destinationResponseId)
            .commit()) { "Could not persist workflow state" }
    }

    fun clear() { check(prefs.edit().clear().commit()) }
}
