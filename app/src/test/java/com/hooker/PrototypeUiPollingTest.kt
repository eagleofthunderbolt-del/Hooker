package com.hooker

import org.junit.Assert.*
import org.junit.Test

class PrototypeUiPollingTest {
    @Test fun structuralBaselineAllowsRepeatedIdenticalTextWhenNewChildAppears() {
        val baseline = StructuralMessageEvidence.baseline(
            3,
            listOf(MessageBounds(0, 100, 500, 300))
        )
        val current = MessageSnapshot(
            directChildCount = 4,
            candidateIndex = 3,
            newestMessageIndex = 3,
            candidateBounds = MessageBounds(0, 310, 500, 510),
            insideMessageContainer = true,
            visible = true,
            className = "android.view.View",
            text = "Same response text"
        )
        assertTrue(StructuralMessageEvidence.evaluate(baseline, current).accepted)
    }

    @Test fun statusRowDoesNotPassStructuralBaseline() {
        val baseline = StructuralMessageEvidence.baseline(2, emptyList())
        val current = MessageSnapshot(
            directChildCount = 3,
            candidateIndex = 2,
            newestMessageIndex = 2,
            candidateBounds = null,
            insideMessageContainer = true,
            visible = true,
            className = "android.widget.TextView",
            text = "Network error: try again"
        )
        assertFalse(StructuralMessageEvidence.evaluate(baseline, current).accepted)
    }

    @Test fun childCountMustIncrease() {
        val baseline = StructuralMessageEvidence.baseline(3, emptyList())
        val current = MessageSnapshot(3, 2, 2, null, true, true, "android.widget.TextView", "Response")
        assertFalse(StructuralMessageEvidence.evaluate(baseline, current).accepted)
    }

    @Test fun generationMustStartAndThenStopStably() {
        val token = GracefulCancellationToken()
        var index = 0
        val samples = listOf(
            GenerationObservation.GENERATING_CONFIRMED,
            GenerationObservation.UNKNOWN,
            GenerationObservation.IDLE_CONFIRMED,
            GenerationObservation.IDLE_CONFIRMED,
            GenerationObservation.IDLE_CONFIRMED
        )
        val result = PrototypeUiPoller.awaitGenerationComplete(
            cancellation = token,
            timeoutMillis = 1_000,
            pollIntervalMillis = 1,
            requiredAbsentPolls = 3
        ) { samples[index++].let { it } }
        assertEquals(PollResult.COMPLETE, result)
    }

    @Test fun generationAbsenceWithoutObservedStopTimesOutAsNotStarted() {
        val token = GracefulCancellationToken()
        val result = PrototypeUiPoller.awaitGenerationComplete(
            cancellation = token,
            timeoutMillis = 5,
            pollIntervalMillis = 1
        ) { GenerationObservation.IDLE_CONFIRMED }
        assertEquals(PollResult.TIMED_OUT_WAITING_FOR_START, result)
    }

    @Test fun composerClearingAloneDoesNotPassAcceptance() {
        val token = GracefulCancellationToken()
        val result = PrototypeUiPoller.awaitUiAcceptance(
            cancellation = token,
            baselineOutgoingCount = 4,
            timeoutMillis = 5,
            pollIntervalMillis = 1
        ) { UiAcceptanceSnapshot(composerEmpty = true, outgoingMessageCount = 4) }
        assertEquals(PollResult.TIMED_OUT_WAITING_FOR_UI_ACCEPTANCE, result)
    }

    @Test fun acceptanceRequiresComposerEmptyAndNewOutgoingMessage() {
        val token = GracefulCancellationToken()
        var index = 0
        val result = PrototypeUiPoller.awaitUiAcceptance(
            cancellation = token,
            baselineOutgoingCount = 4,
            timeoutMillis = 1_000,
            pollIntervalMillis = 1
        ) {
            index++
            UiAcceptanceSnapshot(composerEmpty = index >= 2, outgoingMessageCount = if (index >= 3) 5 else 4)
        }
        assertEquals(PollResult.COMPLETE, result)
    }
}
