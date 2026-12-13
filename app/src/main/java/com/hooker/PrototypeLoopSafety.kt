package com.hooker

import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Small, platform-independent guards for the prototype conversation loop.
 *
 * Adapters must call these guards with evidence taken from the selected app
 * window and its verified conversation container. These helpers do not perform
 * accessibility traversal themselves.
 */
internal class GracefulCancellationToken {
    private val requested = AtomicBoolean(false)
    private val lock = Any()
    private var uiMutationInProgress = false

    val isCancellationRequested: Boolean
        get() = requested.get()

    /** Cancellation is cooperative; it never interrupts an active UI mutation. */
    fun requestCancel() {
        requested.set(true)
    }

    /** Check between state transitions and before starting any UI mutation. */
    fun shouldStopBetweenOperations(): Boolean =
        requested.get() && synchronized(lock) { !uiMutationInProgress }

    /**
     * Atomically reserves a non-interruptible mutation section.
     * Returns false if cancellation was already requested or another mutation
     * is in progress. The caller must always pair true with endUiMutation().
     */
    fun beginUiMutation(): Boolean = synchronized(lock) {
        if (requested.get() || uiMutationInProgress) {
            false
        } else {
            uiMutationInProgress = true
            true
        }
    }

    fun endUiMutation() {
        synchronized(lock) {
            uiMutationInProgress = false
        }
    }

    val isUiMutationInProgress: Boolean
        get() = synchronized(lock) { uiMutationInProgress }
}

/**
 * Requires positive evidence that generation began (Stop control observed),
 * followed by several consecutive polls in which it is absent.
 *
 * Absence before the Stop control was ever seen is NOT treated as completion.
 */
internal class GenerationCompletionGate(
    private val requiredAbsentPolls: Int = 3
) {
    init {
        require(requiredAbsentPolls >= 1)
    }

    private var sawGenerating = false
    private var absentPolls = 0

    enum class State { WAITING_FOR_GENERATION, GENERATING, SETTLING, COMPLETE }

    fun observe(stopControlVisible: Boolean): State {
        if (stopControlVisible) {
            sawGenerating = true
            absentPolls = 0
            return State.GENERATING
        }

        if (!sawGenerating) return State.WAITING_FOR_GENERATION

        absentPolls++
        return if (absentPolls >= requiredAbsentPolls) {
            State.COMPLETE
        } else {
            State.SETTLING
        }
    }

    fun reset() {
        sawGenerating = false
        absentPolls = 0
    }
}

/** A baseline stores only count and fingerprints, never message payloads. */
internal data class MessageBaseline(
    val directMessageCount: Int,
    val fingerprints: Set<String>
) {
    init {
        require(directMessageCount >= 0)
    }
}

internal data class MessageCandidate(
    val className: String?,
    val visible: Boolean,
    val text: String?
)

internal data class NewMessageEvidence(
    val countIncreased: Boolean,
    val candidateIsNew: Boolean,
    val candidateIsTextView: Boolean,
    val candidateIsVisible: Boolean,
    val candidateIsNotUiStatus: Boolean
) {
    val accepted: Boolean
        get() = countIncreased && candidateIsNew && candidateIsTextView &&
            candidateIsVisible && candidateIsNotUiStatus
}

/**
 * Filters obvious controls/status/error rows and requires a newly observed
 * TextView candidate plus an increased direct-child count in the conversation
 * container. It is a prototype heuristic, not semantic role verification.
 */
internal object MessageEvidenceFilter {
    private val exactStatus = setOf(
        "copy", "copied", "share", "retry", "regenerate", "stop generating",
        "message sent", "message sent successfully", "failed to send",
        "network error", "something went wrong", "try again", "read aloud",
        "good response", "bad response", "edit"
    )

    private val statusPattern = Regex(
        "(?i)^(error|failed|unable to|network error|message sent|copied|retry|try again|regenerate)(\\b|:).*"
    )

    fun isEligibleTextView(candidate: MessageCandidate): Boolean {
        if (candidate.className != "android.widget.TextView" || !candidate.visible) return false
        val text = candidate.text?.trim().orEmpty()
        if (text.isBlank()) return false
        val normalized = text.lowercase()
        if (normalized in exactStatus || statusPattern.matches(text)) return false
        return true
    }

    fun evaluate(
        baseline: MessageBaseline,
        currentDirectMessageCount: Int,
        candidate: MessageCandidate
    ): NewMessageEvidence {
        val textView = candidate.className == "android.widget.TextView"
        val visible = candidate.visible
        val text = candidate.text?.trim().orEmpty()
        val eligible = isEligibleTextView(candidate)
        val fingerprint = fingerprint(text)
        return NewMessageEvidence(
            countIncreased = currentDirectMessageCount > baseline.directMessageCount,
            candidateIsNew = fingerprint.isNotEmpty() && fingerprint !in baseline.fingerprints,
            candidateIsTextView = textView,
            candidateIsVisible = visible,
            candidateIsNotUiStatus = eligible
        )
    }

    fun fingerprint(text: String): String {
        if (text.isBlank()) return ""
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(text.trim().toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun baseline(count: Int, visibleMessageTexts: Iterable<String>): MessageBaseline =
        MessageBaseline(
            directMessageCount = count,
            fingerprints = visibleMessageTexts
                .filter { it.isNotBlank() }
                .map(::fingerprint)
                .toSet()
        )
}
