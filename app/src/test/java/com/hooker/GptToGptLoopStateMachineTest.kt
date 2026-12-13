package com.hooker

import org.junit.Assert.*
import org.junit.Test

class GptToGptLoopStateMachineTest {
    private val implementer = GptAgentProfileBinding(
        GptAgentRole.IMPLEMENTER, AndroidProfileSlot.PERSONAL,
        GptAgentProfileBinding.CHATGPT_PACKAGE, 0, 11,
        AndroidProfileEvidence.VERIFIED_ANDROID_USER_AND_PROFILE_TYPE
    )
    private val reviewer = GptAgentProfileBinding(
        GptAgentRole.REVIEWER, AndroidProfileSlot.WORK,
        GptAgentProfileBinding.CHATGPT_PACKAGE, 10, 22,
        AndroidProfileEvidence.VERIFIED_ANDROID_USER_AND_PROFILE_TYPE
    )
    private fun machine() = GptToGptLoopStateMachine(implementer, reviewer)

    private fun acceptance() = GptReviewerDeliveryEvidence(
        targetProfileMatched = true,
        targetWindowMatched = true,
        baselineEstablished = true,
        composerEmpty = true,
        newOutgoingMessageObserved = true,
        exactPayloadVisibleInMessageItem = true,
        senderSemanticallyVerified = true,
        stableObservations = 2,
        outcomeUnambiguous = true
    )

    private fun prepareHandoff(m: GptToGptLoopStateMachine): String {
        val response = "Implementation response with tests and evidence."
        assertTrue(m.authorizeTask("HEI-TEST-1", "Implement the authorized task.", true))
        assertTrue(m.recordImplementerResponse(response, true))
        val payload = "TASK ID: HEI-TEST-1\nTASK: Implement the authorized task.\nIMPLEMENTER RESPONSE: $response"
        assertTrue(m.preserveExactHandoff(payload))
        return payload
    }

    @Test fun explicitPersonalImplementerAndWorkReviewerConfigurationIsRequired() {
        assertNull(GptAgentProfileConfiguration.validate(implementer, reviewer))
        assertEquals(
            "ANDROID_PROFILE_IDENTITY_UNVERIFIED",
            GptAgentProfileConfiguration.validate(
                implementer.copy(evidence = AndroidProfileEvidence.UNVERIFIED), reviewer
            )
        )
        assertEquals(
            "GPT_PROFILES_NOT_ISOLATED",
            GptAgentProfileConfiguration.validate(
                implementer, reviewer.copy(androidUserId = 0, profileSlot = AndroidProfileSlot.PERSONAL)
            )
        )
        assertEquals(
            "ROLE_ASSIGNMENT_INVALID",
            GptAgentProfileConfiguration.validate(
                implementer.copy(role = GptAgentRole.REVIEWER), reviewer
            )
        )
    }

    @Test fun noOwnerAuthorizationMeansNoTaskStarts() {
        val m = machine()
        assertFalse(m.authorizeTask("T1", "Do work", false))
        assertEquals(GptLoopPhase.READY, m.phase)
    }

    @Test fun fullHandoffRequiresPreservationAndPositiveReviewerAcceptance() {
        val m = machine()
        val payload = prepareHandoff(m)
        assertEquals(GptLoopPhase.HANDOFF_PAYLOAD_PRESERVED, m.phase)
        assertTrue(m.recordReviewerSubmissionAttempt(payload))
        assertFalse(m.recordReviewerSubmissionAttempt(payload))
        assertTrue(m.recordReviewerContextAcceptance(acceptance()))
        assertTrue(m.recordIndependentReview(
            IndependentReviewDecision.ACCEPTED, "Inspected diff and test evidence.", true
        ))
        assertEquals(GptLoopPhase.REVIEW_ACCEPTED, m.phase)
        assertEquals(1, m.submissionAttemptsForTest())
    }

    @Test fun uncertainOrRejectedUiSubmissionHaltsAndCannotBeRetried() {
        listOf(false, true, false)
            .forEach { isUncertain ->
                val m = machine()
                val payload = prepareHandoff(m)
                assertTrue(m.recordReviewerSubmissionAttempt(payload))
                assertFalse(m.recordReviewerContextAcceptance(acceptance().copy(
                    outcomeUnambiguous = status == AcceptanceStatus.ACCEPTED,
                    exactPayloadVisibleInMessageItem = status == AcceptanceStatus.ACCEPTED
                )))
                assertEquals(GptLoopPhase.HALTED, m.phase)
                assertFalse(m.recordReviewerSubmissionAttempt(payload))
                assertEquals(1, m.submissionAttemptsForTest())
            }
    }

    @Test fun payloadMismatchAndIncompleteResponseHalt() {
        val m = machine()
        assertTrue(m.authorizeTask("T1", "Do work", true))
        assertFalse(m.recordImplementerResponse("partial", false))
        assertEquals(GptLoopPhase.HALTED, m.phase)

        val second = machine()
        assertTrue(second.authorizeTask("T1", "Do work", true))
        assertTrue(second.recordImplementerResponse("response", true))
        assertFalse(second.preserveExactHandoff("payload omits response and task id"))
        assertEquals(GptLoopPhase.HALTED, second.phase)
    }

    @Test fun reviewerRejectionReturnsToImplementerOnlyThroughAuthorizedCorrectionCycle() {
        val m = machine()
        var payload = prepareHandoff(m)
        assertTrue(m.recordReviewerSubmissionAttempt(payload))
        assertTrue(m.recordReviewerContextAcceptance(acceptance()))
        assertTrue(m.recordIndependentReview(
            IndependentReviewDecision.REJECTED, "Missing regression test.", true
        ))
        assertEquals(GptLoopPhase.CORRECTION_REQUIRED, m.phase)
        assertFalse(m.beginCorrectionCycle(false))
        assertTrue(m.beginCorrectionCycle(true))
        assertTrue(m.recordImplementerResponse("Corrected response with regression test.", true))
        payload = "TASK ID: HEI-TEST-1\nTASK: Implement the authorized task.\nIMPLEMENTER RESPONSE: Corrected response with regression test."
        assertTrue(m.preserveExactHandoff(payload))
        assertTrue(m.recordReviewerSubmissionAttempt(payload))
        assertEquals(1, m.correctionCycleForTest())
    }

    @Test fun ambiguousReviewerVerdictHalts() {
        val m = machine()
        val payload = prepareHandoff(m)
        assertTrue(m.recordReviewerSubmissionAttempt(payload))
        assertTrue(m.recordReviewerContextAcceptance(acceptance()))
        assertFalse(m.recordIndependentReview(
            IndependentReviewDecision.AMBIGUOUS, "Evidence is inconclusive.", true
        ))
        assertEquals(GptLoopPhase.HALTED, m.phase)
    }

    @Test fun reviewerCannotDecideWithoutIndependentEvidence() {
        val m = machine()
        val payload = prepareHandoff(m)
        assertTrue(m.recordReviewerSubmissionAttempt(payload))
        assertTrue(m.recordReviewerContextAcceptance(acceptance()))
        assertFalse(m.recordIndependentReview(
            IndependentReviewDecision.ACCEPTED, "Looks good.", false
        ))
        assertEquals(GptLoopPhase.HALTED, m.phase)
    }
}
