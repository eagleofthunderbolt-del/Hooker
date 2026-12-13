package com.hooker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * One-way prototype destination adapter: DeepSeek -> ChatGPT.
 *
 * Submission is asynchronous: the callback reports whether Android completed
 * the one dispatched tap gesture. It does not claim backend delivery.
 */
internal class ChatGptAdapter(
    private val service: AccessibilityService
) : DestinationAutomationAdapter {

    override val packageName: String = ChatGptDestinationAdapter.PACKAGE_NAME

    companion object {
        private const val SEND_LABEL = "Send Message"
        private const val MAX_PAYLOAD_CHARS = 20_000
        private const val COMPOSER_TOP_FRACTION = 0.60f
        private const val MAX_SEND_VERTICAL_DISTANCE_DP = 96
        private const val SEND_TAP_DURATION_MS = 80L
    }

    private data class Controls(
        val composer: AccessibilityNodeInfo?,
        val composerBounds: Rect?,
        val sendAction: AccessibilityNodeInfo?,
        val sendBounds: Rect?,
        val failure: String?
    ) {
        fun recycle() {
            composer?.recycle()
            sendAction?.recycle()
        }
    }

    private data class PreparedSubmission(
        val runId: String,
        val destinationWindow: AdapterWindow,
        val payloadChars: Int,
        val sendBounds: Rect,
        val baselineTextViewCount: Int,
        val baselineExactPayloadCount: Int
    )

    private data class ExpectedUiEvidence(
        val payload: String,
        val baselineTextViewCount: Int,
        val baselineExactPayloadCount: Int
    )

    private val expectedUiEvidence = ConcurrentHashMap<String, ExpectedUiEvidence>()

    override fun inspectWindow(): AdapterResult<AdapterWindow> {
        return when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> {
                val resolved = result.value
                try {
                    AdapterResult.Ready(resolved.window)
                } finally {
                    resolved.root.recycle()
                }
            }
            is AdapterResult.Failed -> result
            is AdapterResult.Unknown -> result
        }
    }

    override fun injectAndSend(
        payload: String,
        runId: String,
        callback: (AdapterResult<SubmissionAttempt>) -> Unit
    ) {
        when (val prepared = prepareSubmission(payload, runId)) {
            is AdapterResult.Ready -> dispatchSendGesture(prepared.value, callback)
            is AdapterResult.Failed -> callback(prepared)
            is AdapterResult.Unknown -> callback(prepared)
        }
    }

    /**
     * Performs insertion and exact read-back synchronously, but does not submit.
     * The returned Send bounds belong to the same freshly resolved window.
     */
    private fun prepareSubmission(
        payload: String,
        runId: String
    ): AdapterResult<PreparedSubmission> {
        if (payload.isBlank() || payload.length > MAX_PAYLOAD_CHARS || runId.isBlank()) {
            return AdapterResult.Failed("INVALID_PAYLOAD_OR_RUN_ID")
        }
        if (!BuildConfig.SEND_ENABLED || BuildConfig.DIAGNOSTIC_ONLY) {
            return AdapterResult.Failed("SEND_DISABLED_BY_BUILD_CONFIGURATION")
        }

        val initial = when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }
        var baselineTextViewCount = 0
        var baselineExactPayloadCount = 0
        try {
            when (val safety = checkContextLimitPreflight(initial.root, initial.window)) {
                is AdapterResult.Ready -> Unit
                is AdapterResult.Failed -> return safety
                is AdapterResult.Unknown -> return safety
            }
            val baseline = when (
                val result = VisibleTextEvidence.capture(initial.root, initial.window, payload)
            ) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return result
                is AdapterResult.Unknown -> return result
            }
            baselineTextViewCount = baseline.textViewCount
            baselineExactPayloadCount = baseline.exactPayloadCount
            if (baselineExactPayloadCount != 0) {
                return AdapterResult.Failed("PAYLOAD_ALREADY_VISIBLE_BEFORE_SEND")
            }
            val controls = findControls(initial.root, initial.window)
            try {
                controls.failure?.let { return AdapterResult.Unknown(it) }
                val composer = controls.composer
                    ?: return AdapterResult.Unknown("COMPOSER_UNAVAILABLE")
                val currentText = composer.text?.toString()
                    ?: return AdapterResult.Unknown("COMPOSER_TEXT_UNAVAILABLE")
                if (currentText.isNotEmpty()) {
                    return AdapterResult.Failed("COMPOSER_CONTAINS_EXISTING_DRAFT")
                }

                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        payload
                    )
                }
                if (!composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return AdapterResult.Unknown("ACTION_SET_TEXT_NOT_ACCEPTED")
                }
            } finally {
                controls.recycle()
            }
        } finally {
            initial.root.recycle()
        }

        // Reacquire the exact same application window and verify exact insertion.
        val refreshed = when (val result = AccessibilityWindowResolver.matches(service, initial.window)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }
        try {
            // Re-scan after insertion: a context-limit banner can appear only
            // once the payload has been placed in the composer.
            when (val safety = checkContextLimitPreflight(refreshed.root, refreshed.window)) {
                is AdapterResult.Ready -> Unit
                is AdapterResult.Failed -> return safety
                is AdapterResult.Unknown -> return safety
            }
            val controls = findControls(refreshed.root, refreshed.window)
            try {
                controls.failure?.let { return AdapterResult.Unknown("POST_INSERTION_$it") }
                val composerText = controls.composer?.text?.toString()
                    ?: return AdapterResult.Unknown("POST_INSERTION_COMPOSER_TEXT_UNAVAILABLE")
                if (composerText != payload) {
                    return AdapterResult.Unknown("EXACT_INSERTION_NOT_CONFIRMED")
                }

                val send = controls.sendAction
                    ?: return AdapterResult.Unknown("SEND_CONTROL_UNAVAILABLE")
                if (!send.isEnabled || !send.isVisibleToUser || !send.isClickable) {
                    return AdapterResult.Unknown("SEND_CONTROL_NOT_ACTIONABLE")
                }
                val sendBounds = controls.sendBounds
                    ?: return AdapterResult.Unknown("SEND_BOUNDS_UNAVAILABLE")
                if (sendBounds.isEmpty || !refreshed.window.asRect().contains(sendBounds)) {
                    return AdapterResult.Unknown("SEND_BOUNDS_OUTSIDE_DESTINATION_WINDOW")
                }

                expectedUiEvidence[runId] = ExpectedUiEvidence(
                    payload = payload,
                    baselineTextViewCount = baselineTextViewCount,
                    baselineExactPayloadCount = baselineExactPayloadCount
                )
                return AdapterResult.Ready(
                    PreparedSubmission(
                        runId = runId,
                        destinationWindow = refreshed.window,
                        payloadChars = payload.length,
                        sendBounds = Rect(sendBounds),
                        baselineTextViewCount = baselineTextViewCount,
                        baselineExactPayloadCount = baselineExactPayloadCount
                    )
                )
            } finally {
                controls.recycle()
            }
        } finally {
            refreshed.root.recycle()
        }
    }

    /**
     * Dispatches one tap at the center of the positively identified Send
     * control. Completion/cancellation is reported only from Android's callback.
     */
    private fun dispatchSendGesture(
        prepared: PreparedSubmission,
        callback: (AdapterResult<SubmissionAttempt>) -> Unit
    ) {
        // The preflight scan can take time. Re-resolve the exact same application
        // window and reacquire the composer/Send control immediately before the
        // irreversible gesture; never tap the bounds captured before this check.
        val expected = expectedUiEvidence[prepared.runId]
        if (expected == null) {
            callback(AdapterResult.Unknown("SEND_EXPECTED_PAYLOAD_EVIDENCE_MISSING"))
            return
        }
        val fresh = when (
            val result = AccessibilityWindowResolver.matches(service, prepared.destinationWindow)
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> {
                expectedUiEvidence.remove(prepared.runId)
                callback(result)
                return
            }
            is AdapterResult.Unknown -> {
                expectedUiEvidence.remove(prepared.runId)
                callback(result)
                return
            }
        }

        val bounds = try {
            when (val safety = checkContextLimitPreflight(fresh.root, fresh.window)) {
                is AdapterResult.Ready -> Unit
                is AdapterResult.Failed -> {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(safety)
                    return
                }
                is AdapterResult.Unknown -> {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(safety)
                    return
                }
            }

            val controls = findControls(fresh.root, fresh.window)
            try {
                controls.failure?.let {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_$it"))
                    return
                }
                val composer = controls.composer
                    ?: run {
                        expectedUiEvidence.remove(prepared.runId)
                        callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_COMPOSER_UNAVAILABLE"))
                        return
                    }
                if (composer.text?.toString() != expected.payload) {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_EXACT_PAYLOAD_MISMATCH"))
                    return
                }
                val send = controls.sendAction
                    ?: run {
                        expectedUiEvidence.remove(prepared.runId)
                        callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_SEND_UNAVAILABLE"))
                        return
                    }
                if (!send.isEnabled || !send.isVisibleToUser || !send.isClickable) {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_SEND_NOT_ACTIONABLE"))
                    return
                }
                val currentBounds = controls.sendBounds
                    ?: run {
                        expectedUiEvidence.remove(prepared.runId)
                        callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_SEND_BOUNDS_UNAVAILABLE"))
                        return
                    }
                if (currentBounds.isEmpty || !fresh.window.asRect().contains(currentBounds)) {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(AdapterResult.Unknown("PRE_SEND_REVALIDATION_SEND_BOUNDS_INVALID"))
                    return
                }
                Rect(currentBounds)
            } finally {
                controls.recycle()
            }
        } finally {
            fresh.root.recycle()
        }

        val windowBounds = prepared.destinationWindow.asRect()
        if (bounds.isEmpty || !windowBounds.contains(bounds)) {
            expectedUiEvidence.remove(prepared.runId)
            callback(AdapterResult.Unknown("SEND_GESTURE_BOUNDS_INVALID"))
            return
        }

        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, y)
        }
        val gesture = try {
            GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        path,
                        0L,
                        SEND_TAP_DURATION_MS
                    )
                )
                .build()
        } catch (_: Exception) {
            expectedUiEvidence.remove(prepared.runId)
            callback(AdapterResult.Unknown("SEND_GESTURE_BUILD_FAILED"))
            return
        }

        val callbackDelivered = AtomicBoolean(false)
        val gestureCallback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                if (callbackDelivered.compareAndSet(false, true)) {
                    callback(
                        AdapterResult.Ready(
                            SubmissionAttempt(
                                runId = prepared.runId,
                                destinationWindow = prepared.destinationWindow,
                                payloadChars = prepared.payloadChars,
                                sendActionCompleted = true
                            )
                        )
                    )
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                if (callbackDelivered.compareAndSet(false, true)) {
                    expectedUiEvidence.remove(prepared.runId)
                    callback(AdapterResult.Unknown("SEND_GESTURE_CANCELLED"))
                }
            }
        }

        val dispatched = try {
            service.dispatchGesture(gesture, gestureCallback, null)
        } catch (_: Exception) {
            false
        }
        if (!dispatched && callbackDelivered.compareAndSet(false, true)) {
            expectedUiEvidence.remove(prepared.runId)
            callback(AdapterResult.Unknown("SEND_GESTURE_NOT_DISPATCHED"))
        }
    }

    override fun verifyUiAcceptance(
        attempt: SubmissionAttempt
    ): AdapterResult<UiAcceptanceEvidence> {
        if (!attempt.sendActionCompleted ||
            attempt.destinationWindow.packageName != packageName
        ) {
            return AdapterResult.Failed("INVALID_SUBMISSION_ATTEMPT")
        }
        val expected = expectedUiEvidence.remove(attempt.runId)
            ?: return AdapterResult.Unknown("POST_SEND_EXPECTED_PAYLOAD_EVIDENCE_MISSING")
        val resolved = when (
            val result = AccessibilityWindowResolver.matches(service, attempt.destinationWindow)
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }
        try {
            val controls = findControls(resolved.root, resolved.window)
            try {
                controls.failure?.let { return AdapterResult.Unknown("POST_SEND_$it") }
                val text = controls.composer?.text?.toString()
                    ?: return AdapterResult.Unknown("POST_SEND_COMPOSER_TEXT_UNAVAILABLE")
                if (text.isNotEmpty()) {
                    return AdapterResult.Unknown("COMPOSER_NOT_CLEARED")
                }
                val visible = when (
                    val result = VisibleTextEvidence.capture(
                        resolved.root,
                        resolved.window,
                        expected.payload
                    )
                ) {
                    is AdapterResult.Ready -> result.value
                    is AdapterResult.Failed -> return result
                    is AdapterResult.Unknown -> return result
                }
                val exactPayloadVisible =
                    visible.exactPayloadCount > expected.baselineExactPayloadCount &&
                    visible.textViewCount > expected.baselineTextViewCount
                // The exact payload is visible, but the current ChatGPT
                // hierarchy has no validated outgoing-message container.
                // Do not mislabel a window-wide TextView match as an outgoing message.
                return AdapterResult.Ready(
                    UiAcceptanceEvidence(
                        composerEmpty = true,
                        newOutgoingMessageObserved = false,
                        exactPayloadVisible = exactPayloadVisible
                    )
                )
            } finally {
                controls.recycle()
            }
        } finally {
            resolved.root.recycle()
        }
    }

    private fun checkContextLimitPreflight(
        root: AccessibilityNodeInfo,
        window: AdapterWindow
    ): AdapterResult<Unit> {
        val scan = try {
            ContextLimitIndicatorScanner.scan(root, window.asRect())
        } catch (_: Exception) {
            return AdapterResult.Unknown("CHATGPT_CONTEXT_SCAN_EXCEPTION")
        }
        if (!scan.safeToProceed) {
            return if (scan.hasIndicator) {
                AdapterResult.Failed("FAILED_CONTEXT_LIMIT")
            } else {
                AdapterResult.Unknown("CHATGPT_CONTEXT_SCAN_INCOMPLETE")
            }
        }
        return AdapterResult.Ready(Unit)
    }

    private fun findControls(
        root: AccessibilityNodeInfo,
        window: AdapterWindow
    ): Controls {
        val windowBounds = window.asRect()
        val composerMatches = when (
            val result = AccessibilityTree.findAll(root) { node ->
                val bounds = Rect().also(node::getBoundsInScreen)
                node.className?.toString() == "android.widget.EditText" &&
                    node.isEditable && node.isEnabled && node.isVisibleToUser &&
                    !bounds.isEmpty && windowBounds.contains(bounds) &&
                    bounds.top >= window.top + windowBounds.height() * COMPOSER_TOP_FRACTION
            }
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return Controls(null, null, null, null, result.reason)
            is AdapterResult.Unknown -> return Controls(null, null, null, null, result.reason)
        }

        val sendLabels = when (
            val result = AccessibilityTree.findAll(root) { node ->
                node.contentDescription?.toString() == SEND_LABEL &&
                    node.isVisibleToUser
            }
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> {
                composerMatches.forEach { it.recycle() }
                return Controls(null, null, null, null, result.reason)
            }
            is AdapterResult.Unknown -> {
                composerMatches.forEach { it.recycle() }
                return Controls(null, null, null, null, result.reason)
            }
        }

        if (composerMatches.size != 1 || sendLabels.size != 1) {
            composerMatches.forEach { it.recycle() }
            sendLabels.forEach { it.recycle() }
            return Controls(
                null, null, null, null,
                if (composerMatches.size > 1) "COMPOSER_AMBIGUOUS"
                else if (sendLabels.size > 1) "SEND_LABEL_AMBIGUOUS"
                else "COMPOSER_OR_SEND_LABEL_NOT_FOUND"
            )
        }

        val composer = composerMatches.single()
        val composerBounds = Rect().also(composer::getBoundsInScreen)
        val sendLabel = sendLabels.single()
        val send = findClickableAncestor(sendLabel, windowBounds)
        sendLabel.recycle()

        if (send == null) {
            composer.recycle()
            return Controls(null, null, null, null, "SEND_CLICKABLE_ANCESTOR_NOT_FOUND")
        }

        val sendBounds = Rect().also(send::getBoundsInScreen)
        val maxDistance = (MAX_SEND_VERTICAL_DISTANCE_DP * service.resources.displayMetrics.density)
            .toInt().coerceAtLeast(1)
        if (!windowBounds.contains(sendBounds) ||
            abs(sendBounds.centerY() - composerBounds.centerY()) > maxDistance
        ) {
            composer.recycle()
            send.recycle()
            return Controls(null, null, null, null, "SEND_CONTROL_NOT_ASSOCIATED_WITH_COMPOSER")
        }

        return Controls(composer, composerBounds, send, sendBounds, null)
    }

    private fun findClickableAncestor(
        label: AccessibilityNodeInfo,
        window: Rect
    ): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(label)
        repeat(12) {
            val node = current ?: return null
            val bounds = Rect().also(node::getBoundsInScreen)
            if (node.isVisibleToUser && node.isEnabled && node.isClickable &&
                !bounds.isEmpty && window.contains(bounds)
            ) {
                current = null
                return node
            }
            val parent = try { node.parent } catch (_: Exception) { null }
            node.recycle()
            current = parent
        }
        current?.recycle()
        return null
    }

    override fun cancel() {
        // dispatchGesture has no operation handle; clear retained payload evidence.
        expectedUiEvidence.clear()
    }
}
