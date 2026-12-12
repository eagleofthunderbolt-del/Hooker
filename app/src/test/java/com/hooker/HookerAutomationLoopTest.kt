package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HookerAutomationLoopTest {
    private fun validSnapshot() = HookerAutomationLoop.Snapshot(
        sourceChars = 42,
        sourceAgeMillis = 1_000L,
        expectedPackage = "com.openai.chatgpt",
        resolverStatus = "FOUND",
        rootPackage = "com.openai.chatgpt",
        rootWindowId = 12,
        resolvedWindowId = 12,
        rootVisible = true,
        left = 0,
        top = 36,
        right = 1200,
        bottom = 977
    )

    @Test
    fun matchingSourceAndWindowProduceDryRunOnly() {
        val result = HookerAutomationLoop.evaluate(validSnapshot())
        assertEquals("DRY_RUN_READY", result.status)
        assertTrue(result.intendedTransfer)
        assertEquals(12, result.targetWindowId)
    }

    @Test
    fun missingSourceFailsClosed() {
        val result = HookerAutomationLoop.evaluate(validSnapshot().copy(sourceChars = 0))
        assertEquals("FAILED_SOURCE_EXTRACTION_UNAVAILABLE", result.status)
        assertFalse(result.intendedTransfer)
    }

    @Test
    fun staleSourceExtractionFailsClosed() {
        val result = HookerAutomationLoop.evaluate(validSnapshot().copy(sourceAgeMillis = 300_001L))
        assertEquals("FAILED_SOURCE_EXTRACTION_STALE_OR_UNTIMED", result.status)
        assertFalse(result.intendedTransfer)
    }

    @Test
    fun mismatchedWindowAssociationFailsClosed() {
        val result = HookerAutomationLoop.evaluate(validSnapshot().copy(rootWindowId = 99))
        assertEquals("FAILED_WINDOW_ID_MISMATCH", result.status)
        assertFalse(result.intendedTransfer)
    }

    @Test
    fun unresolvedWindowFailsClosed() {
        val result = HookerAutomationLoop.evaluate(validSnapshot().copy(resolverStatus = "TARGET_WINDOW_ROOT_UNAVAILABLE"))
        assertEquals("FAILED_TARGET_RESOLUTION", result.status)
        assertFalse(result.intendedTransfer)
    }

    @Test
    fun invalidBoundsFailClosed() {
        val result = HookerAutomationLoop.evaluate(validSnapshot().copy(right = 0))
        assertEquals("FAILED_TARGET_BOUNDS_INVALID", result.status)
        assertFalse(result.intendedTransfer)
    }
}
