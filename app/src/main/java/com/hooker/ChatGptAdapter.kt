package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

/**
 * One-way prototype destination adapter: DeepSeek -> ChatGPT.
 *
 * The Send path is guarded by the existing build-time switches. It inserts only
 * into a uniquely identified empty composer, reacquires the window and verifies
 * exact insertion, then attempts exactly one ACTION_CLICK on a uniquely labelled
 * and spatially associated Send control. It never retries or claims backend delivery.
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
        try {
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

                // Exactly one semantic click attempt. No coordinate guessing or retry.
                val accepted = send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (!accepted) return AdapterResult.Unknown("SEND_CLICK_NOT_ACCEPTED")

                return AdapterResult.Ready(
                    SubmissionAttempt(
                        runId = runId,
                        destinationWindow = refreshed.window,
                        payloadChars = payload.length,
                        sendActionAccepted = true
                    )
                )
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
        if (!attempt.sendActionAccepted ||
            attempt.destinationWindow.packageName != packageName
        ) {
            return AdapterResult.Failed("INVALID_SUBMISSION_ATTEMPT")
        }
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
                // This is UI-level acceptance evidence only, not backend delivery proof.
                return AdapterResult.Ready(UiAcceptanceEvidence(composerEmpty = true))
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
        // Synchronous operations own no scheduled work.
    }
}
