package com.hooker

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * User-triggered one-shot DeepSeek -> ChatGPT coordinator.
 * The coordinator can invoke destination insertion and one Send attempt only
 * after semantic source-role verification and all destination gates pass.
 * The separate evaluate() helper is pure metadata-only dry-run logic.
 */
internal object HookerAutomationLoop {
    data class Snapshot(
        val sourceChars: Int,
        val sourceAgeMillis: Long,
        val expectedPackage: String?,
        val resolverStatus: String,
        val rootPackage: String?,
        val rootWindowId: Int?,
        val resolvedWindowId: Int,
        val rootVisible: Boolean,
        val left: Int?,
        val top: Int?,
        val right: Int?,
        val bottom: Int?
    )

    data class Result(
        val status: String,
        val sourceChars: Int,
        val targetWindowId: Int?,
        val intendedTransfer: Boolean,
        val reason: String
    )

    /**
     * Executes one user-armed DeepSeek -> ChatGPT run.
     *
     * Completion is tied to a real source generation cycle: the source Stop
     * control must be observed, then absent for three fresh consecutive polls.
     * The final message is correlated with that cycle, not semantically tagged
     * by DeepSeek; the status deliberately says so.
     */
    class Coordinator(
        private val source: SourceAutomationAdapter,
        private val destination: DestinationAutomationAdapter,
        private val onFinished: (String) -> Unit
    ) {
        private val cancellation = GracefulCancellationToken()
        private val started = AtomicBoolean(false)
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "Hooker-Automation-Loop").apply { isDaemon = true }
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
            source.cancel()
            destination.cancel()
        }

        private fun executeRun(): String {
            if (cancellation.shouldStopBetweenOperations()) return "CANCELLED"

            val sourceWindow = when (val result = source.inspectWindow()) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return "FAILED_SOURCE_WINDOW:" + result.reason
                is AdapterResult.Unknown -> return "UNKNOWN_SOURCE_WINDOW:" + result.reason
            }
            if (sourceWindow.packageName != source.packageName || !sourceWindow.hasValidBounds) {
                return "FAILED_SOURCE_WINDOW_IDENTITY"
            }

            // An unaccepted forward scroll can mean the list is already at its end;
            // extraction independently fails closed if the final child is unavailable.
            when (val scroll = source.scrollToLatest(sourceWindow)) {
                is AdapterResult.Ready -> Unit
                is AdapterResult.Failed -> return "FAILED_SOURCE_SCROLL:" + scroll.reason
                is AdapterResult.Unknown -> if (
                    scroll.reason != "SOURCE_SCROLL_ACTION_NOT_ACCEPTED"
                ) return "UNKNOWN_SOURCE_SCROLL:" + scroll.reason
            }

            val generation = PrototypeUiPoller.awaitGenerationComplete(
                cancellation = cancellation,
                timeoutMillis = 120_000L,
                pollIntervalMillis = 300L,
                requiredAbsentPolls = 3
            ) {
                when (val observation = source.observeGenerationState()) {
                    is AdapterResult.Ready -> observation.value
                    is AdapterResult.Failed, is AdapterResult.Unknown -> GenerationObservation.UNKNOWN
                }
            }
            when (generation) {
                PollResult.COMPLETE -> Unit
                PollResult.CANCELLED -> return "CANCELLED"
                PollResult.TIMED_OUT_WAITING_FOR_START -> return "FAILED_SOURCE_GENERATION_NOT_OBSERVED"
                PollResult.TIMED_OUT_WAITING_FOR_COMPLETION -> return "FAILED_SOURCE_GENERATION_DID_NOT_SETTLE"
                PollResult.TIMED_OUT_WAITING_FOR_UI_ACCEPTANCE -> return "FAILED_UNEXPECTED_POLL_STATE"
            }

            if (cancellation.shouldStopBetweenOperations()) return "CANCELLED"
            val extracted = when (val result = source.extractLatestAssistantMessage(sourceWindow)) {
                is AdapterResult.Ready -> result.value.copy(generationCycleObserved = true)
                is AdapterResult.Failed -> return "FAILED_SOURCE_EXTRACTION:" + result.reason
                is AdapterResult.Unknown -> return "UNKNOWN_SOURCE_EXTRACTION:" + result.reason
            }
            if (!extracted.roleVerified) return "FAILED_SOURCE_ROLE_NOT_VERIFIED"
            if (!extracted.eligibleForTransfer) return "FAILED_SOURCE_CANDIDATE_NOT_ELIGIBLE"
            if (extracted.text.isBlank()) return "FAILED_EMPTY_SOURCE_CANDIDATE"

            val targetWindow = when (val result = destination.inspectWindow()) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return "FAILED_DESTINATION_WINDOW:" + result.reason
                is AdapterResult.Unknown -> return "UNKNOWN_DESTINATION_WINDOW:" + result.reason
            }
            if (targetWindow.packageName != destination.packageName || !targetWindow.hasValidBounds) {
                return "FAILED_DESTINATION_WINDOW_IDENTITY"
            }

            if (cancellation.shouldStopBetweenOperations()) return "CANCELLED"
            val callbackResult = AtomicReference<AdapterResult<SubmissionAttempt>?>(null)
            val callbackLatch = CountDownLatch(1)
            if (!cancellation.beginUiMutation()) return "CANCELLED"
            try {
                // Exactly one call. A timeout is an unknown outcome and is never retried.
                destination.injectAndSend(extracted.text, UUID.randomUUID().toString()) { result ->
                    callbackResult.set(result)
                    callbackLatch.countDown()
                }
                if (!callbackLatch.await(20, TimeUnit.SECONDS)) {
                    return "UNKNOWN_SEND_CALLBACK_TIMEOUT_NO_RETRY"
                }
            } finally {
                cancellation.endUiMutation()
            }

            val attempt = when (val result = callbackResult.get()) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return "FAILED_SEND_ATTEMPT:" + result.reason
                is AdapterResult.Unknown -> return "UNKNOWN_SEND_ATTEMPT:" + result.reason
                null -> return "UNKNOWN_SEND_CALLBACK_MISSING_NO_RETRY"
            }
            if (!attempt.sendActionCompleted) return "UNKNOWN_SEND_GESTURE_NOT_COMPLETED"

            try { Thread.sleep(300L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return "UNKNOWN_AFTER_SEND_INTERRUPTED_NO_RETRY"
            }
            return when (val accepted = destination.verifyUiAcceptance(attempt)) {
                is AdapterResult.Ready -> if (accepted.value.isPositive) {
                    "UI_ACCEPTED_NEW_OUTGOING_MESSAGE_BACKEND_UNCONFIRMED"
                } else {
                    "UNKNOWN_UI_ACCEPTANCE_INCOMPLETE_EVIDENCE_NO_NEXT_HOP"
                }
                is AdapterResult.Failed -> "FAILED_UI_ACCEPTANCE:" + accepted.reason
                is AdapterResult.Unknown -> "UNKNOWN_UI_ACCEPTANCE:" + accepted.reason
            }
        }
    }

    fun evaluate(snapshot: Snapshot): Result {
        fun failed(status: String, reason: String) = Result(
            status = status,
            sourceChars = snapshot.sourceChars.coerceAtLeast(0),
            targetWindowId = null,
            intendedTransfer = false,
            reason = reason
        )

        if (snapshot.sourceChars <= 0) {
            return failed("FAILED_SOURCE_EXTRACTION_UNAVAILABLE", "SOURCE_EMPTY")
        }
        if (snapshot.sourceAgeMillis < 0L || snapshot.sourceAgeMillis > 300_000L) {
            return failed("FAILED_SOURCE_EXTRACTION_STALE_OR_UNTIMED", "SOURCE_AGE_OUTSIDE_5_MINUTE_WINDOW")
        }
        if (snapshot.expectedPackage != "com.openai.chatgpt") {
            return failed("FAILED_CHATGPT_PACKAGE_NOT_DETECTED", "UNEXPECTED_TARGET_PACKAGE")
        }
        if (snapshot.resolverStatus != "FOUND") {
            return failed("FAILED_TARGET_RESOLUTION", snapshot.resolverStatus)
        }
        if (snapshot.rootPackage != snapshot.expectedPackage) {
            return failed("FAILED_TARGET_PACKAGE_MISMATCH", "ROOT_PACKAGE_MISMATCH")
        }
        if (snapshot.rootWindowId == null ||
            snapshot.rootWindowId != snapshot.resolvedWindowId
        ) {
            return failed("FAILED_WINDOW_ID_MISMATCH", "ROOT_WINDOW_ASSOCIATION_INVALID")
        }
        if (!snapshot.rootVisible) {
            return failed("FAILED_TARGET_NOT_VISIBLE", "ROOT_NOT_VISIBLE")
        }

        val left = snapshot.left
        val top = snapshot.top
        val right = snapshot.right
        val bottom = snapshot.bottom
        if (left == null || top == null || right == null || bottom == null ||
            right <= left || bottom <= top
        ) {
            return failed("FAILED_TARGET_BOUNDS_INVALID", "EMPTY_OR_MISSING_BOUNDS")
        }

        return Result(
            status = "DRY_RUN_READY",
            sourceChars = snapshot.sourceChars,
            targetWindowId = snapshot.resolvedWindowId,
            intendedTransfer = true,
            reason = "SOURCE_AVAILABLE_WITHIN_5_MINUTES_ROLE_UNVERIFIED_AND_CHATGPT_WINDOW_VERIFIED_NO_ACTION_TAKEN"
        )
    }
}
