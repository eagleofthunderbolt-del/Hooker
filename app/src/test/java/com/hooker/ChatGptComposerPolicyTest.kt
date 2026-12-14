package com.hooker

import org.junit.Assert.*
import org.junit.Test

class ChatGptComposerPolicyTest {
    private val android = IntegrationIdentity.AndroidApp("com.openai.chatgpt")
    private val web = IntegrationIdentity.WebApp(
        origin = "https://chatgpt.com",
        browserPackage = "com.android.chrome",
        tabContext = "tab-42"
    )

    private fun candidate(
        identity: IntegrationIdentity = android,
        expected: IntegrationIdentity = android,
        editable: Boolean = true,
        focusable: Boolean = true,
        visible: Boolean = true,
        structure: Boolean = true,
        geometry: Boolean = true,
        placeholder: String? = "Ask ChatGPT"
    ) = ComposerCandidateEvidence(identity, expected, editable, focusable, visible,
        structure, geometry, placeholder)

    @Test fun placeholderIsSupportingEvidenceOnly() {
        assertEquals(ComposerRecognition.Verified(true),
            ChatGptComposerPolicy.recognize(candidate()))
        assertEquals(ComposerRecognition.Verified(false),
            ChatGptComposerPolicy.recognize(candidate(placeholder = null)))
        assertEquals(ComposerRecognition.Verified(false),
            ChatGptComposerPolicy.recognize(candidate(placeholder = "Some entered prompt")))
    }

    @Test fun matchingPlaceholderCannotOverrideNonComposerStructure() {
        assertEquals(ComposerRecognition.Unknown("NOT_AN_EDITABLE_FOCUSABLE_COMPOSER"),
            ChatGptComposerPolicy.recognize(candidate(editable = false)))
        assertEquals(ComposerRecognition.Unknown("STRUCTURAL_CONTEXT_MISMATCH"),
            ChatGptComposerPolicy.recognize(candidate(structure = false)))
        assertEquals(ComposerRecognition.Unknown("GEOMETRY_MISMATCH"),
            ChatGptComposerPolicy.recognize(candidate(geometry = false)))
    }

    @Test fun matchingTextElsewhereDoesNotBecomeComposer() {
        assertEquals(ComposerRecognition.Unknown("NOT_VISIBLE"),
            ChatGptComposerPolicy.recognize(candidate(visible = false)))
    }

    @Test fun androidAndWebProfilesAreDistinct() {
        assertNotEquals(android, web)
        assertEquals(ComposerRecognition.Unknown("INTEGRATION_IDENTITY_MISMATCH"),
            ChatGptComposerPolicy.recognize(candidate(identity = android, expected = web)))
        assertEquals(ComposerRecognition.Verified(true),
            ChatGptComposerPolicy.recognize(candidate(identity = web, expected = web)))
    }

    @Test fun webProfilesRequireDistinctOriginAndTabContext() {
        val otherTab = web.copy(tabContext = "tab-43")
        assertEquals(ComposerRecognition.Unknown("INTEGRATION_IDENTITY_MISMATCH"),
            ChatGptComposerPolicy.recognize(candidate(identity = web, expected = otherTab)))
    }
}
