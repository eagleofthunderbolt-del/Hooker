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

/** Every state reachable after destination dispatch intent and before terminal evidence. */
val WorkflowPhase.isPostDispatchUnresolved: Boolean
    get() = this in setOf(
        WorkflowPhase.SUBMITTING_DESTINATION,
        WorkflowPhase.VERIFYING_SUBMISSION,
        WorkflowPhase.FINDING_DESTINATION_REPLY,
        WorkflowPhase.DESTINATION_COPY_REQUESTED,
        WorkflowPhase.CAPTURING_DESTINATION,
        WorkflowPhase.UNKNOWN
    )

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

enum class WorkflowDispatchResult { REFUSED_STALE, DISPATCH_REJECTED, DISPATCHED }

/** Pure phase classification; uncertain dispatch is never converted to NOT_SENT by Reset. */
object WorkflowResetPolicy {
    fun apply(snapshot: WorkflowSnapshot, nowEpochMs: Long): WorkflowResetResult {
        val nextEpoch = snapshot.resetEpoch + 1L
        return when (snapshot.phase) {
            // Every phase after dispatch intent remains unresolved until terminal evidence.
            // Destination navigation/capture phases are post-send, not safe pre-dispatch abandonment.
            WorkflowPhase.SUBMITTING_DESTINATION,
            WorkflowPhase.VERIFYING_SUBMISSION,
            WorkflowPhase.FINDING_DESTINATION_REPLY,
            WorkflowPhase.DESTINATION_COPY_REQUESTED,
            WorkflowPhase.CAPTURING_DESTINATION,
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

/** Pure guard shared by store saves and regression tests. */
object WorkflowSavePolicy {
    fun mayStartNewWorkflow(current: WorkflowSnapshot?, incoming: WorkflowSnapshot): Boolean {
        if (incoming.phase != WorkflowPhase.FINDING_SOURCE_LATEST ||
            incoming.workflowId.isBlank() || incoming.executionId.isBlank() ||
            incoming.sourcePackage.isBlank() || incoming.destinationPackage.isBlank() ||
            incoming.sourcePackage == incoming.destinationPackage ||
            incoming.sourceResponseId.isNotBlank() || incoming.destinationResponseId.isNotBlank()) {
            return false
        }
        if (current == null) return true
        if (current.workflowId.isBlank() || current.executionId.isBlank() ||
            current.sourcePackage.isBlank() || current.destinationPackage.isBlank() ||
            current.sourcePackage == current.destinationPackage) return false
        if (current.phase.isPostDispatchUnresolved ||
            current.resetDisposition == WorkflowResetDisposition.PRESERVED_UNRESOLVED) return false
        if (current.phase != WorkflowPhase.COMPLETED && current.phase != WorkflowPhase.FAILED) return false
        return incoming.workflowId != current.workflowId && incoming.executionId != current.executionId
    }

    fun mayDispatch(current: WorkflowSnapshot, expected: WorkflowSnapshot): Boolean =
        current.phase == WorkflowPhase.VERIFYING_DESTINATION_ENTRY &&
            expected.phase == WorkflowPhase.VERIFYING_DESTINATION_ENTRY &&
            current.workflowId == expected.workflowId &&
            current.executionId == expected.executionId &&
            current.sourceResponseId == expected.sourceResponseId &&
            current.sourcePackage == expected.sourcePackage &&
            current.destinationPackage == expected.destinationPackage &&
            current.resetEpoch == expected.resetEpoch &&
            current.resetDisposition == WorkflowResetDisposition.NONE &&
            expected.resetDisposition == WorkflowResetDisposition.NONE

    fun maySave(current: WorkflowSnapshot, incoming: WorkflowSnapshot): Boolean {
        // Workflow identity changes are accepted only by WorkflowStore.startNewWorkflow().
        // Ordinary callbacks can never replace the journal's current execution.
        if (incoming.resetEpoch < current.resetEpoch) return false
        // All ordinary transitions must preserve the exact workflow, execution and endpoint binding.
        if (incoming.workflowId != current.workflowId ||
            incoming.executionId != current.executionId ||
            incoming.sourcePackage != current.sourcePackage ||
            incoming.destinationPackage != current.destinationPackage) return false
        // UNKNOWN is a quarantine state even when it was reached without an explicit Reset.
        // No same-execution callback may silently revive it into an actionable phase.
        if (current.phase == WorkflowPhase.UNKNOWN) {
            return incoming.resetEpoch == current.resetEpoch &&
                incoming.phase == WorkflowPhase.UNKNOWN &&
                incoming.workflowId == current.workflowId &&
                incoming.executionId == current.executionId &&
                incoming.sourceResponseId == current.sourceResponseId &&
                incoming.resetDisposition == current.resetDisposition
        }
        if (current.resetDisposition == WorkflowResetDisposition.PRESERVED_UNRESOLVED) {
            return incoming.resetEpoch == current.resetEpoch &&
                incoming.phase == WorkflowPhase.UNKNOWN &&
                incoming.workflowId == current.workflowId &&
                incoming.executionId == current.executionId &&
                incoming.sourceResponseId == current.sourceResponseId
        }
        if (current.resetDisposition in setOf(
                WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH,
                WorkflowResetDisposition.TERMINAL_STATE_RETAINED
            )) {
            return incoming.resetEpoch == current.resetEpoch &&
                incoming.phase == current.phase &&
                incoming.workflowId == current.workflowId &&
                incoming.executionId == current.executionId &&
                incoming.sourceResponseId == current.sourceResponseId
        }
        return true
    }
}

/**
 * Small durable journal. Reset is a phase-aware disposition transaction, not a destructive clear.
 * SUBMITTING is persisted before dispatch to prevent blind resubmission.
 */
class WorkflowStore(context: Context) {
    companion object {
        private val LOCK = Any()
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

    /** Atomically creates a new execution; ordinary save() cannot change workflow identity. */
    fun startNewWorkflow(snapshot: WorkflowSnapshot): Boolean = synchronized(LOCK) {
        val current = load()
        if (!WorkflowSavePolicy.mayStartNewWorkflow(current, snapshot)) return@synchronized false
        persist(snapshot.copy(
            resetEpoch = current?.resetEpoch ?: 0L,
            resetDisposition = WorkflowResetDisposition.NONE,
            resetRequestedAtEpochMs = 0L
        ))
        true
    }

    fun save(snapshot: WorkflowSnapshot) = synchronized(LOCK) {
        val current = load() ?: return@synchronized
        if (!WorkflowSavePolicy.maySave(current, snapshot)) return@synchronized
        if (snapshot.workflowId != current.workflowId) return@synchronized
        persist(snapshot)
    }

    /**
     * Runs a follow-on side effect only while the exact expected workflow state still owns
     * the journal. Reset and other saves use the same lock, so they cannot slip between
     * the identity/phase check and the side effect.
     */
    fun runIfCurrent(expected: WorkflowSnapshot, action: () -> Unit): Boolean =
        synchronized(LOCK) {
            val current = load() ?: return@synchronized false
            val matches = current.workflowId == expected.workflowId &&
                current.executionId == expected.executionId &&
                current.sourceResponseId == expected.sourceResponseId &&
                current.sourcePackage == expected.sourcePackage &&
                current.destinationPackage == expected.destinationPackage &&
                current.phase == expected.phase &&
                current.resetEpoch == expected.resetEpoch &&
                current.resetDisposition == expected.resetDisposition
            if (!matches) return@synchronized false
            action()
            true
        }

    /**
     * Linearizes the durable dispatch intent, actual Send action, and Reset against one lock.
     * If Reset wins first, the expected pre-dispatch snapshot no longer matches and Send is refused.
     * If dispatch wins, Reset can only observe SUBMITTING_DESTINATION and must quarantine it.
     */
    fun dispatchIfCurrent(expected: WorkflowSnapshot, dispatch: () -> Boolean): WorkflowDispatchResult =
        synchronized(LOCK) {
            val current = load() ?: return@synchronized WorkflowDispatchResult.REFUSED_STALE
            if (!WorkflowSavePolicy.mayDispatch(current, expected)) {
                return@synchronized WorkflowDispatchResult.REFUSED_STALE
            }
            persist(current.copy(phase = WorkflowPhase.SUBMITTING_DESTINATION))
            if (dispatch()) WorkflowDispatchResult.DISPATCHED
            else WorkflowDispatchResult.DISPATCH_REJECTED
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