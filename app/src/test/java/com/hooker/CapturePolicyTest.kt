package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureEligibilityTest {
    private val targets = setOf("com.openai.chatgpt", "com.deepseek.chat")
    @Test fun acceptsMatchingTargetEventAndRootPackages() {
        assertTrue(CaptureEligibility.isMatchingTarget("com.openai.chatgpt", "com.openai.chatgpt", targets))
    }
    @Test fun rejectsEventFromNonTargetPackage() {
        assertFalse(CaptureEligibility.isMatchingTarget("com.example.other", "com.example.other", targets))
    }
    @Test fun rejectsRootFromDifferentPackageThanEvent() {
        assertFalse(CaptureEligibility.isMatchingTarget("com.openai.chatgpt", "com.hooker", targets))
    }
    @Test fun rejectsMissingEventOrRootIdentity() {
        assertFalse(CaptureEligibility.isMatchingTarget(null, "com.openai.chatgpt", targets))
        assertFalse(CaptureEligibility.isMatchingTarget("com.openai.chatgpt", null, targets))
        assertFalse(CaptureEligibility.isMatchingTarget("", "com.openai.chatgpt", targets))
        assertFalse(CaptureEligibility.isMatchingTarget("com.openai.chatgpt", "", targets))
    }
}

class CaptureLifecycleTest {
    @Test fun interruptionDisarmsArmedCaptureWithDistinctTerminalStatus() {
        assertEquals(CaptureStatus.FAILED_SERVICE_INTERRUPTED, CaptureLifecycle.interruptionStatus(CaptureStatus.ARMED))
    }
    @Test fun interruptionAlsoTerminatesCaptureWaitingForRoot() {
        assertEquals(CaptureStatus.FAILED_SERVICE_INTERRUPTED, CaptureLifecycle.interruptionStatus(CaptureStatus.WAITING_FOR_ROOT))
    }
    @Test fun interruptionDoesNotOverwriteCompletedOrAlreadyFailedStatus() {
        assertEquals(CaptureStatus.CAPTURED_PANE_UNVERIFIED, CaptureLifecycle.interruptionStatus(CaptureStatus.CAPTURED_PANE_UNVERIFIED))
        assertEquals(CaptureStatus.FAILED_ROOT_VALIDATION, CaptureLifecycle.interruptionStatus(CaptureStatus.FAILED_ROOT_VALIDATION))
    }
}

class RootRetryPolicyTest {
    @Test fun retriesUntilFifthFailureThenTerminates() {
        val policy = RootRetryPolicy(maxAttempts = 5)
        repeat(4) { assertFalse(policy.recordFailure()) }
        assertTrue(policy.recordFailure())
        assertEquals(5, policy.attemptCount)
    }
    @Test fun remainsTerminalAfterLimit() {
        val policy = RootRetryPolicy(maxAttempts = 2)
        assertFalse(policy.recordFailure())
        assertTrue(policy.recordFailure())
        assertTrue(policy.recordFailure())
        assertEquals(2, policy.attemptCount)
    }
    @Test fun resetStartsANewCaptureAttemptWindow() {
        val policy = RootRetryPolicy(maxAttempts = 2)
        assertFalse(policy.recordFailure())
        policy.reset()
        assertEquals(0, policy.attemptCount)
        assertFalse(policy.recordFailure())
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveAttemptLimit() { RootRetryPolicy(maxAttempts = 0) }
}
