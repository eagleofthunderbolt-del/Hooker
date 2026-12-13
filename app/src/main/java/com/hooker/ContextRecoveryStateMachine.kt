package com.hooker

/**
 * Pure fail-closed policy for context-exhaustion recovery.
 *
 * This class does not identify Android profiles or click UI controls. Callers must
 * supply independently verified profile bindings and real structural observations.
 * It guarantees ordering once those observations are supplied.
 */
internal enum class RecoveryPhase {
    WAITING_FOR_EXTRACTION,
    SOURCE_EXTRACTED,
    PAYLOAD_PRESERVED,
    TRANSFER_ATTEMPTED,
    DESTINATION_ACCEPTED,
    NEW_CHAT_ACTION_REQUESTED,
    NEW_CHAT_CONFIRMED,
    HALTED
}

internal enum class ProfileSlot { PERSONAL, WORK }

internal enum class ProfileIdentityEvidence {
    VERIFIED_ANDROID_USER,
    UNVERIFIED
}

internal data class ProfileWindowBinding(
    val slot: ProfileSlot,
    val packageName: String,
    val windowId: Int,
    val androidUserId: Int?,
    val identityEvidence: ProfileIdentityEvidence
) {
    val isVerified: Boolean
        get() = packageName.isNotBlank() &&
            windowId >= 0 &&
            androidUserId != null &&
            androidUserId >= 0 &&
            identityEvidence == ProfileIdentityEvidence.VERIFIED_ANDROID_USER
}

internal data class NewChatResetEvidence(
    val sameProfileBinding: Boolean,
    val resetConversationObserved: Boolean,
    val composerReady: Boolean,
    val previousConversationAbsent: Boolean
) {
    val isPositive: Boolean
        get() = sameProfileBinding &&
            resetConversationObserved &&
            composerReady &&
            previousConversationAbsent
}

internal class ContextRecoveryStateMachine(
    private val source: ProfileWindowBinding,
    private val destination: ProfileWindowBinding,
    private val exhausted: ProfileWindowBinding
) {
    companion object {
        const val MAX_PAYLOAD_CHARS = 4_000
    }

    var phase: RecoveryPhase = RecoveryPhase.WAITING_FOR_EXTRACTION
        private set

    private var preservedPayload: String? = null
    private var transferAttemptCount = 0

    init {
        if (!source.isVerified || !destination.isVerified || !exhausted.isVerified ||
            source.slot == destination.slot ||
            source.androidUserId == destination.androidUserId ||
            exhausted != source && exhausted != destination
        ) {
            phase = RecoveryPhase.HALTED
        }
    }

    /** Complete extraction is required before the payload can be preserved. */
    fun recordExtraction(payload: String, extractionComplete: Boolean): Boolean {
        if (phase != RecoveryPhase.WAITING_FOR_EXTRACTION) return false
        if (!extractionComplete || payload.isBlank() || payload.length > MAX_PAYLOAD_CHARS) {
            halt()
            return false
        }
        preservedPayload = payload
        phase = RecoveryPhase.SOURCE_EXTRACTED
        return true
    }

    /** The immutable exact payload must be preserved before any transfer attempt. */
    fun confirmPayloadPreserved(payload: String): Boolean {
        if (phase != RecoveryPhase.SOURCE_EXTRACTED) return false
        if (payload.isBlank() || payload != preservedPayload) {
            halt()
            return false
        }
        phase = RecoveryPhase.PAYLOAD_PRESERVED
        return true
    }

    /** Exactly one attempt is permitted. An uncertain result is terminal. */
    fun recordTransferAttempt(): Boolean {
        if (phase != RecoveryPhase.PAYLOAD_PRESERVED || transferAttemptCount != 0) return false
        transferAttemptCount++
        phase = RecoveryPhase.TRANSFER_ATTEMPTED
        return true
    }

    fun recordDestinationAcceptance(evidence: UiAcceptanceEvidence): Boolean {
        if (phase != RecoveryPhase.TRANSFER_ATTEMPTED) return false
        if (!evidence.isPositive) {
            halt()
            return false
        }
        phase = RecoveryPhase.DESTINATION_ACCEPTED
        return true
    }

    /**
     * Authorizes a single New Chat action only on the previously identified
     * exhausted profile/window, and only after destination acceptance.
     */
    fun requestNewChat(target: ProfileWindowBinding): Boolean {
        if (phase != RecoveryPhase.DESTINATION_ACCEPTED) return false
        if (target != exhausted || !target.isVerified) {
            halt()
            return false
        }
        phase = RecoveryPhase.NEW_CHAT_ACTION_REQUESTED
        return true
    }

    fun confirmNewChatReset(evidence: NewChatResetEvidence): Boolean {
        if (phase != RecoveryPhase.NEW_CHAT_ACTION_REQUESTED) return false
        if (!evidence.isPositive) {
            halt()
            return false
        }
        phase = RecoveryPhase.NEW_CHAT_CONFIRMED
        return true
    }

    /** Cancellation is terminal; no action can resume from HALTED. */
    fun cancel() {
        if (phase != RecoveryPhase.NEW_CHAT_CONFIRMED) halt()
    }

    fun preservedPayloadOrNull(): String? = preservedPayload

    internal fun transferAttemptsForTest(): Int = transferAttemptCount

    private fun halt() {
        phase = RecoveryPhase.HALTED
    }
}
