package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAppClassifierTest {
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
        val agogo = TargetAppClassifier.Candidate(
            "agogo.browser", "Agogo Browser", TargetAppClassifier.Role.AGOGO_BROWSER)
        val chatGpt = TargetAppClassifier.Candidate(
            "com.openai.chatgpt", "ChatGPT", TargetAppClassifier.Role.CHATGPT_ANDROID)
        val selected = TargetAppClassifier.uniqueEndpoints(listOf(agogo, chatGpt))
        assertEquals(agogo, selected?.get(TargetAppClassifier.Role.AGOGO_BROWSER))
        assertEquals(chatGpt, selected?.get(TargetAppClassifier.Role.CHATGPT_ANDROID))
    }

    @Test fun duplicateCandidatesForEitherRoleDisableDiscovery() {
        val agogo = TargetAppClassifier.Candidate(
            "agogo.browser", "Agogo Browser", TargetAppClassifier.Role.AGOGO_BROWSER)
        val duplicateAgogo = agogo.copy(label = "Agogo")
        val chatGpt = TargetAppClassifier.Candidate(
            "com.openai.chatgpt", "ChatGPT", TargetAppClassifier.Role.CHATGPT_ANDROID)
        assertNull(TargetAppClassifier.uniqueEndpoints(listOf(agogo, duplicateAgogo, chatGpt)))
    }

    @Test fun missingRoleDisablesDiscovery() {
        val agogo = TargetAppClassifier.Candidate(
            "agogo.browser", "Agogo Browser", TargetAppClassifier.Role.AGOGO_BROWSER)
        assertNull(TargetAppClassifier.uniqueEndpoints(listOf(agogo)))
        assertTrue(TargetAppClassifier.uniqueEndpoints(emptyList()) == null)
    }
}
