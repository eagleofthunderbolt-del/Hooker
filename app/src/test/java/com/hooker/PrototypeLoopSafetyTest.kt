package com.hooker

import org.junit.Assert.*
import org.junit.Test

class PrototypeLoopSafetyTest {
    private fun acceptanceEvidence(
        status: AcceptanceStatus = AcceptanceStatus.ACCEPTED,
        targetWindowMatched: Boolean = true,
        baselineEstablished: Boolean = true,
        composerEmpty: Boolean = true,
        newOutgoingMessageObserved: Boolean = true,
        exactPayloadVisible: Boolean = true,
        senderEvidence: SenderEvidence = SenderEvidence.SEMANTIC,
        stableObservations: Int = 2,
        reasonCode: String = "ACCEPTED"
    ) = UiAcceptanceEvidence(
        status = status,
        targetWindowMatched = targetWindowMatched,
        baselineEstablished = baselineEstablished,
        composerEmpty = composerEmpty,
        newOutgoingMessageObserved = newOutgoingMessageObserved,
        exactPayloadVisible = exactPayloadVisible,
        senderEvidence = senderEvidence,
        stableObservations = stableObservations,
        reasonCode = reasonCode
    )

    @Test fun composerClearingAloneCannotAuthorizeTheNextHop() {
        assertFalse(
            acceptanceEvidence(
                status = AcceptanceStatus.AMBIGUOUS,
                targetWindowMatched = false,
                baselineEstablished = false,
                composerEmpty = true,
                newOutgoingMessageObserved = false,
                exactPayloadVisible = false,
                senderEvidence = SenderEvidence.UNKNOWN,
                stableObservations = 0,
                reasonCode = "INSUFFICIENT_EVIDENCE"
            ).isPositive
        )
    }

    @Test fun nextHopRequiresComposerClearAndNewOutgoingMessage() {
        assertTrue(
            acceptanceEvidence(composerEmpty = true, newOutgoingMessageObserved = true).isPositive
        )
        assertFalse(
            acceptanceEvidence(composerEmpty = false, newOutgoingMessageObserved = true).isPositive
        )
    }

