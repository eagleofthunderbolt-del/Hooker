package com.hooker

data class ResponseSegment(
    val responseId: String,
    val ordinal: Int,
    val exactText: String,
    val beginsResponse: Boolean = false,
    val endsResponse: Boolean = false,
    val truncated: Boolean = false
)

sealed class ResponseAcquisition {
    data class Complete(val responseId: String, val exactText: String) : ResponseAcquisition()
    data class Incomplete(val reason: String) : ResponseAcquisition()
}

/**
 * Assembles ordered, non-overlapping segments for one assistant response.
 * Ordinals are assigned from the response's beginning, independent of scroll direction.
 *
 * COMPLETE is returned only when boundary metadata is internally consistent:
 * exactly one first segment and one last segment, with contiguous ordinals.
 */
object ResponseSegmentAssembler {
    fun assemble(segments: List<ResponseSegment>): ResponseAcquisition {
        if (segments.isEmpty()) return ResponseAcquisition.Incomplete("NO_SEGMENTS")
        if (segments.any { it.responseId.isBlank() }) {
            return ResponseAcquisition.Incomplete("MISSING_RESPONSE_ID")
        }
        val responseIds = segments.map { it.responseId }.toSet()
        if (responseIds.size != 1) return ResponseAcquisition.Incomplete("RESPONSE_ID_CHANGED")
        if (segments.any { it.truncated }) return ResponseAcquisition.Incomplete("TRUNCATED_SEGMENT")

        val byOrdinal = linkedMapOf<Int, ResponseSegment>()
        for (segment in segments) {
            if (segment.ordinal < 0) return ResponseAcquisition.Incomplete("INVALID_SEGMENT_ORDINAL")
            val existing = byOrdinal[segment.ordinal]
            if (existing != null && existing != segment) {
                return ResponseAcquisition.Incomplete("CONFLICTING_DUPLICATE_SEGMENT")
            }
            if (existing == null) byOrdinal[segment.ordinal] = segment
        }

        val ordered = byOrdinal.toSortedMap()
        val ordinals = ordered.keys.toList()
        if (ordinals.first() != 0 || ordinals.last() != ordinals.size - 1) {
            return ResponseAcquisition.Incomplete("MISSING_SEGMENT")
        }

        val first = ordered.getValue(0)
        val last = ordered.getValue(ordinals.last())
        if (!first.beginsResponse || ordered.values.drop(1).any { it.beginsResponse }) {
            return ResponseAcquisition.Incomplete("INVALID_RESPONSE_START_BOUNDARY")
        }
        if (!last.endsResponse || ordered.values.any { segment -> segment.ordinal < last.ordinal && segment.endsResponse }) {
            return ResponseAcquisition.Incomplete("INVALID_RESPONSE_END_BOUNDARY")
        }

        val exactText = ordered.values.joinToString(separator = "") { it.exactText }
        if (exactText.isEmpty()) return ResponseAcquisition.Incomplete("EMPTY_RESPONSE")
        return ResponseAcquisition.Complete(responseIds.single(), exactText)
    }
}
