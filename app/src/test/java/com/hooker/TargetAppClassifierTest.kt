package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAppClassifierTest {
    private val agogo = TargetAppClassifier.Candidate(
        "agogo.browser", "Agogo Browser", TargetAppClassifier.Role.AGOGO_BROWSER)
    private val chatGpt = TargetAppClassifier.Candidate(
        "com.openai.chatgpt", "ChatGPT", TargetAppClassifier.Role.CHATGPT_ANDROID)

    @Test fun recognizesExactDeviceDerivedEndpointIdentities() {
        assertEquals(TargetAppClassifier.Role.AGOGO_BROWSER,
            TargetAppClassifier.classify("agogo.browser", "Agogo Browser"))
        assertEquals(TargetAppClassifier.Role.CHATGPT_ANDROID,
            TargetAppClassifier.classify("com.openai.chatgpt", "ChatGPT"))
    }

    @Test fun rejectsLabelMatchesFromUnverifiedPackages() {
        assertNull(TargetAppClassifier.classify("com.example.fake", "Agogo Browser"))
        assertNull(TargetAppClassifier.classify("com.example.fake", "ChatGPT"))
        assertNull(TargetAppClassifier.classify("com.openai.chatgpt", "Agogo Browser"))
        assertNull(TargetAppClassifier.classify("agogo.browser", "ChatGPT"))
    }

    @Test fun rejectsMissingUnrelatedAndAmbiguousLabels() {
        assertNull(TargetAppClassifier.classify("agogo.browser", null))
        assertNull(TargetAppClassifier.classify("agogo.browser", ""))
        assertNull(TargetAppClassifier.classify("agogo.browser", "Agogo ChatGPT"))
        assertNull(TargetAppClassifier.classify("com.openai.chatgpt", "Chrome"))
    }

    @Test fun uniqueEndpointsRequiresExactlyOneCandidatePerRole() {
        val selected = TargetAppClassifier.uniqueEndpoints(listOf(agogo, chatGpt))
        assertEquals(agogo, selected?.get(TargetAppClassifier.Role.AGOGO_BROWSER))
        assertEquals(chatGpt, selected?.get(TargetAppClassifier.Role.CHATGPT_ANDROID))
    }

    @Test fun duplicateAgogoCandidatesDisableDiscovery() {
        assertNull(TargetAppClassifier.uniqueEndpoints(listOf(agogo, agogo.copy(label = "Agogo"), chatGpt)))
    }

    @Test fun duplicateChatGptCandidatesDisableDiscovery() {
        assertNull(TargetAppClassifier.uniqueEndpoints(listOf(agogo, chatGpt, chatGpt.copy(label = "ChatGPT Android"))))
    }

    @Test fun missingRoleDisablesDiscovery() {
        assertNull(TargetAppClassifier.uniqueEndpoints(listOf(agogo)))
        assertTrue(TargetAppClassifier.uniqueEndpoints(emptyList()) == null)
    }
}
