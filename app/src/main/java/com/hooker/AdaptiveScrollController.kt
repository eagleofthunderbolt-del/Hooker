package com.hooker

/** Direction is learned for each integration; neither value has a universal "newer" meaning. */
enum class ScrollDirection { FORWARD, BACKWARD }

data class ScrollObservation(
    val conversationIdentityVerified: Boolean,
    val uniqueScrollableContainerVerified: Boolean,
    val latestResponseVisible: Boolean,
    val latestBoundaryVerified: Boolean,
    val generationComplete: Boolean,
    val directionTowardLatest: ScrollDirection?,
    val viewportFingerprint: String,
    val reachedLatestScrollBoundary: Boolean = false
)

sealed class ScrollDecision {
    object AtLatest : ScrollDecision()
    object WaitForGeneration : ScrollDecision()
    data class ScrollRequired(val direction: ScrollDirection) : ScrollDecision()
    data class Unknown(val reason: String) : ScrollDecision()
}

/**
 * Pure policy for bounded conversation navigation. It never performs gestures or reuses bounds;
 * callers must freshly recognize the selected container before dispatching each scroll action.
 */
class AdaptiveScrollController(private val maxScrollSteps: Int = 80) {
    init { require(maxScrollSteps > 0) }

    private var steps = 0
    private var previousViewportFingerprint: String? = null

    fun reset() {
        steps = 0
        previousViewportFingerprint = null
    }

    fun decide(observation: ScrollObservation): ScrollDecision {
        if (!observation.conversationIdentityVerified) {
            return ScrollDecision.Unknown("CONVERSATION_IDENTITY_UNVERIFIED")
        }
        if (!observation.generationComplete) return ScrollDecision.WaitForGeneration
        if (observation.latestResponseVisible && observation.latestBoundaryVerified) {
            return ScrollDecision.AtLatest
        }
        if (!observation.uniqueScrollableContainerVerified) {
            return ScrollDecision.Unknown("SCROLL_CONTAINER_NOT_UNIQUE")
        }
        if (observation.reachedLatestScrollBoundary) {
            return ScrollDecision.Unknown("LATEST_RESPONSE_NOT_FOUND_AT_SCROLL_BOUNDARY")
        }
        val previous = previousViewportFingerprint
        if (previous != null && previous == observation.viewportFingerprint) {
            return ScrollDecision.Unknown("SCROLL_MADE_NO_PROGRESS")
        }
        if (steps >= maxScrollSteps) return ScrollDecision.Unknown("SCROLL_STEP_LIMIT_REACHED")
        val direction = observation.directionTowardLatest
            ?: return ScrollDecision.Unknown("SCROLL_DIRECTION_NOT_TAUGHT")
        steps++
        previousViewportFingerprint = observation.viewportFingerprint
        return ScrollDecision.ScrollRequired(direction)
    }

    fun stepsTaken(): Int = steps
}
