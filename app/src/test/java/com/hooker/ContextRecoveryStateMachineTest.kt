package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextRecoveryStateMachineTest {
    private val personal = ProfileWindowBinding(
        ProfileSlot.PERSONAL, "com.openai.chatgpt", 11, 0,
        ProfileIdentityEvidence.VERIFIED_ANDROID_USER
    )
    private val work = ProfileWindowBinding(
        ProfileSlot.WORK, "com.openai.chatgpt", 22, 10,
        ProfileIdentityEvidence.VERIFIED_ANDROID_USER
    )

    private fun machine(exhausted: ProfileWindowBinding = personal) =
        ContextRecoveryStateMachine(work, personal, exhausted)

    private fun acceptedEvidence() = UiAcceptanceEvidence(
        status = AcceptanceStatus.ACCEPTED,
        targetWindowMatched = true,
        baselineEstablished = true,
        composerEmpty = true,
        newOutgoingMessageObserved = true,
        exactPayloadVisible = true,
        senderEvidence = SenderEvidence.SEMANTIC,
        stableObservations = 2,
        reasonCode = "ACCEPTED"
    )

    private fun reachTransferAttempt(machine: ContextRecoveryStateMachine) {
        assertTrue(machine.recordExtraction("exact source response", true))
        assertTrue(machine.confirmPayloadPreserved("exact source response"))
        assertTrue(machine.recordTransferAttempt())
    }

    @Test
    fun fullVerifiedSequenceAllowsNewChatOnlyAfterAcceptance() {
        val machine = machine()
        reachTransferAttempt(machine)
        assertFalse(machine.requestNewChat(personal))
        assertTrue(machine.recordDestinationAcceptance(acceptedEvidence()))
        assertTrue(machine.requestNewChat(personal))
        assertTrue(machine.confirmNewChatReset(NewChatResetEvidence(true, true, true, true)))
        assertEquals(RecoveryPhase.NEW_CHAT_CONFIRMED, machine.phase)
    }

    @Test
    fun incompleteExtractionHaltsAndPreservesNothing() {
        val machine = machine()
        assertFalse(machine.recordExtraction("partial", false))
        assertEquals(RecoveryPhase.HALTED, machine.phase)
        assertNull(machine.preservedPayloadOrNull())
    }

    @Test
    fun payloadMismatchHaltsBeforeTransfer() {
        val machine = machine()
        assertTrue(machine.recordExtraction("original", true))
        assertFalse(machine.confirmPayloadPreserved("modified"))
        assertEquals(RecoveryPhase.HALTED, machine.phase)
        assertFalse(machine.recordTransferAttempt())
    }

    @Test
    fun duplicateTransferAttemptIsRejected() {
        val machine = machine()
        assertTrue(machine.recordExtraction("payload", true))
        assertTrue(machine.confirmPayloadPreserved("payload"))
        assertTrue(machine.recordTransferAttempt())
        assertFalse(machine.recordTransferAttempt())
        assertEquals(1, machine.transferAttemptsForTest())
    }

    @Test
    fun ambiguousOrTimedOutTransferAcceptanceHaltsWithoutNewChat() {
        listOf(AcceptanceStatus.AMBIGUOUS, AcceptanceStatus.TIMED_OUT,
            AcceptanceStatus.REJECTED).forEach { status ->
            val machine = machine()
            reachTransferAttempt(machine)
            val evidence = acceptedEvidence().copy(status = status)
            assertFalse(machine.recordDestinationAcceptance(evidence))
            assertEquals(RecoveryPhase.HALTED, machine.phase)
            assertFalse(machine.requestNewChat(personal))
        }
    }

    @Test
    fun profileSwapAndUnverifiedIdentityHaltAtConstruction() {
        val swappedUserIds = work.copy(androidUserId = 0)
        val invalid = ContextRecoveryStateMachine(work, swappedUserIds, personal)
        assertEquals(RecoveryPhase.HALTED, invalid.phase)

        val unknownProfile = personal.copy(identityEvidence = ProfileIdentityEvidence.UNVERIFIED)
        assertEquals(RecoveryPhase.HALTED,
            ContextRecoveryStateMachine(work, unknownProfile, unknownProfile).phase)
    }

    @Test
    fun wrongNewChatTargetHalts() {
        val machine = machine()
        reachTransferAttempt(machine)
        assertTrue(machine.recordDestinationAcceptance(acceptedEvidence()))
        assertFalse(machine.requestNewChat(work))
        assertEquals(RecoveryPhase.HALTED, machine.phase)
    }

    @Test
    fun failedNewChatResetVerificationHalts() {
        val machine = machine()
        reachTransferAttempt(machine)
        assertTrue(machine.recordDestinationAcceptance(acceptedEvidence()))
        assertTrue(machine.requestNewChat(personal))
        assertFalse(machine.confirmNewChatReset(NewChatResetEvidence(true, false, true, true)))
        assertEquals(RecoveryPhase.HALTED, machine.phase)
    }

    @Test
    fun cancellationAtEveryPreCompletionPhaseIsTerminal() {
        val stages = listOf(
            RecoveryPhase.WAITING_FOR_EXTRACTION,
            RecoveryPhase.SOURCE_EXTRACTED,
            RecoveryPhase.PAYLOAD_PRESERVED,
            RecoveryPhase.TRANSFER_ATTEMPTED,
            RecoveryPhase.DESTINATION_ACCEPTED,
            RecoveryPhase.NEW_CHAT_ACTION_REQUESTED
        )
        stages.forEach { expected ->
            val machine = machine()
            when (expected) {
                RecoveryPhase.SOURCE_EXTRACTED -> assertTrue(machine.recordExtraction("p", true))
                RecoveryPhase.PAYLOAD_PRESERVED -> {
                    assertTrue(machine.recordExtraction("p", true))
                    assertTrue(machine.confirmPayloadPreserved("p"))
                }
                RecoveryPhase.TRANSFER_ATTEMPTED -> reachTransferAttempt(machine)
                RecoveryPhase.DESTINATION_ACCEPTED -> {
                    reachTransferAttempt(machine)
                    assertTrue(machine.recordDestinationAcceptance(acceptedEvidence()))
                }
                RecoveryPhase.NEW_CHAT_ACTION_REQUESTED -> {
                    reachTransferAttempt(machine)
                    assertTrue(machine.recordDestinationAcceptance(acceptedEvidence()))
                    assertTrue(machine.requestNewChat(personal))
                }
                else -> Unit
            }
            assertEquals(expected, machine.phase)
            machine.cancel()
            assertEquals(RecoveryPhase.HALTED, machine.phase)
            assertFalse(machine.recordTransferAttempt())
            assertFalse(machine.requestNewChat(personal))
        }
    }

    @Test
    fun newChatResetCannotBeConfirmedWithoutActionRequest() {
        val machine = machine()
        assertFalse(machine.confirmNewChatReset(NewChatResetEvidence(true, true, true, true)))
        assertEquals(RecoveryPhase.WAITING_FOR_EXTRACTION, machine.phase)
    }
}
