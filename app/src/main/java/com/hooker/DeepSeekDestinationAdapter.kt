package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Window-scoped DeepSeek destination adapter for an already-visible split-screen
 * session. It never launches DeepSeek or changes the user's window arrangement.
 *
 * One ACTION_CLICK is attempted only after exact insertion read-back and fresh
 * validation of the unique chat_send control in the same resolved window.
 */
internal class DeepSeekDestinationAdapter(
    private val service: AccessibilityService
) : DestinationAutomationAdapter {

    override val packageName: String = PACKAGE_NAME

    companion object {
        const val PACKAGE_NAME = "com.deepseek.chat"
        private const val SEND_VIEW_ID = "chat_send"
        private const val COMPOSER_TOP_FRACTION = 0.60f
        private const val MAX_PAYLOAD_CHARS = 4_000
    }

    private data class Controls(
        val composer: AccessibilityNodeInfo?,
        val send: AccessibilityNodeInfo?,
        val failure: String?
    ) {
        fun recycle() {
            composer?.recycle()
            send?.recycle()
        }
    }

    private data class ExpectedUiEvidence(
        val payload: String,
        val baselineTextViewCount: Int,
        val baselineExactPayloadCount: Int
    )

    private val expectedEvidence = ConcurrentHashMap<String, ExpectedUiEvidence>()

    override fun inspectWindow(): AdapterResult<AdapterWindow> =
        when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> {
                try {
                    AdapterResult.Ready(result.value.window)
                } finally {
                    result.value.root.recycle()
                }
            }
            is AdapterResult.Failed -> result
            is AdapterResult.Unknown -> result
        }

    override fun injectAndSend(
        payload: String,
        runId: String,
        callback: (AdapterResult<SubmissionAttempt>) -> Unit
    ) {
        when (val result = prepareAndSubmit(payload, runId)) {
            is AdapterResult.Ready -> callback(result)
            is AdapterResult.Failed -> callback(result)
            is AdapterResult.Unknown -> callback(result)
        }
    }

    private fun prepareAndSubmit(
        payload: String,
        runId: String
    ): AdapterResult<SubmissionAttempt> {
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
                    ?: return AdapterResult.Unknown("DEEPSEEK_COMPOSER_UNAVAILABLE")
                val existingText = composer.text?.toString().orEmpty()
                if (existingText.isNotEmpty()) {
                    return AdapterResult.Failed("DEEPSEEK_COMPOSER_CONTAINS_EXISTING_DRAFT")
                }

                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        payload
                    )
                }
                if (!composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return AdapterResult.Unknown("DEEPSEEK_ACTION_SET_TEXT_REJECTED")
                }
            } finally {
                controls.recycle()
            }
        } finally {
            initial.root.recycle()
        }

        val refreshed = when (
            val result = AccessibilityWindowResolver.matches(service, initial.window)
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }

        try {
            val controls = findControls(refreshed.root, refreshed.window)
            try {
                controls.failure?.let { return AdapterResult.Unknown("POST_INSERTION_$it") }
                val composer = controls.composer
                    ?: return AdapterResult.Unknown("POST_INSERTION_COMPOSER_UNAVAILABLE")
                if (composer.text?.toString() != payload) {
                    return AdapterResult.Unknown("DEEPSEEK_EXACT_INSERTION_NOT_CONFIRMED")
                }

                val send = controls.send
                    ?: return AdapterResult.Unknown("DEEPSEEK_SEND_CONTROL_UNAVAILABLE")
                if (!send.isEnabled || !send.isVisibleToUser || !send.isClickable) {
                    return AdapterResult.Unknown("DEEPSEEK_SEND_CONTROL_NOT_ACTIONABLE")
                }

                // Reacquire once more immediately before the single Send action.
                val finalWindow = when (
                    val result = AccessibilityWindowResolver.matches(service, refreshed.window)
                ) {
                    is AdapterResult.Ready -> result.value
                    is AdapterResult.Failed -> return result
                    is AdapterResult.Unknown -> return result
                }
                try {
                    val finalControls = findControls(finalWindow.root, finalWindow.window)
                    try {
                        finalControls.failure?.let { return AdapterResult.Unknown("PRE_SEND_$it") }
                        val finalComposer = finalControls.composer
                            ?: return AdapterResult.Unknown("PRE_SEND_COMPOSER_UNAVAILABLE")
                        if (finalComposer.text?.toString() != payload) {
                            return AdapterResult.Unknown("PRE_SEND_PAYLOAD_CHANGED")
                        }
                        val finalSend = finalControls.send
                            ?: return AdapterResult.Unknown("PRE_SEND_CONTROL_UNAVAILABLE")
                        if (!finalSend.isEnabled || !finalSend.isVisibleToUser || !finalSend.isClickable) {
                            return AdapterResult.Unknown("PRE_SEND_CONTROL_NOT_ACTIONABLE")
                        }

                        expectedEvidence[runId] = ExpectedUiEvidence(
                            payload = payload,
                            baselineTextViewCount = baselineTextViewCount,
                            baselineExactPayloadCount = baselineExactPayloadCount
                        )
                        if (!finalSend.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            expectedEvidence.remove(runId)
                            return AdapterResult.Unknown("DEEPSEEK_SEND_ACTION_REJECTED")
                        }

                        return AdapterResult.Ready(
                            SubmissionAttempt(
                                runId = runId,
                                destinationWindow = finalWindow.window,
                                payloadChars = payload.length,
                                sendActionCompleted = true
                            )
                        )
                    } finally {
                        finalControls.recycle()
                    }
                } finally {
                    finalWindow.root.recycle()
                }
            } finally {
                controls.recycle()
            }
        } finally {
            refreshed.root.recycle()
        }
    }

    override fun verifyUiAcceptance(
        attempt: SubmissionAttempt
    ): AdapterResult<UiAcceptanceEvidence> {
        if (!attempt.sendActionCompleted || attempt.destinationWindow.packageName != packageName) {
            return AdapterResult.Failed("INVALID_DEEPSEEK_SUBMISSION_ATTEMPT")
        }
        val expected = expectedEvidence.remove(attempt.runId)
            ?: return AdapterResult.Unknown("DEEPSEEK_EXPECTED_EVIDENCE_MISSING")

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
                val composerText = controls.composer?.text?.toString()
                    ?: return AdapterResult.Unknown("POST_SEND_COMPOSER_TEXT_UNAVAILABLE")
                if (composerText.isNotEmpty()) {
                    return AdapterResult.Unknown("DEEPSEEK_COMPOSER_NOT_CLEARED")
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

                // This helper scans the visible window, not a validated message
                // item. Preserve the observation as diagnostic evidence only.
                return AdapterResult.Ready(
                    UiAcceptanceEvidence(
                        status = AcceptanceStatus.AMBIGUOUS,
                        targetWindowMatched = true,
                        baselineEstablished = true,
                        composerEmpty = true,
                        newOutgoingMessageObserved = false,
                        exactPayloadVisible = exactPayloadVisible,
                        senderEvidence = SenderEvidence.UNKNOWN,
                        stableObservations = 1,
                        reasonCode = "OUTGOING_MESSAGE_CONTAINER_NOT_SEMANTICALLY_IDENTIFIED"
                    )
                )
            } finally {
                controls.recycle()
            }
        } finally {
            resolved.root.recycle()
        }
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
            is AdapterResult.Failed -> return Controls(null, null, result.reason)
            is AdapterResult.Unknown -> return Controls(null, null, result.reason)
        }

        val sendMatches = when (
            val result = AccessibilityTree.findAll(root) { node ->
                val id = node.viewIdResourceName.orEmpty()
                (id == SEND_VIEW_ID || id == "$packageName:id/$SEND_VIEW_ID") &&
                    node.isVisibleToUser && node.isEnabled && node.isClickable &&
                    Rect().also(node::getBoundsInScreen).let { !it.isEmpty && windowBounds.contains(it) }
            }
        ) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> {
                composerMatches.forEach { it.recycle() }
                return Controls(null, null, result.reason)
            }
            is AdapterResult.Unknown -> {
                composerMatches.forEach { it.recycle() }
                return Controls(null, null, result.reason)
            }
        }

        if (composerMatches.size != 1 || sendMatches.size != 1) {
            composerMatches.forEach { it.recycle() }
            sendMatches.forEach { it.recycle() }
            return Controls(
                null,
                null,
                if (composerMatches.size > 1) "DEEPSEEK_COMPOSER_AMBIGUOUS"
                else if (sendMatches.size > 1) "DEEPSEEK_SEND_CONTROL_AMBIGUOUS"
                else "DEEPSEEK_COMPOSER_OR_SEND_NOT_FOUND"
            )
        }

        return Controls(composerMatches.single(), sendMatches.single(), null)
    }

    override fun cancel() {
        expectedEvidence.clear()
    }
}
