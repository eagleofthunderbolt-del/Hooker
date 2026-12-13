package com.hooker

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * User-invoked five-send alternation:
 * DeepSeek -> ChatGPT -> DeepSeek -> ChatGPT -> DeepSeek -> ChatGPT.
 *
 * Six source generations are observed. Each destination is submitted once.
 * An UNKNOWN role, generation, window, or acceptance result stops the run.
 * GEOMETRIC_EXPERIMENTAL is permitted by the user's explicit prototype
 * authorization, but is always reported as experimental rather than semantic.
 */
internal class FiveHopAutomationCoordinator(
    private val sources: List<SourceAutomationAdapter>,
    private val destinations: List<DestinationAutomationAdapter>,
    private val onFinished: (String) -> Unit
) {
    companion object {
        const val HOP_COUNT = 5
        const val MAX_PAYLOAD_CHARS = 4_000
        private const val GENERATION_TIMEOUT_MS = 120_000L
        private const val SEND_CALLBACK_TIMEOUT_MS = 20_000L
        private const val POLL_INTERVAL_MS = 300L
    }

    private val cancellation = GracefulCancellationToken()
    private val started = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Hooker-Five-Hop-Coordinator").apply { isDaemon = true }
    }

    init {
        require(sources.size == HOP_COUNT + 1) {
            "Five sends require six source-generation adapters"
        }
        require(destinations.size == HOP_COUNT) {
            "Five sends require five destination adapters"
        }
        val expected = listOf(
            "com.deepseek.chat",
            "com.openai.chatgpt",
            "com.deepseek.chat",
            "com.openai.chatgpt",
            "com.deepseek.chat",
            "com.openai.chatgpt"
        )
        require(sources.map { it.packageName } == expected)
        require(destinations.map { it.packageName } == expected.drop(1))
    }

    fun start(): Boolean {
        if (!started.compareAndSet(false, true)) return false
        return try {
            executor.execute {
                val status = try {
                    executeRun()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    "CANCELLED"
                } catch (failure: Exception) {
                    "FAILED_" + failure.javaClass.simpleName
                }
                try { onFinished(status) } catch (_: Exception) { }
                executor.shutdown()
            }
            true
        } catch (_: Exception) {
            try { onFinished("FAILED_EXECUTOR_REJECTED") } catch (_: Exception) { }
            false
        }
    }

    fun cancel() {
        cancellation.requestCancel()
        sources.forEach { it.cancel() }
        destinations.forEach { it.cancel() }
    }

    private fun executeRun(): String {
        for (generationIndex in sources.indices) {
            if (cancellation.shouldStopBetweenOperations()) return "CANCELLED"
            val source = sources[generationIndex]
            val sourceWindow = when (val result = source.inspectWindow()) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return "FAILED_HOP_${generationIndex + 1}_SOURCE_WINDOW:${result.reason}"
                is AdapterResult.Unknown -> return "UNKNOWN_HOP_${generationIndex + 1}_SOURCE_WINDOW:${result.reason}"
            }
            if (sourceWindow.packageName != source.packageName || !sourceWindow.hasValidBounds) {
                return "FAILED_HOP_${generationIndex + 1}_SOURCE_WINDOW_IDENTITY"
            }

            when (val scroll = source.scrollToLatest(sourceWindow)) {
                is AdapterResult.Ready -> Unit
                is AdapterResult.Failed -> return "FAILED_HOP_${generationIndex + 1}_SOURCE_SCROLL:${scroll.reason}"
                is AdapterResult.Unknown -> {
                    // DeepSeek's ACTION_SCROLL_FORWARD=false may mean already at
                    // the end. No other unknown scroll state is accepted.
                    if (scroll.reason != "SOURCE_SCROLL_ACTION_NOT_ACCEPTED") {
                        return "UNKNOWN_HOP_${generationIndex + 1}_SOURCE_SCROLL:${scroll.reason}"
                    }
                }
            }

            val generation = PrototypeUiPoller.awaitGenerationComplete(
                cancellation = cancellation,
                timeoutMillis = GENERATION_TIMEOUT_MS,
                pollIntervalMillis = POLL_INTERVAL_MS,
                requiredAbsentPolls = 3
            ) {
                when (val observation = source.observeGenerationState()) {
                    is AdapterResult.Ready -> observation.value
                    is AdapterResult.Failed, is AdapterResult.Unknown ->
                        GenerationObservation.UNKNOWN
                }
            }
            when (generation) {
                PollResult.COMPLETE -> Unit
                PollResult.CANCELLED -> return "CANCELLED"
                PollResult.TIMED_OUT_WAITING_FOR_START ->
                    return "FAILED_HOP_${generationIndex + 1}_GENERATION_NOT_OBSERVED"
                PollResult.TIMED_OUT_WAITING_FOR_COMPLETION ->
                    return "FAILED_HOP_${generationIndex + 1}_GENERATION_DID_NOT_SETTLE"
                PollResult.TIMED_OUT_WAITING_FOR_UI_ACCEPTANCE ->
                    return "FAILED_HOP_${generationIndex + 1}_UNEXPECTED_POLL_STATE"
            }

            if (cancellation.shouldStopBetweenOperations()) return "CANCELLED"
            val extracted = when (val result = source.extractLatestAssistantMessage(sourceWindow)) {
                is AdapterResult.Ready -> result.value.copy(generationCycleObserved = true)
                is AdapterResult.Failed ->
                    return "FAILED_HOP_${generationIndex + 1}_EXTRACTION:${result.reason}"
                is AdapterResult.Unknown ->
                    return "UNKNOWN_HOP_${generationIndex + 1}_EXTRACTION:${result.reason}"
            }
            if (extracted.sourceWindow != sourceWindow) {
                return "FAILED_HOP_${generationIndex + 1}_SOURCE_WINDOW_CHANGED"
            }
            if (extracted.text.isBlank()) return "FAILED_HOP_${generationIndex + 1}_EMPTY_CANDIDATE"
            if (extracted.text.length > MAX_PAYLOAD_CHARS) {
                return "FAILED_HOP_${generationIndex + 1}_PAYLOAD_EXCEEDS_4000_CHARS"
            }
            if (extracted.roleEvidence == RoleEvidence.UNKNOWN ||
                !extracted.eligibleForTransfer
            ) {
                return "FAILED_HOP_${generationIndex + 1}_ROLE_EVIDENCE_UNKNOWN"
            }

            // The sixth source generation completes the fifth destination's
            // response. It is not sent anywhere; the loop's five submissions
            // occur on generation indices 0 through 4.
            if (generationIndex == HOP_COUNT) {
                return "COMPLETED_FIVE_HOPS_UI_ACCEPTED_BACKEND_UNCONFIRMED"
            }

            val destination = destinations[generationIndex]
            val targetWindow = when (val result = destination.inspectWindow()) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed ->
                    return "FAILED_HOP_${generationIndex + 1}_DESTINATION_WINDOW:${result.reason}"
                is AdapterResult.Unknown ->
                    return "UNKNOWN_HOP_${generationIndex + 1}_DESTINATION_WINDOW:${result.reason}"
            }
            if (targetWindow.packageName != destination.packageName || !targetWindow.hasValidBounds) {
                return "FAILED_HOP_${generationIndex + 1}_DESTINATION_WINDOW_IDENTITY"
            }

            if (!cancellation.beginUiMutation()) return "CANCELLED"
            val callbackResult = AtomicReference<AdapterResult<SubmissionAttempt>?>(null)
            val callbackLatch = CountDownLatch(1)
            try {
                // One adapter invocation only. A timeout is ambiguous and never retried.
                destination.injectAndSend(extracted.text, UUID.randomUUID().toString()) { result ->
                    callbackResult.set(result)
                    callbackLatch.countDown()
                }
                val callbackDeadline = System.nanoTime() +
                    TimeUnit.MILLISECONDS.toNanos(SEND_CALLBACK_TIMEOUT_MS)
                while (!callbackLatch.await(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)) {
                    if (cancellation.shouldStopBetweenOperations()) {
                        return "UNKNOWN_HOP_${generationIndex + 1}_CANCELLED_AFTER_SEND_NO_RETRY"
                    }
                    if (System.nanoTime() >= callbackDeadline) {
                        return "UNKNOWN_HOP_${generationIndex + 1}_SEND_CALLBACK_TIMEOUT_NO_RETRY"
                    }
                }
            } finally {
                cancellation.endUiMutation()
            }

            val attempt = when (val result = callbackResult.get()) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed ->
                    return "FAILED_HOP_${generationIndex + 1}_SEND:${result.reason}"
                is AdapterResult.Unknown ->
                    return "UNKNOWN_HOP_${generationIndex + 1}_SEND:${result.reason}"
                null -> return "UNKNOWN_HOP_${generationIndex + 1}_SEND_CALLBACK_MISSING_NO_RETRY"
            }
            if (!attempt.sendActionCompleted) {
                return "UNKNOWN_HOP_${generationIndex + 1}_SEND_ACTION_NOT_COMPLETED"
            }
            if (attempt.destinationWindow != targetWindow ||
                attempt.payloadChars != extracted.text.length
            ) {
                return "FAILED_HOP_${generationIndex + 1}_SUBMISSION_EVIDENCE_MISMATCH"
            }

            try {
                Thread.sleep(300L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return "UNKNOWN_HOP_${generationIndex + 1}_AFTER_SEND_INTERRUPTED_NO_RETRY"
            }
            when (val acceptance = destination.verifyUiAcceptance(attempt)) {
                is AdapterResult.Ready -> {
                    if (!acceptance.value.isPositive) {
                        return "UNKNOWN_HOP_${generationIndex + 1}_UI_ACCEPTANCE_INCOMPLETE_NO_NEXT_HOP"
                    }
                }
                is AdapterResult.Failed ->
                    return "FAILED_HOP_${generationIndex + 1}_UI_ACCEPTANCE:${acceptance.reason}"
                is AdapterResult.Unknown ->
                    return "UNKNOWN_HOP_${generationIndex + 1}_UI_ACCEPTANCE:${acceptance.reason}"
            }
        }
        return "FAILED_INTERNAL_HOP_COUNT"
    }
}
