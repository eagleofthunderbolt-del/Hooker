package com.hooker

/**
 * Explicit role/profile configuration for the first GPT-to-GPT topology.
 *
 * This is a policy contract only. A binding is usable only when a future
 * platform resolver supplies independently verified Android user/profile
 * evidence. Accessibility window IDs and package names alone are insufficient.
 */
internal enum class GptAgentRole { IMPLEMENTER, REVIEWER }
internal enum class AndroidProfileSlot { PERSONAL, WORK }
internal enum class AndroidProfileEvidence {
    VERIFIED_ANDROID_USER_AND_PROFILE_TYPE,
    UNVERIFIED
}

internal data class GptAgentProfileBinding(
    val role: GptAgentRole,
    val profileSlot: AndroidProfileSlot,
    val packageName: String,
    val androidUserId: Int?,
    val windowId: Int,
    val evidence: AndroidProfileEvidence
) {
    val isVerified: Boolean
        get() = packageName == CHATGPT_PACKAGE &&
            androidUserId != null && androidUserId >= 0 &&
            windowId >= 0 &&
            evidence == AndroidProfileEvidence.VERIFIED_ANDROID_USER_AND_PROFILE_TYPE

    companion object {
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    }
}

/** Validates the explicit role assignment; never infers roles from active-window order. */
internal object GptAgentProfileConfiguration {
    fun validate(
        implementer: GptAgentProfileBinding,
        reviewer: GptAgentProfileBinding
    ): String? {
        if (implementer.role != GptAgentRole.IMPLEMENTER ||
            reviewer.role != GptAgentRole.REVIEWER
        ) return "ROLE_ASSIGNMENT_INVALID"
        if (!implementer.isVerified || !reviewer.isVerified) {
            return "ANDROID_PROFILE_IDENTITY_UNVERIFIED"
        }
        if (implementer.profileSlot == reviewer.profileSlot ||
            implementer.androidUserId == reviewer.androidUserId
        ) return "GPT_PROFILES_NOT_ISOLATED"
        if (implementer.packageName != reviewer.packageName) {
            return "GPT_PACKAGE_MISMATCH"
        }
        return null
    }
}

internal data class GptReviewerDeliveryEvidence(
    val targetProfileMatched: Boolean,
    val targetWindowMatched: Boolean,
    val baselineEstablished: Boolean,
    val composerEmpty: Boolean,
    val newOutgoingMessageObserved: Boolean,
    val exactPayloadVisibleInMessageItem: Boolean,
    val senderSemanticallyVerified: Boolean,
    val stableObservations: Int,
    val outcomeUnambiguous: Boolean
) {
    val isPositive: Boolean
        get() = targetProfileMatched && targetWindowMatched &&
            baselineEstablished && composerEmpty && newOutgoingMessageObserved &&
            exactPayloadVisibleInMessageItem && senderSemanticallyVerified &&
            stableObservations >= 2 && outcomeUnambiguous
}

internal enum class GptLoopPhase {
    READY,
    TASK_AUTHORIZED,
    IMPLEMENTER_RESPONSE_CAPTURED,
    HANDOFF_PAYLOAD_PRESERVED,
    REVIEWER_SUBMISSION_ATTEMPTED,
    REVIEWER_CONTEXT_ACCEPTED,
    REVIEW_ACCEPTED,
    CORRECTION_REQUIRED,
    HALTED
}

internal enum class IndependentReviewDecision { ACCEPTED, REJECTED, AMBIGUOUS }

/**
 * One task / one reviewer handoff at a time. No Android actions are performed here.
 * Callers must provide verified profile bindings and observed UI evidence.
 */
