package com.hooker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetApplicationsTest {
    @Test
    fun acceptsOfficialChatGptAndDeepSeekPackages() {
        assertTrue(TargetApplications.isSupportedPackage(TargetApplications.CHATGPT_PACKAGE))
        assertTrue(TargetApplications.isSupportedPackage(TargetApplications.DEEPSEEK_PACKAGE))
    }

    @Test
    fun rejectsLookalikePackagesEvenIfTheirLabelsCouldMatch() {
        assertFalse(TargetApplications.isSupportedPackage("com.example.chatgpt"))
        assertFalse(TargetApplications.isSupportedPackage("com.deepseek.clone"))
        assertFalse(TargetApplications.isSupportedPackage("com.example.openai.chatgpt"))
    }

    @Test
    fun rejectsMissingPackageIdentity() {
        assertFalse(TargetApplications.isSupportedPackage(null))
        assertFalse(TargetApplications.isSupportedPackage(""))
        assertFalse(TargetApplications.isSupportedPackage(" "))
    }
}
