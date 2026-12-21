package com.hooker

/** A profile key includes the integration surface; browser package alone is never a web identity. */
sealed class IntegrationIdentity {
    data class AndroidApp(val packageName: String) : IntegrationIdentity() {
        init { require(packageName.isNotBlank()) }
    }
    data class WebApp(val origin: String, val browserPackage: String, val tabContext: String) : IntegrationIdentity() {
        init {
            require(origin.isNotBlank() && browserPackage.isNotBlank() && tabContext.isNotBlank())
        }
    }
}

data class ComposerCandidateEvidence(
    val identity: IntegrationIdentity,
    val expectedIdentity: IntegrationIdentity,
    val editable: Boolean,
    val focusable: Boolean,
    val visible: Boolean,
    val expectedStructuralContext: Boolean,
    val plausibleCurrentGeometry: Boolean,
    val allowlistedPlaceholder: String? = null
)

sealed class ComposerRecognition {
    data class Verified(val supportingPlaceholderObserved: Boolean) : ComposerRecognition()
    data class Unknown(val reason: String) : ComposerRecognition()
}

/** Placeholder text is supporting evidence only and is never required after text entry. */
object ChatGptComposerPolicy {
    const val ALLOWLISTED_PLACEHOLDER = "Ask ChatGPT"

    fun recognize(candidate: ComposerCandidateEvidence): ComposerRecognition {
        if (candidate.identity != candidate.expectedIdentity) {
            return ComposerRecognition.Unknown("INTEGRATION_IDENTITY_MISMATCH")
        }
        if (!candidate.visible) return ComposerRecognition.Unknown("NOT_VISIBLE")
        if (!candidate.editable || !candidate.focusable) {
            return ComposerRecognition.Unknown("NOT_AN_EDITABLE_FOCUSABLE_COMPOSER")
        }
        if (!candidate.expectedStructuralContext) {
            return ComposerRecognition.Unknown("STRUCTURAL_CONTEXT_MISMATCH")
        }
        if (!candidate.plausibleCurrentGeometry) {
            return ComposerRecognition.Unknown("GEOMETRY_MISMATCH")
        }
        val placeholder = candidate.allowlistedPlaceholder
            ?.trim()
            ?.takeIf { it.equals(ALLOWLISTED_PLACEHOLDER, ignoreCase = true) }
        return ComposerRecognition.Verified(supportingPlaceholderObserved = placeholder != null)
    }
}