internal class GptToGptLoopStateMachine(
    private val implementer: GptAgentProfileBinding,
    private val reviewer: GptAgentProfileBinding
) {
    companion object {
        const val MAX_TASK_CHARS = 8_000
        const val MAX_HANDOFF_CHARS = 16_000
    }

    var phase: GptLoopPhase = if (
        GptAgentProfileConfiguration.validate(implementer, reviewer) == null
    ) GptLoopPhase.READY else GptLoopPhase.HALTED
        private set

    private var taskId: String? = null
    private var authorizedTask: String? = null
    private var implementerResponse: String? = null
    private var preservedHandoff: String? = null
    private var reviewerSubmissionAttempts = 0
    private var correctionCycle = 0

    fun authorizeTask(id: String, task: String, ownerAuthorized: Boolean): Boolean {
        if (phase != GptLoopPhase.READY || !ownerAuthorized ||
            id.isBlank() || task.isBlank() || task.length > MAX_TASK_CHARS
        ) return false
        taskId = id
        authorizedTask = task
        phase = GptLoopPhase.TASK_AUTHORIZED
        return true
    }

    fun recordImplementerResponse(response: String, extractionComplete: Boolean): Boolean {
        if (phase != GptLoopPhase.TASK_AUTHORIZED &&
            phase != GptLoopPhase.CORRECTION_REQUIRED
        ) return false
        if (!extractionComplete || response.isBlank() || response.length > MAX_HANDOFF_CHARS) {
            halt()
            return false
        }
        implementerResponse = response
        preservedHandoff = null
        reviewerSubmissionAttempts = 0
        phase = GptLoopPhase.IMPLEMENTER_RESPONSE_CAPTURED
        return true
    }

    /** Exact handoff includes task ID, task, response, and evidence supplied by caller. */
    fun preserveExactHandoff(payload: String): Boolean {
        if (phase != GptLoopPhase.IMPLEMENTER_RESPONSE_CAPTURED) return false
        if (payload.isBlank() || payload.length > MAX_HANDOFF_CHARS ||
            implementerResponse.isNullOrBlank() ||
            !payload.contains(taskId.orEmpty()) ||
            !payload.contains(authorizedTask.orEmpty()) ||
            !payload.contains(implementerResponse.orEmpty())
        ) {
            halt()
            return false
        }
        preservedHandoff = payload
        phase = GptLoopPhase.HANDOFF_PAYLOAD_PRESERVED
        return true
    }

    /** A single reviewer submission attempt is allowed for this exact payload. */
    fun recordReviewerSubmissionAttempt(exactPayload: String): Boolean {
        if (phase != GptLoopPhase.HANDOFF_PAYLOAD_PRESERVED ||
            reviewerSubmissionAttempts != 0 ||
            exactPayload != preservedHandoff
        ) return false
        reviewerSubmissionAttempts++
        phase = GptLoopPhase.REVIEWER_SUBMISSION_ATTEMPTED
        return true
    }

    /** UI acceptance means the reviewer received the payload, not that it agreed. */
    fun recordReviewerContextAcceptance(evidence: GptReviewerDeliveryEvidence): Boolean {
        if (phase != GptLoopPhase.REVIEWER_SUBMISSION_ATTEMPTED) return false
        if (!evidence.isPositive) {
            halt() // Includes ambiguous and timed-out submissions: never auto-resend.
            return false
        }
        phase = GptLoopPhase.REVIEWER_CONTEXT_ACCEPTED
        return true
    }

    /** Reviewer must supply its own decision and rationale after independently inspecting evidence. */
    fun recordIndependentReview(
        decision: IndependentReviewDecision,
        rationale: String,
        inspectedEvidence: Boolean
    ): Boolean {
        if (phase != GptLoopPhase.REVIEWER_CONTEXT_ACCEPTED) return false
        if (!inspectedEvidence || rationale.isBlank()) {
            halt()
            return false
        }
        when (decision) {
            IndependentReviewDecision.ACCEPTED -> phase = GptLoopPhase.REVIEW_ACCEPTED
            IndependentReviewDecision.REJECTED -> {
                correctionCycle++
                phase = GptLoopPhase.CORRECTION_REQUIRED
            }
            IndependentReviewDecision.AMBIGUOUS -> halt()
        }
        return phase != GptLoopPhase.HALTED
    }

    /** Starts a new implementation response cycle after a reviewer rejection; no submission is retried. */
    fun beginCorrectionCycle(ownerAuthorized: Boolean): Boolean {
        if (phase != GptLoopPhase.CORRECTION_REQUIRED || !ownerAuthorized) return false
        implementerResponse = null
        preservedHandoff = null
        phase = GptLoopPhase.TASK_AUTHORIZED
        return true
    }

    fun taskIdOrNull(): String? = taskId
    fun correctionCycleForTest(): Int = correctionCycle
    fun submissionAttemptsForTest(): Int = reviewerSubmissionAttempts
    fun preservedHandoffOrNull(): String? = preservedHandoff

    private fun halt() {
        phase = GptLoopPhase.HALTED
    }
}