    @Test fun generationMustBeObservedBeforeAbsenceCanMeanComplete() {
        val gate = GenerationCompletionGate(requiredIdlePolls = 3)
        assertEquals(GenerationCompletionGate.State.WAITING_FOR_GENERATION, gate.observe(GenerationObservation.IDLE_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.GENERATING, gate.observe(GenerationObservation.GENERATING_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.SETTLING, gate.observe(GenerationObservation.IDLE_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.SETTLING, gate.observe(GenerationObservation.IDLE_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.COMPLETE, gate.observe(GenerationObservation.IDLE_CONFIRMED))
    }

    @Test fun reappearingStopControlResetsTheAbsenceStreak() {
        val gate = GenerationCompletionGate(requiredIdlePolls = 2)
        gate.observe(GenerationObservation.GENERATING_CONFIRMED)
        assertEquals(GenerationCompletionGate.State.SETTLING, gate.observe(GenerationObservation.IDLE_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.GENERATING, gate.observe(GenerationObservation.GENERATING_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.SETTLING, gate.observe(GenerationObservation.IDLE_CONFIRMED))
        assertEquals(GenerationCompletionGate.State.COMPLETE, gate.observe(GenerationObservation.IDLE_CONFIRMED))
    }


    @Test fun unknownControlSnapshotNeverCountsAsIdle() {
        val gate = GenerationCompletionGate(requiredIdlePolls = 2)
        assertEquals(
            GenerationCompletionGate.State.WAITING_FOR_GENERATION,
            gate.observe(GenerationObservation.UNKNOWN)
        )
        assertEquals(
            GenerationCompletionGate.State.GENERATING,
            gate.observe(GenerationObservation.GENERATING_CONFIRMED)
        )
        assertEquals(
            GenerationCompletionGate.State.GENERATING,
            gate.observe(GenerationObservation.UNKNOWN)
        )
        assertEquals(
            GenerationCompletionGate.State.SETTLING,
            gate.observe(GenerationObservation.IDLE_CONFIRMED)
        )
        assertEquals(
            GenerationCompletionGate.State.COMPLETE,
            gate.observe(GenerationObservation.IDLE_CONFIRMED)
        )
    }

    @Test fun conflictingOrMissingControlsAreUnknown() {
        assertEquals(
            GenerationObservation.UNKNOWN,
            GenerationStateObserver.classify(GenerationControlCounts(0, 0, 0))
        )
        assertEquals(
            GenerationObservation.UNKNOWN,
            GenerationStateObserver.classify(GenerationControlCounts(1, 1, 0))
        )
        assertEquals(
            GenerationObservation.GENERATING_CONFIRMED,
            GenerationStateObserver.classify(GenerationControlCounts(1, 0, 0))
        )
        assertEquals(
            GenerationObservation.IDLE_CONFIRMED,
            GenerationStateObserver.classify(GenerationControlCounts(0, 1, 0))
        )
    }

    @Test fun contextLimitScanMustBeCompleteAndIndicatorFree() {
        assertTrue(
            ContextLimitIndicatorScanner.Result(
                hasIndicator = false,
                hasFocusedVisibleEditable = true,
                truncated = false,
                report = "complete"
            ).safeToProceed
        )
        assertFalse(
            ContextLimitIndicatorScanner.Result(
                hasIndicator = true,
                hasFocusedVisibleEditable = true,
                truncated = false,
                report = "indicator"
            ).safeToProceed
        )
        assertFalse(
            ContextLimitIndicatorScanner.Result(
                hasIndicator = false,
                hasFocusedVisibleEditable = true,
                truncated = true,
                report = "truncated"
            ).safeToProceed
        )
        assertFalse(
            ContextLimitIndicatorScanner.Result(
                hasIndicator = false,
                hasFocusedVisibleEditable = false,
                truncated = true,
                report = "missing root"
            ).safeToProceed
        )
    }

    @Test fun exactPayloadVisibilityAloneCannotAuthorizeNextHop() {
        val evidence = acceptanceEvidence(
            composerEmpty = true,
            newOutgoingMessageObserved = false,
            exactPayloadVisible = true
        )
        assertFalse(evidence.isPositive)
    }

    @Test fun explicitlyAuthorizedGeometricEvidenceCanQualifyWithoutBecomingSemantic() {
        val window = AdapterWindow(
            packageName = "com.openai.chatgpt",
            windowId = 12,
            left = 0,
            top = 0,
            right = 1200,
            bottom = 900
        )
        val candidate = ExtractedMessage(
            text = "candidate",
            sourceWindow = window,
            roleEvidence = RoleEvidence.GEOMETRIC_EXPERIMENTAL
        )
        assertFalse(candidate.roleVerified)
        assertTrue(candidate.eligibleForTransfer)
    }

    @Test fun unknownRoleEvidenceStillFailsClosed() {
        val window = AdapterWindow(
            packageName = "com.deepseek.chat",
            windowId = 14,
            left = 0,
            top = 0,
            right = 1200,
            bottom = 900
        )
        val candidate = ExtractedMessage(
            text = "candidate",
            sourceWindow = window,
            roleEvidence = RoleEvidence.UNKNOWN
        )
        assertFalse(candidate.roleVerified)
        assertFalse(candidate.eligibleForTransfer)
    }

    @Test fun semanticEvidenceIsTheOnlyRoleVerifiedState() {
        val window = AdapterWindow(
            packageName = "com.deepseek.chat",
            windowId = 13,
            left = 0,
            top = 0,
            right = 1200,
            bottom = 900
        )
        val candidate = ExtractedMessage(
            text = "candidate",
            sourceWindow = window,
            roleEvidence = RoleEvidence.SEMANTIC
        )
        assertTrue(candidate.roleVerified)
        assertTrue(candidate.eligibleForTransfer)
    }

    @Test fun cancellationDoesNotInterruptAnActiveMutation() {
        val token = GracefulCancellationToken()
        assertTrue(token.beginUiMutation())
        token.requestCancel()
        assertFalse(token.shouldStopBetweenOperations())
        assertTrue(token.isUiMutationInProgress)
        token.endUiMutation()
        assertTrue(token.shouldStopBetweenOperations())
        assertFalse(token.beginUiMutation())
    }

    @Test fun cancellationPreventsStartingANewMutation() {
        val token = GracefulCancellationToken()
        token.requestCancel()
        assertFalse(token.beginUiMutation())
    }

    @Test fun newVisibleAccessibleTextRequiresIncreasedMessageCountAndNewFingerprint() {
        val old = "Earlier assistant answer"
        val baseline = MessageEvidenceFilter.baseline(4, listOf(old))
        val candidate = MessageCandidate("android.widget.TextView", true, "A genuinely new response")
        val evidence = MessageEvidenceFilter.evaluate(baseline, 5, candidate)
        assertTrue(evidence.accepted)
    }

    @Test fun statusBannerIsRejectedEvenWhenNewAndVisible() {
        val baseline = MessageEvidenceFilter.baseline(4, emptyList())
        val candidate = MessageCandidate("android.widget.TextView", true, "Network error: try again")
        val evidence = MessageEvidenceFilter.evaluate(baseline, 5, candidate)
        assertFalse(evidence.accepted)
        assertFalse(evidence.candidateIsNotUiStatus)
    }

    @Test fun noCountIncreaseCannotBeMistakenForNewMessage() {
        val baseline = MessageEvidenceFilter.baseline(4, emptyList())
        val candidate = MessageCandidate("android.widget.TextView", true, "New-looking text")
        val evidence = MessageEvidenceFilter.evaluate(baseline, 4, candidate)
        assertFalse(evidence.accepted)
        assertFalse(evidence.countIncreased)
    }

    @Test fun baselineFingerprintCannotBeReacceptedAsNew() {
        val old = "Previously visible answer"
        val baseline = MessageEvidenceFilter.baseline(4, listOf(old))
        val candidate = MessageCandidate("android.widget.TextView", true, old)
        val evidence = MessageEvidenceFilter.evaluate(baseline, 5, candidate)
        assertFalse(evidence.accepted)
        assertFalse(evidence.candidateIsNew)
    }

    @Test fun missingClassAndInvisibleNodesAreRejected() {
        val baseline = MessageEvidenceFilter.baseline(0, emptyList())
        val virtualComposeNode = MessageCandidate("android.view.View", true, "Response")
        val missingClass = MessageCandidate(null, true, "Response")
        val invisible = MessageCandidate("android.view.View", false, "Response")
        assertTrue(MessageEvidenceFilter.evaluate(baseline, 1, virtualComposeNode).accepted)
        assertFalse(MessageEvidenceFilter.evaluate(baseline, 1, missingClass).accepted)
        assertFalse(MessageEvidenceFilter.evaluate(baseline, 1, invisible).accepted)
    }
}
