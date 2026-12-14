package com.hooker

import org.junit.Assert.*
import org.junit.Test

class ResponseSegmentAssemblerTest {
    @Test fun assemblesContiguousSegmentsWithoutNormalizingText() {
        val result = ResponseSegmentAssembler.assemble(
            listOf(
                ResponseSegment("response-1", 1, "世界\\n", endsResponse = true),
                ResponseSegment("response-1", 0, "  hello ", beginsResponse = true),
                ResponseSegment("response-1", 0, "  hello ", beginsResponse = true)
            )
        )

        assertEquals(ResponseAcquisition.Complete("response-1", "  hello 世界\\n"), result)
    }

    @Test fun rejectsDuplicateOrdinalWithConflictingBoundaryMetadata() {
        val result = ResponseSegmentAssembler.assemble(
            listOf(
                ResponseSegment("r", 0, "hello", beginsResponse = true),
                ResponseSegment("r", 0, "hello"),
                ResponseSegment("r", 1, " world", endsResponse = true)
            )
        )

        assertEquals(
            ResponseAcquisition.Incomplete("CONFLICTING_DUPLICATE_SEGMENT"),
            result
        )
    }

    @Test fun rejectsInteriorSegmentClaimingResponseStart() {
        val result = ResponseSegmentAssembler.assemble(
            listOf(
                ResponseSegment("r", 0, "hello ", beginsResponse = true),
                ResponseSegment("r", 1, "middle ", beginsResponse = true),
                ResponseSegment("r", 2, "world", endsResponse = true)
            )
        )

        assertEquals(
            ResponseAcquisition.Incomplete("INVALID_RESPONSE_START_BOUNDARY"),
            result
        )
    }

    @Test fun rejectsInteriorSegmentClaimingResponseEnd() {
        val result = ResponseSegmentAssembler.assemble(
            listOf(
                ResponseSegment("r", 0, "hello ", beginsResponse = true),
                ResponseSegment("r", 1, "middle ", endsResponse = true),
                ResponseSegment("r", 2, "world", endsResponse = true)
            )
        )

        assertEquals(
            ResponseAcquisition.Incomplete("INVALID_RESPONSE_END_BOUNDARY"),
            result
        )
    }

    @Test fun rejectsMissingOrdinal() {
        val result = ResponseSegmentAssembler.assemble(
            listOf(
                ResponseSegment("r", 0, "hello ", beginsResponse = true),
                ResponseSegment("r", 2, "world", endsResponse = true)
            )
        )

        assertEquals(ResponseAcquisition.Incomplete("MISSING_SEGMENT"), result)
    }

    @Test fun rejectsTruncatedOrMixedResponseSegments() {
        assertEquals(
            ResponseAcquisition.Incomplete("TRUNCATED_SEGMENT"),
            ResponseSegmentAssembler.assemble(
                listOf(ResponseSegment("r", 0, "hello", beginsResponse = true, endsResponse = true, truncated = true))
            )
        )
        assertEquals(
            ResponseAcquisition.Incomplete("RESPONSE_ID_CHANGED"),
            ResponseSegmentAssembler.assemble(
                listOf(
                    ResponseSegment("r1", 0, "hello ", beginsResponse = true),
                    ResponseSegment("r2", 1, "world", endsResponse = true)
                )
            )
        )
    }

    @Test fun rejectsEmptyResponse() {
        assertEquals(
            ResponseAcquisition.Incomplete("EMPTY_RESPONSE"),
            ResponseSegmentAssembler.assemble(
                listOf(ResponseSegment("r", 0, "", beginsResponse = true, endsResponse = true))
            )
        )
    }
}
