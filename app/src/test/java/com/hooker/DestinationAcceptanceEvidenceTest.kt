package com.hooker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationAcceptanceEvidenceTest {
    private fun evidence(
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

    @Test
    fun onlyCompleteSemanticStableEvidenceCanBePositive() {
        assertTrue(evidence().isPositive)
    }

    @Test
    fun composerClearingAloneIsNotAcceptance() {
        assertFalse(evidence(newOutgoingMessageObserved = false).isPositive)
    }

    @Test
    fun visiblePayloadWithoutOutgoingContainerIsNotAcceptance() {
        assertFalse(
            evidence(
                newOutgoingMessageObserved = false,
                exactPayloadVisible = true,
                reasonCode = "OUTGOING_MESSAGE_CONTAINER_NOT_SEMANTICALLY_IDENTIFIED"
            ).isPositive
        )
    }

    @Test
    fun geometricSenderEvidenceCannotAuthorizeAcceptance() {
        assertFalse(
            evidence(senderEvidence = SenderEvidence.GEOMETRIC_EXPERIMENTAL).isPositive
        )
    }

    @Test
    fun unknownSenderEvidenceCannotAuthorizeAcceptance() {
        assertFalse(evidence(senderEvidence = SenderEvidence.UNKNOWN).isPositive)
    }

    @Test
    fun unstableEvidenceCannotAuthorizeAcceptance() {
        assertFalse(evidence(stableObservations = 1).isPositive)
    }

    @Test
    fun missingBaselineCannotAuthorizeAcceptance() {
        assertFalse(evidence(baselineEstablished = false).isPositive)
    }

    @Test
    fun changedTargetWindowCannotAuthorizeAcceptance() {
        assertFalse(evidence(targetWindowMatched = false).isPositive)
    }

    @Test
    fun ambiguousRejectedAndTimedOutStatusesCannotBePositive() {
        assertFalse(evidence(status = AcceptanceStatus.AMBIGUOUS).isPositive)
        assertFalse(evidence(status = AcceptanceStatus.REJECTED).isPositive)
        assertFalse(evidence(status = AcceptanceStatus.TIMED_OUT).isPositive)
    }

    @Test
    fun statusFlagAloneCannotBypassEvidenceRequirements() {
        assertFalse(
            evidence(
                newOutgoingMessageObserved = false,
                senderEvidence = SenderEvidence.UNKNOWN,
                stableObservations = 0
            ).isPositive
        )
    }
}
