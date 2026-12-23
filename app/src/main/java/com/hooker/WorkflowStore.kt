package com.hooker

import android.content.Context

enum class WorkflowPhase {
    IDLE, FINDING_SOURCE_LATEST, SOURCE_COPY_REQUESTED, CAPTURING_SOURCE,
    WAITING_DESTINATION_COMPOSER, VERIFYING_DESTINATION_ENTRY, SUBMITTING_DESTINATION,
    VERIFYING_SUBMISSION, FINDING_DESTINATION_REPLY, DESTINATION_COPY_REQUESTED,
    CAPTURING_DESTINATION, COMPLETED, FAILED, UNKNOWN
}

enum class WorkflowResetDisposition {
    NONE, ABANDONED_BEFORE_DISPATCH, PRESERVED_UNRESOLVED, TERMINAL_STATE_RETAINED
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
    val destinationResponseId: String = "",
    val resetEpoch: Long = 0L,
    val resetDisposition: WorkflowResetDisposition = WorkflowResetDisposition.NONE,
    val resetRequestedAtEpochMs: Long = 0L
)

data class WorkflowResetResult(
    val disposition: WorkflowResetDisposition,
    val snapshot: WorkflowSnapshot
)

/** Pure phase classification; uncertain dispatch is never converted to NOT_SENT by Reset. */
object WorkflowResetPolicy {
    fun apply(snapshot: WorkflowSnapshot, nowEpochMs: Long): WorkflowResetResult {
        val nextEpoch = snapshot.resetEpoch + 1L
        return when (snapshot.phase) {
            WorkflowPhase.SUBMITTING_DESTINATION,
            WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.UNKNOWN -> {
                val retained = snapshot.copy(
                    phase = WorkflowPhase.UNKNOWN,
                    failureReason = "Reset requested; dispatch outcome remains unresolved. Execution identity retained; do not retry automatically.",
                    resetEpoch = nextEpoch,
                    resetDisposition = WorkflowResetDisposition.PRESERVED_UNRESOLVED,
                    resetRequestedAtEpochMs = nowEpochMs
                )
                WorkflowResetResult(WorkflowResetDisposition.PRESERVED_UNRESOLVED, retained)
            }
            WorkflowPhase.COMPLETED, WorkflowPhase.FAILED -> {
                val retained = snapshot.copy(
                    resetEpoch = nextEpoch,
                    resetDisposition = WorkflowResetDisposition.TERMINAL_STATE_RETAINED,
                    resetRequestedAtEpochMs = nowEpochMs
                )
                WorkflowResetResult(WorkflowResetDisposition.TERMINAL_STATE_RETAINED, retained)
            }
            else -> {
                val abandoned = snapshot.copy(
                    phase = WorkflowPhase.FAILED,
                    failureReason = "Workflow abandoned by user Reset before destination dispatch.",
                    resetEpoch = nextEpoch,
                    resetDisposition = WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH,
                    resetRequestedAtEpochMs = nowEpochMs
                )
                WorkflowResetResult(WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH, abandoned)
            }
        }
    }
}

/**
 * Small durable journal. Reset is a phase-aware disposition transaction, not a destructive clear.
 * SUBMITTING is persisted before dispatch to prevent blind resubmission.
 */
class WorkflowStore(context: Context) {
    companion object {
        private val LOCK = Any()
        private val UNRESOLVED_PHASES = setOf(
            WorkflowPhase.SUBMITTING_DESTINATION,
            WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.UNKNOWN
        )
    }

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
            prefs.getString("destinationResponseId", "") ?: "",
            prefs.getLong("resetEpoch", 0L),
            runCatching {
                WorkflowResetDisposition.valueOf(prefs.getString("resetDisposition", "NONE") ?: "NONE")
            }.getOrDefault(WorkflowResetDisposition.NONE),
            prefs.getLong("resetRequestedAtEpochMs", 0L)
        )
    }

    fun save(snapshot: WorkflowSnapshot) = synchronized(LOCK) {
        val current = load()
        if (current == null) {
            persist(snapshot)
            return@synchronized
        }

        // A new execution may replace only a non-unresolved prior workflow. Carry the
        // monotonic reset epoch forward rather than allowing a fresh snapshot to rewind it.
        if (snapshot.workflowId != current.workflowId) {
            if (current.phase in UNRESOLVED_PHASES ||
                current.resetDisposition == WorkflowResetDisposition.PRESERVED_UNRESOLVED) {
                return@synchronized
            }
            persist(snapshot.copy(
                resetEpoch = current.resetEpoch,
                resetDisposition = WorkflowResetDisposition.NONE,
                resetRequestedAtEpochMs = 0L
            ))
            return@synchronized
        }

        // Reject callbacks that loaded state before Reset's linearization commit.
        if (snapshot.resetEpoch < current.resetEpoch) return@synchronized

        // Once Reset preserves a possibly-dispatched operation, ordinary workflow
        // callbacks cannot clear that quarantine or replace its execution identity.
        if (current.resetDisposition == WorkflowResetDisposition.PRESERVED_UNRESOLVED &&
            (snapshot.resetEpoch != current.resetEpoch ||
                snapshot.phase != WorkflowPhase.UNKNOWN ||
                snapshot.workflowId != current.workflowId ||
                snapshot.executionId != current.executionId ||
                snapshot.sourceResponseId != current.sourceResponseId)) {
            return@synchronized
        }
        persist(snapshot)
    }

    /** One SharedPreferences commit atomically records disposition and preserves execution IDs. */
    fun reset(nowEpochMs: Long = System.currentTimeMillis()): WorkflowResetResult = synchronized(LOCK) {
        val current = load()
        if (current == null) {
            val empty = WorkflowSnapshot(WorkflowPhase.FAILED, "", "",
                failureReason = "Reset requested while no workflow was active.",
                resetEpoch = prefs.getLong("resetEpoch", 0L) + 1L,
                resetDisposition = WorkflowResetDisposition.TERMINAL_STATE_RETAINED,
                resetRequestedAtEpochMs = nowEpochMs)
            persist(empty)
            return@synchronized WorkflowResetResult(WorkflowResetDisposition.TERMINAL_STATE_RETAINED, empty)
        }
        val result = WorkflowResetPolicy.apply(current, nowEpochMs)
        persist(result.snapshot)
        result
    }

    private fun persist(snapshot: WorkflowSnapshot) {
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
            .putLong("resetEpoch", snapshot.resetEpoch)
            .putString("resetDisposition", snapshot.resetDisposition.name)
            .putLong("resetRequestedAtEpochMs", snapshot.resetRequestedAtEpochMs)
            .commit()) { "Could not persist workflow state" }
    }
}