package com.hooker.diagnostics

object EvidenceDecision {
    fun responseCompletion(identityObserved: Boolean, boundariesObserved: Boolean, generationComplete: Boolean) =
        if (identityObserved && boundariesObserved && generationComplete) ObservationClass.OBSERVED
        else ObservationClass.UNKNOWN

    fun submissionVerified(outgoingMessageAnchor: Boolean, exactContentMatch: Boolean, uniqueIdentity: Boolean) =
        if (outgoingMessageAnchor && exactContentMatch && uniqueIdentity) ObservationClass.OBSERVED
        else ObservationClass.UNKNOWN
}

object PrivacyPolicy {
    fun storedValue(value: String, explicitlyAuthorized: Boolean): String? =
        if (explicitlyAuthorized) value else null
}
