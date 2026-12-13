package com.hooker

/**
 * Structural evidence from one fresh accessibility snapshot.
 *
 * The adapter must obtain childCount and candidate position from the actual
 * conversation container, not from the whole window. No AccessibilityNodeInfo
 * instance or node ID is retained between snapshots.
 */
internal data class MessageBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

internal data class ConversationBaseline(
    val directChildCount: Int,
    val visibleMessageBounds: Set<MessageBounds>
) {
    init {
        require(directChildCount >= 0)
    }
}

internal data class MessageSnapshot(
    val directChildCount: Int,
    val candidateIndex: Int,
    val newestMessageIndex: Int,
    val candidateBounds: MessageBounds?,
    val insideMessageContainer: Boolean,
    val visible: Boolean,
    val className: String?,
    val text: String?
)

internal data class StructuralMessageEvidenceResult(
    val childCountIncreased: Boolean,
    val candidateAtNewestPosition: Boolean,
    val candidateInsideMessageContainer: Boolean,
    val candidateVisible: Boolean,
    val candidateHasText: Boolean,
    val candidateNotObviousStatus: Boolean
) {
    val accepted: Boolean
        get() = childCountIncreased && candidateAtNewestPosition &&
            candidateInsideMessageContainer && candidateVisible &&
            candidateHasText && candidateNotObviousStatus
}

/**
 * Structural baseline deliberately does not require text to differ.
 * Repeated identical assistant responses are valid when a new message child
 * appears at the app adapter's identified newest-message position.
 *
 * Do not hard-require TextView: Compose and other accessibility providers may
 * expose message content through virtual nodes with different class names.
 * The adapter must establish that the candidate is inside the message item.
 */
internal object StructuralMessageEvidence {
    private val obviousStatus = Regex(
        "(?i)^(copy|copied|share|retry|regenerate|stop generating|message sent( successfully)?|failed to send|network error|something went wrong|try again|read aloud)(\\b|:).*"
    )

    fun baseline(
        directChildCount: Int,
        visibleMessageBounds: Iterable<MessageBounds>
    ) = ConversationBaseline(directChildCount, visibleMessageBounds.toSet())

    fun evaluate(
        baseline: ConversationBaseline,
        current: MessageSnapshot
    ): StructuralMessageEvidenceResult {
        val text = current.text?.trim().orEmpty()
        return StructuralMessageEvidenceResult(
            childCountIncreased = current.directChildCount > baseline.directChildCount,
            candidateAtNewestPosition = current.candidateIndex == current.newestMessageIndex,
            candidateInsideMessageContainer = current.insideMessageContainer,
            candidateVisible = current.visible,
            candidateHasText = text.isNotEmpty(),
            candidateNotObviousStatus = text.isNotEmpty() && !obviousStatus.matches(text)
        )
    }
}

internal enum class PollResult {
    COMPLETE,
    CANCELLED,
    TIMED_OUT_WAITING_FOR_START,
    TIMED_OUT_WAITING_FOR_COMPLETION,
    TIMED_OUT_WAITING_FOR_UI_ACCEPTANCE
}

/**
 * Call on a dedicated worker thread. observeStopVisible must inspect a fresh
 * root/window snapshot on every invocation. Completion requires observing the
 * Stop control first, then its stable absence.
 */
internal object PrototypeUiPoller {
    fun awaitGenerationComplete(
        cancellation: GracefulCancellationToken,
        timeoutMillis: Long = 120_000L,
        pollIntervalMillis: Long = 200L,
        requiredAbsentPolls: Int = 3,
        observeStopVisible: () -> Boolean?
    ): PollResult {
        require(timeoutMillis > 0 && pollIntervalMillis > 0 && requiredAbsentPolls > 0)
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        var sawGenerating = false
        var absentPolls = 0

        while (System.nanoTime() < deadline) {
            if (cancellation.shouldStopBetweenOperations()) return PollResult.CANCELLED

            val stopObservation = try {
                observeStopVisible()
            } catch (_: Exception) {
                null
            }

            // Unknown snapshots never count as a stable absence.
            if (stopObservation == null) {
                try { Thread.sleep(pollIntervalMillis) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return PollResult.CANCELLED
                }
                continue
            }

            if (stopObservation) {
                sawGenerating = true
                absentPolls = 0
            } else if (sawGenerating) {
                absentPolls++
                if (absentPolls >= requiredAbsentPolls) return PollResult.COMPLETE
            }

            try {
                Thread.sleep(pollIntervalMillis)
            } catch (_: InterruptedException) {
                // Cancellation is cooperative. Preserve interrupt status and
                // leave any active UI mutation to its owner.
                Thread.currentThread().interrupt()
                return PollResult.CANCELLED
            }
        }

        return if (sawGenerating) {
            PollResult.TIMED_OUT_WAITING_FOR_COMPLETION
        } else {
            PollResult.TIMED_OUT_WAITING_FOR_START
        }
    }

    /**
     * Wait for both UI signals: composer empty AND outgoing message count
     * greater than the pre-submit baseline. A cleared composer alone is not
     * accepted as a successful Send.
     */
    fun awaitUiAcceptance(
        cancellation: GracefulCancellationToken,
        baselineOutgoingCount: Int,
        timeoutMillis: Long = 2_000L,
        pollIntervalMillis: Long = 200L,
        observe: () -> UiAcceptanceSnapshot
    ): PollResult {
        require(baselineOutgoingCount >= 0)
        require(timeoutMillis > 0 && pollIntervalMillis > 0)
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L

        while (System.nanoTime() < deadline) {
            if (cancellation.shouldStopBetweenOperations()) return PollResult.CANCELLED

            val sample = try {
                observe()
            } catch (_: Exception) {
                null
            }

            if (sample != null && sample.composerEmpty &&
                sample.outgoingMessageCount > baselineOutgoingCount
            ) {
                return PollResult.COMPLETE
            }

            try {
                Thread.sleep(pollIntervalMillis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return PollResult.CANCELLED
            }
        }
        return PollResult.TIMED_OUT_WAITING_FOR_UI_ACCEPTANCE
    }
}

internal data class UiAcceptanceSnapshot(
    val composerEmpty: Boolean,
    val outgoingMessageCount: Int
)
