package com.hooker

import org.junit.Assert.*
import org.junit.Test

class AdaptiveScrollControllerTest {
    private fun observation(
        fingerprint: String = "v1",
        direction: ScrollDirection? = ScrollDirection.BACKWARD,
        visible: Boolean = false,
        boundary: Boolean = false,
        complete: Boolean = true,
        unique: Boolean = true,
        conversation: Boolean = true,
        atEnd: Boolean = false
    ) = ScrollObservation(conversation, unique, visible, boundary, complete, direction, fingerprint, atEnd)

    @Test fun waitsForGenerationEvenWhenLatestResponseIsVisible() {
        val controller = AdaptiveScrollController()
        assertTrue(controller.decide(observation(visible = true, boundary = true, complete = false))
            is ScrollDecision.WaitForGeneration)
    }

    @Test fun acceptsLatestOnlyWhenBoundaryAndVisibilityAreVerified() {
        assertTrue(AdaptiveScrollController().decide(observation(visible = true, boundary = true))
            is ScrollDecision.AtLatest)
        assertTrue(AdaptiveScrollController().decide(observation(visible = true, boundary = false))
            is ScrollDecision.ScrollRequired)
    }

    @Test fun supportsEitherTaughtScrollDirectionWhenAutoScrollIsDisabled() {
        val backward = AdaptiveScrollController().decide(observation(direction = ScrollDirection.BACKWARD))
        val forward = AdaptiveScrollController().decide(observation(direction = ScrollDirection.FORWARD))
        assertEquals(ScrollDecision.ScrollRequired(ScrollDirection.BACKWARD), backward)
        assertEquals(ScrollDecision.ScrollRequired(ScrollDirection.FORWARD), forward)
    }

    @Test fun rejectsAmbiguousOrUnverifiedContainers() {
        assertEquals(ScrollDecision.Unknown("SCROLL_CONTAINER_NOT_UNIQUE"),
            AdaptiveScrollController().decide(observation(unique = false)))
        assertEquals(ScrollDecision.Unknown("CONVERSATION_IDENTITY_UNVERIFIED"),
            AdaptiveScrollController().decide(observation(conversation = false)))
    }

    @Test fun rejectsMissingDirectionAndNoProgress() {
        val controller = AdaptiveScrollController()
        assertEquals(ScrollDecision.Unknown("SCROLL_DIRECTION_NOT_TAUGHT"),
            controller.decide(observation(direction = null)))
        assertTrue(controller.decide(observation("same")) is ScrollDecision.ScrollRequired)
        assertEquals(ScrollDecision.Unknown("SCROLL_MADE_NO_PROGRESS"),
            controller.decide(observation("same")))
    }

    @Test fun rejectsMissingLatestResponseAtScrollBoundary() {
        assertEquals(ScrollDecision.Unknown("LATEST_RESPONSE_NOT_FOUND_AT_SCROLL_BOUNDARY"),
            AdaptiveScrollController().decide(observation(atEnd = true)))
    }

    @Test fun enforcesBoundedScrollSteps() {
        val controller = AdaptiveScrollController(maxScrollSteps = 1)
        assertTrue(controller.decide(observation("one")) is ScrollDecision.ScrollRequired)
        assertEquals(ScrollDecision.Unknown("SCROLL_STEP_LIMIT_REACHED"),
            controller.decide(observation("two")))
    }
}

class ResponseSegmentAssemblerTest {
    @Test fun assemblesExactUnicodeAndMultilineTextWithoutNormalization() {
        val result = ResponseSegmentAssembler.assemble(listOf(
            ResponseSegment("r1", 1, "世界\n", endsResponse = true),
            ResponseSegment("r1", 0, "  Hello ", beginsResponse = true)
        ))
        assertEquals(ResponseAcquisition.Complete("r1", "  Hello 世界\n"), result)
    }

    @Test fun ignoresIdenticalDuplicateSegments() {
        val result = ResponseSegmentAssembler.assemble(listOf(
            ResponseSegment("r1", 0, "A", beginsResponse = true),
            ResponseSegment("r1", 0, "A", beginsResponse = true),
            ResponseSegment("r1", 1, "B", endsResponse = true)
        ))
        assertEquals(ResponseAcquisition.Complete("r1", "AB"), result)
    }

    @Test fun rejectsConflictingDuplicatesAndGaps() {
        assertEquals(ResponseAcquisition.Incomplete("CONFLICTING_DUPLICATE_SEGMENT"),
            ResponseSegmentAssembler.assemble(listOf(
                ResponseSegment("r1", 0, "A", beginsResponse = true),
                ResponseSegment("r1", 0, "X", beginsResponse = true),
                ResponseSegment("r1", 1, "B", endsResponse = true)
            )))
        assertEquals(ResponseAcquisition.Incomplete("MISSING_SEGMENT"),
            ResponseSegmentAssembler.assemble(listOf(
                ResponseSegment("r1", 0, "A", beginsResponse = true),
                ResponseSegment("r1", 2, "C", endsResponse = true)
            )))
    }

    @Test fun rejectsMissingBoundariesChangedIdentityAndTruncation() {
        assertEquals(ResponseAcquisition.Incomplete("MISSING_RESPONSE_START"),
            ResponseSegmentAssembler.assemble(listOf(ResponseSegment("r1", 0, "A", endsResponse = true))))
        assertEquals(ResponseAcquisition.Incomplete("MISSING_RESPONSE_END"),
            ResponseSegmentAssembler.assemble(listOf(ResponseSegment("r1", 0, "A", beginsResponse = true))))
        assertEquals(ResponseAcquisition.Incomplete("RESPONSE_ID_CHANGED"),
            ResponseSegmentAssembler.assemble(listOf(
                ResponseSegment("r1", 0, "A", beginsResponse = true),
                ResponseSegment("r2", 1, "B", endsResponse = true)
            )))
        assertEquals(ResponseAcquisition.Incomplete("TRUNCATED_SEGMENT"),
            ResponseSegmentAssembler.assemble(listOf(
                ResponseSegment("r1", 0, "A", beginsResponse = true, truncated = true),
                ResponseSegment("r1", 1, "B", endsResponse = true)
            )))
    }

    @Test fun emptyInputIsIncomplete() {
        assertEquals(ResponseAcquisition.Incomplete("NO_SEGMENTS"), ResponseSegmentAssembler.assemble(emptyList()))
    }
}
