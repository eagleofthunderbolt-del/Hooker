package com.hooker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Destination-only test. No source extraction, coordinate gestures, or submission retries.
 * Polling supplements accessibility events because Compose may not emit a useful event
 * for every text or window transition.
 */
internal class TransferEngine(
    private val service: AccessibilityService,
    private val onFinished: (String) -> Unit
) {
    companion object {
        const val DEEPSEEK_PACKAGE = "com.deepseek.chat"
        const val TEST_PAYLOAD = "TEST_PAYLOAD_FROM_HOOKER"

        private const val TAG = "HookerTransfer"
        private const val SEND_VIEW_ID = "chat_send"
        private const val POLL_INTERVAL_MS = 150L
        private const val INSERTION_TIMEOUT_MS = 2_000L
        private const val NODE_DISCOVERY_TIMEOUT_MS = 5_000L
        private const val GLOBAL_TIMEOUT_MS = 15_000L
        private const val WAKEUP_RETRY_DELAY_MS = 750L
    }

    private enum class Stage {
        IDLE, WAIT_FOREGROUND, WAIT_INSERTION, WAIT_CLEAR, FINISHED
    }

    private val handler = Handler(Looper.getMainLooper())
    // The watchdog clock runs independently of the accessibility/main-thread poll loop.
    // State transitions remain serialized on the main thread.
    private val timeoutExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "HookerTransferTimeout").apply { isDaemon = true }
    }
    private val globalDeadlineExpired = AtomicBoolean(false)
    private var stage = Stage.IDLE
    private var payload = ""
    private var foregroundConfirmed = false
    private var stageStartedAt = 0L
    private var foregroundTime = 0L
    private var stableWindowId = -1
    private var wakeUpAttempted = false
    private var wakeUpPending = false
    private var wakeUpRetryNotBefore = 0L
    private var payloadOccurrenceBaseline: Int? = null
    private var lastMessageEvidenceCheckAt = 0L

    private var pollTask: Runnable? = null
    private var globalTimeoutFuture: ScheduledFuture<*>? = null

    val isRunning: Boolean
        get() = stage != Stage.IDLE && stage != Stage.FINISHED

    fun start(value: String): Boolean {
        if (isRunning || value.isEmpty()) return false

        payload = value
        foregroundConfirmed = false
        foregroundTime = 0L
        stableWindowId = -1
        wakeUpAttempted = false
        wakeUpPending = false
        wakeUpRetryNotBefore = 0L
        globalDeadlineExpired.set(false)
        payloadOccurrenceBaseline = null
        lastMessageEvidenceCheckAt = 0L
        lastWaitingLogAt = 0L
        lastPollLogAt = 0L
        lastLoggedPackage = null
        stage = Stage.WAIT_FOREGROUND
        stageStartedAt = SystemClock.uptimeMillis()

        val launchIntent =
            service.packageManager.getLaunchIntentForPackage(DEEPSEEK_PACKAGE)
        if (launchIntent == null) {
            finish("FAILED_APP_NOT_INSTALLED")
            return false
        }
        DiagnosticLogger.i(TAG, "stage=WAIT_FOREGROUND launching package=$DEEPSEEK_PACKAGE")

        val timeoutScheduledUptime = SystemClock.uptimeMillis()
        val timeoutScheduledElapsed = SystemClock.elapsedRealtime()
        val timeoutScheduledWall = System.currentTimeMillis()
        DiagnosticLogger.i(
            TAG,
            "global watchdog scheduling delayMs=$GLOBAL_TIMEOUT_MS " +
                "scheduledUptime=$timeoutScheduledUptime targetUptime=${timeoutScheduledUptime + GLOBAL_TIMEOUT_MS} " +
                "scheduledElapsed=$timeoutScheduledElapsed scheduledWall=$timeoutScheduledWall"
        )
        globalTimeoutFuture = timeoutExecutor.schedule({
            val firedUptime = SystemClock.uptimeMillis()
            val firedElapsed = SystemClock.elapsedRealtime()
            val firedWall = System.currentTimeMillis()
            globalDeadlineExpired.set(true)
            DiagnosticLogger.w(
                TAG,
                "global watchdog expired independently of main looper " +
                    "uptimeDeltaMs=${firedUptime - timeoutScheduledUptime} " +
                    "elapsedDeltaMs=${firedElapsed - timeoutScheduledElapsed} " +
                    "wallDeltaMs=${firedWall - timeoutScheduledWall}"
            )
            // Main-thread cleanup may be delayed, but the deadline signal is
            // recorded independently and checked at each state-machine entry.
            handler.post {
                if (isRunning) finish("FAILED_GLOBAL_TIMEOUT")
            }
        }, GLOBAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)

        schedulePoll(0L)

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            DiagnosticLogger.i(TAG, "Attempting to launch DeepSeek via Intent")
            service.startActivity(launchIntent)
            DiagnosticLogger.i(TAG, "startActivity returned without exception")
            true
        } catch (error: Exception) {
            DiagnosticLogger.e(
                TAG,
                "startActivity threw: ${error.message ?: error.javaClass.simpleName}"
            )
            finish("FAILED_LAUNCH_EXCEPTION")
            false
        }
    }

    fun onAccessibilityEvent(event: AccessibilityEvent, root: AccessibilityNodeInfo?) {
        if (!isRunning || event.packageName?.toString() != DEEPSEEK_PACKAGE) return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            confirmForeground("TYPE_WINDOW_STATE_CHANGED")
        }

        if (!foregroundConfirmed) return
        if (root?.packageName?.toString() != DEEPSEEK_PACKAGE) return

        advance(root)
    }

    private fun confirmForeground(reason: String) {
        if (foregroundConfirmed || stage != Stage.WAIT_FOREGROUND) return

        foregroundConfirmed = true
        foregroundTime = SystemClock.uptimeMillis()
        stageStartedAt = foregroundTime
        // The single global deadline remains active across every transfer stage.
        DiagnosticLogger.i(TAG, "foreground confirmed via $reason; interaction deadline=15s")
    }

    private fun schedulePoll(delayMs: Long = POLL_INTERVAL_MS) {
        if (!isRunning) return
        pollTask?.let(handler::removeCallbacks)
        val task = Runnable {
            if (!isRunning) return@Runnable
            if (checkGlobalDeadline()) return@Runnable

            val root = service.rootInActiveWindow
            try {
                val activePackage = root?.packageName?.toString() ?: "<null>"
                val activeWindowId = root?.windowId ?: -1
                val pollNow = SystemClock.uptimeMillis()
                if (activePackage != lastLoggedPackage || pollNow - lastPollLogAt >= 500L) {
                    lastLoggedPackage = activePackage
                    lastPollLogAt = pollNow
                    DiagnosticLogger.i(
                        TAG,
                        "poll activeWindow package=$activePackage windowId=$activeWindowId stage=$stage"
                    )
                }

                if (root != null && activePackage == DEEPSEEK_PACKAGE) {
                    if (!foregroundConfirmed) {
                        confirmForeground("ACTIVE_WINDOW_POLL")
                    }
                    if (foregroundConfirmed) advance(root)
                }
            } finally {
                root?.recycle()
            }

            if (isRunning) schedulePoll(POLL_INTERVAL_MS)
        }
        pollTask = task
        handler.postDelayed(task, delayMs)
    }

    private fun advance(root: AccessibilityNodeInfo) {
        if (checkGlobalDeadline()) return
        when (stage) {
            Stage.WAIT_FOREGROUND -> prepareAndInsert(root)
            Stage.WAIT_INSERTION -> verifyInsertionAndSend(root)
            Stage.WAIT_CLEAR -> verifyComposerCleared(root)
            else -> Unit
        }
    }

    private fun prepareAndInsert(root: AccessibilityNodeInfo) {
        val composer = findSingleComposer(root)
        if (composer == null) {
            if (isAmbiguousOrFinished()) return

            val now = SystemClock.uptimeMillis()
            if (stableWindowId != root.windowId) {
                stableWindowId = root.windowId
                foregroundTime = now
                DiagnosticLogger.i(TAG, "DeepSeek active window observed windowId=$stableWindowId; stability timer started")
            }

            if (now - foregroundTime < 1_000L) {
                logWaiting("WAIT_FOREGROUND: waiting for stable DeepSeek window")
                return
            }

            // Check the stage deadline before any early-returning wake-up lookup.
            if (stageExpired(NODE_DISCOVERY_TIMEOUT_MS)) {
                finish("FAILED_COMPOSER_NOT_FOUND")
                return
            }

            if (!wakeUpAttempted && !wakeUpPending) {
                if (now < wakeUpRetryNotBefore) return
                val wakeTarget = findWakeUpTarget(root)
                if (wakeTarget == null) {
                    if (!isAmbiguousOrFinished()) {
                        logWaiting("WAIT_FOREGROUND: neither chat_voice_placeholder nor chat_input_bar is exposed")
                    }
                    return
                }

                val (targetId, targetNode) = wakeTarget
                try {
                    if (!targetNode.isVisibleToUser || !targetNode.isEnabled) {
                        DiagnosticLogger.w(TAG, "$targetId is not visible/enabled; wake-up skipped")
                        return
                    }

                    DiagnosticLogger.i(TAG, "Attempting ACTION_FOCUS on $targetId")
                    val focusAccepted = targetNode.performAction(
                        AccessibilityNodeInfo.ACTION_FOCUS
                    )
                    DiagnosticLogger.i(TAG, "ACTION_FOCUS $targetId accepted=$focusAccepted")

                    wakeUpPending = true
                    handler.postDelayed({
                        if (!isRunning || stage != Stage.WAIT_FOREGROUND) {
                            wakeUpPending = false
                            return@postDelayed
                        }

                        val currentRoot = service.rootInActiveWindow
                        try {
                            if (currentRoot?.packageName?.toString() != DEEPSEEK_PACKAGE ||
                                currentRoot.windowId != stableWindowId
                            ) {
                                DiagnosticLogger.w(TAG, "wake-up gesture skipped: DeepSeek active window changed")
                                wakeUpPending = false
                                return@postDelayed
                            }

                            val currentComposer = findSingleComposer(currentRoot)
                            if (currentComposer != null) {
                                currentComposer.recycle()
                                wakeUpPending = false
                                DiagnosticLogger.i(TAG, "composer appeared after ACTION_FOCUS; gesture not needed")
                                return@postDelayed
                            }
                            if (isAmbiguousOrFinished()) {
                                wakeUpPending = false
                                return@postDelayed
                            }

                            val freshTarget = findWakeUpTarget(currentRoot)
                            if (freshTarget == null) {
                                if (!isAmbiguousOrFinished()) {
                                    DiagnosticLogger.w(TAG, "wake-up gesture skipped: no unique live placeholder/input-bar target")
                                }
                                wakeUpPending = false
                                return@postDelayed
                            }

                            val (freshTargetId, freshTargetNode) = freshTarget
                            try {
                                if (!freshTargetNode.isVisibleToUser || !freshTargetNode.isEnabled) {
                                    DiagnosticLogger.w(TAG, "$freshTargetId is not visible/enabled; gesture skipped")
                                    wakeUpPending = false
                                    return@postDelayed
                                }

                                DiagnosticLogger.i(TAG, "Dispatching gesture tap on $freshTargetId after 500ms focus wait")
                                val accepted = tapCenterOfNode(freshTargetNode, freshTargetId)
                                if (accepted) {
                                    // Consume the wake-up attempt only when Android accepts
                                    // the gesture for dispatch, not before that decision.
                                    wakeUpAttempted = true
                                    DiagnosticLogger.i(TAG, "$freshTargetId gesture dispatch accepted=true; wake-up attempt consumed")
                                } else {
                                    wakeUpRetryNotBefore = SystemClock.uptimeMillis() + WAKEUP_RETRY_DELAY_MS
                                    DiagnosticLogger.w(
                                        TAG,
                                        "$freshTargetId gesture dispatch rejected; attempt remains available, retryAfterMs=$WAKEUP_RETRY_DELAY_MS"
                                    )
                                }
                            } finally {
                                freshTargetNode.recycle()
                            }
                        } finally {
                            currentRoot?.recycle()
                            wakeUpPending = false
                        }
                    }, 500L)
                } finally {
                    targetNode.recycle()
                }
                return
            }

            if (stageExpired(NODE_DISCOVERY_TIMEOUT_MS)) {
                finish("FAILED_COMPOSER_NOT_FOUND")
            } else {
                logWaiting("WAIT_FOREGROUND: composer not exposed; wakeUpAttempted=$wakeUpAttempted wakeUpPending=$wakeUpPending")
            }
            return
        }

        try {
            val currentText = composer.text?.toString().orEmpty().trim()
            val hintText = composer.hintText?.toString().orEmpty().trim()

            // Do not log arbitrary composer contents: diagnostics must not leak user drafts.
            // If the value is a formatting/whitespace variant of the known placeholder,
            // its code units are safe and useful for identifying invisible characters.
            val placeholderCandidate = currentText.filterNot {
                it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt()
            }
            val knownPlaceholderVariant = placeholderCandidate == "Typeamessage"
            val codeUnits = if (knownPlaceholderVariant) {
                currentText.map { "U+%04X".format(it.code) }.joinToString(" ")
            } else {
                "<not logged>"
            }
            DiagnosticLogger.i(
                TAG,
                "Draft check: currentLen=${currentText.length}, hintLen=${hintText.length}, " +
                    "textEmpty=${currentText.isEmpty()}, equalsHint=${currentText == hintText}, " +
                    "equalsPlaceholder=${currentText == "Type a message"}, " +
                    "knownPlaceholderVariant=$knownPlaceholderVariant, codeUnits=$codeUnits"
            )

            // Compose may expose the visual placeholder as node text rather than hintText.
            // Treat the composer as dirty only when its text is not the exposed hint or
            // DeepSeek's known empty-composer placeholder.
            val isDirty = currentText.isNotEmpty() &&
                currentText != hintText &&
                currentText != "Type a message"

            if (isDirty) {
                finish("FAILED_DIRTY_COMPOSER")
                return
            }

            if (!composer.isEnabled || !composer.isVisibleToUser) {
                finish("FAILED_COMPOSER_UNAVAILABLE")
                return
            }

            if (checkGlobalDeadline()) return
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    payload
                )
            }

            if (!composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                finish("FAILED_SET_TEXT_ACTION_REJECTED")
                return
            }

            stage = Stage.WAIT_INSERTION
            stageStartedAt = SystemClock.uptimeMillis()
            DiagnosticLogger.i(TAG, "stage=WAIT_INSERTION ACTION_SET_TEXT accepted; polling for exact text")
        } finally {
            composer.recycle()
        }
    }


    /**
     * Dispatches one tap at the center of a uniquely selected, currently visible node.
     * Bounds are read from the live accessibility node; no dump coordinates are stored.
     */
    private fun activeWindowSnapshot(): String {
        val root = service.rootInActiveWindow ?: return "<null>"
        return try {
            "${root.packageName ?: "<null>"}#${root.windowId}"
        } finally {
            root.recycle()
        }
    }

    private fun tapCenterOfNode(node: AccessibilityNodeInfo, targetId: String): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val enabled = node.isEnabled
        val visible = node.isVisibleToUser
        val clickable = node.isClickable
        if (bounds.isEmpty) {
            DiagnosticLogger.w(
                TAG,
                "gesture skipped target=$targetId reason=EMPTY_BOUNDS enabled=$enabled " +
                    "visible=$visible clickable=$clickable activeWindow=${activeWindowSnapshot()}"
            )
            return false
        }

        val x = bounds.centerX().toFloat()
        val y = if (targetId == "chat_input_bar") {
            (bounds.top + minOf(40, bounds.height() / 4)).toFloat()
        } else {
            bounds.centerY().toFloat()
        }
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 50L))
            .build()

        val windowBefore = activeWindowSnapshot()
        DiagnosticLogger.i(
            TAG,
            "gesture dispatch target=$targetId bounds=$bounds tapX=$x tapY=$y " +
                "enabled=$enabled visible=$visible clickable=$clickable " +
                "activeWindowBefore=$windowBefore"
        )
        val accepted = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    DiagnosticLogger.i(
                        TAG,
                        "gesture callback=COMPLETED target=$targetId bounds=$bounds tapX=$x tapY=$y " +
                            "activeWindowAtCallback=${activeWindowSnapshot()}"
                    )
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    DiagnosticLogger.w(
                        TAG,
                        "gesture callback=CANCELLED target=$targetId bounds=$bounds tapX=$x tapY=$y " +
                            "activeWindowAtCallback=${activeWindowSnapshot()}"
                    )
                }
            },
            handler
        )
        val windowAfter = activeWindowSnapshot()
        DiagnosticLogger.i(
            TAG,
            "gesture dispatch result target=$targetId accepted=$accepted activeWindowAfterDispatch=$windowAfter"
        )
        return accepted
    }

    private fun verifyInsertionAndSend(root: AccessibilityNodeInfo) {
        val composer = findSingleComposer(root)
        if (composer == null) {
            if (isAmbiguousOrFinished()) return
            if (stageExpired(INSERTION_TIMEOUT_MS)) {
                finish("FAILED_COMPOSER_LOST_AFTER_INSERTION")
            } else {
                logWaiting("WAIT_INSERTION: composer temporarily unavailable")
            }
            return
        }

        var inserted = false
        try {
            inserted = composer.text?.toString() == payload
        } finally {
            composer.recycle()
        }

        if (!inserted) {
            if (stageExpired(INSERTION_TIMEOUT_MS)) {
                finish("FAILED_INSERTION_NOT_CONFIRMED")
            } else {
                logWaiting("WAIT_INSERTION: exact payload not visible yet")
            }
            return
        }

        val send = findSingleSend(root)
        if (send == null) {
            if (isAmbiguousOrFinished()) return
            finish("FAILED_UI_STATE_UNKNOWN_OR_BUSY")
            return
        }

        try {
            if (!BuildConfig.SEND_ENABLED || BuildConfig.DIAGNOSTIC_ONLY) {
                finish("FAILED_SEND_DISABLED")
                return
            }
            if (!send.isEnabled || !send.isVisibleToUser || !send.isClickable) {
                finish("FAILED_SEND_UNAVAILABLE_AFTER_INSERTION")
                return
            }

            // Record the visible occurrence count before the one permitted submission.
            // A later increase inside chat_message_list is positive evidence of a new message,
            // and avoids mistaking an older identical test payload for this submission.
            payloadOccurrenceBaseline = countPayloadMessages(root)
            DiagnosticLogger.i(
                TAG,
                "pre-send message evidence baseline=$payloadOccurrenceBaseline"
            )

            // Re-check after tree traversal so an expired watchdog cannot be followed by
            // a late submission action. Dispatch acceptance is not proof of delivery.
            if (checkGlobalDeadline()) return
            if (!tapCenterOfNode(send, "chat_send")) {
                finish("FAILED_SEND_GESTURE_DISPATCH_REJECTED")
                return
            }

            stage = Stage.WAIT_CLEAR
            stageStartedAt = SystemClock.uptimeMillis()
            DiagnosticLogger.i(TAG, "stage=WAIT_CLEAR SEND_GESTURE dispatch accepted; awaiting composer clear")
        } finally {
            send.recycle()
        }
    }

    private fun verifyComposerCleared(root: AccessibilityNodeInfo) {
        val composerLookupStartedAt = SystemClock.uptimeMillis()
        val composer = findSingleComposer(root)
        val composerLookupDuration = SystemClock.uptimeMillis() - composerLookupStartedAt
        if (composerLookupDuration >= 100L) {
            DiagnosticLogger.w(TAG, "WAIT_CLEAR composer tree lookup durationMs=$composerLookupDuration")
        }
        var composerPositivelyEmpty = false
        if (composer != null) {
            try {
                val text = composer.text?.toString().orEmpty().trim()
                val hint = composer.hintText?.toString().orEmpty().trim()
                // Clearing is necessary but not sufficient: the destination must
                // also expose a newly added message containing this exact payload.
                composerPositivelyEmpty = text.isEmpty() ||
                    (hint.isNotEmpty() && text == hint) ||
                    text == "Type a message"
                if (!composerPositivelyEmpty) {
                    logWaiting("WAIT_CLEAR: identified composer still contains text")
                }
            } finally {
                composer.recycle()
            }
        } else if (isAmbiguousOrFinished()) {
            return
        }

        // Require both an identified empty composer and a new exact-payload message.
        // This prevents a pre-existing empty composer from being mistaken for success.
        val now = SystemClock.uptimeMillis()
        if (now - lastMessageEvidenceCheckAt >= 500L) {
            lastMessageEvidenceCheckAt = now
            val messageScanStartedAt = SystemClock.uptimeMillis()
            val currentCount = countPayloadMessages(root)
            val messageScanDuration = SystemClock.uptimeMillis() - messageScanStartedAt
            val baseline = payloadOccurrenceBaseline
            DiagnosticLogger.i(
                TAG,
                "WAIT_CLEAR message evidence baseline=$baseline current=$currentCount " +
                    "composerEmpty=$composerPositivelyEmpty scanDurationMs=$messageScanDuration"
            )
            if (composerPositivelyEmpty && baseline != null &&
                currentCount != null && currentCount > baseline
            ) {
                DiagnosticLogger.i(TAG, "WAIT_CLEAR positive evidence=new_payload_message_and_composer_cleared")
                finish("UI_ACCEPTED_NEW_MESSAGE_COMPOSER_CLEARED_BACKEND_UNCONFIRMED")
                return
            }
        }

        logWaiting(
            when {
                composer == null -> "WAIT_CLEAR: composer temporarily unavailable; waiting for positive evidence"
                !composerPositivelyEmpty -> "WAIT_CLEAR: composer is not positively empty"
                else -> "WAIT_CLEAR: no new exact-payload message evidence yet"
            }
        )
    }

    /**
     * Counts direct message children whose subtree exposes this transfer's exact payload.
     * Only text inside the unique chat_message_list subtree is inspected.
     * Null means the container is absent or ambiguous, so it cannot prove submission.
     */
    private fun countPayloadMessages(root: AccessibilityNodeInfo): Int? {
        val lists = findNodesByResourceId(root, "chat_message_list")
        if (lists.size != 1) {
            lists.forEach { it.recycle() }
            return null
        }

        val messageList = lists.single()
        try {
            val firstIndex = (messageList.childCount - 30).coerceAtLeast(0)
            var matches = 0
            for (index in firstIndex until messageList.childCount) {
                val child = messageList.getChild(index) ?: continue
                try {
                    val budget = intArrayOf(1_500)
                    if (subtreeContainsExactText(child, payload, 0, budget)) {
                        matches++
                    }
                } finally {
                    child.recycle()
                }
            }
            return matches
        } finally {
            messageList.recycle()
        }
    }

    private fun subtreeContainsExactText(
        node: AccessibilityNodeInfo,
        expected: String,
        depth: Int,
        budget: IntArray
    ): Boolean {
        if (depth > 30 || budget[0]-- <= 0) return false
        if (node.text?.toString() == expected) return true

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                if (subtreeContainsExactText(child, expected, depth + 1, budget)) {
                    return true
                }
            } finally {
                child.recycle()
            }
        }
        return false
    }

    private fun findSingleComposer(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectEditTexts(root, matches)

        if (matches.size > 1) {
            matches.forEach { it.recycle() }
            finish("FAILED_AMBIGUOUS_COMPOSER")
            return null
        }
        if (matches.isEmpty()) return null

        val node = matches.single()
        if (!node.isVisibleToUser || !node.isEnabled) {
            node.recycle()
            finish("FAILED_COMPOSER_UNAVAILABLE")
            return null
        }
        return node
    }

    private fun collectEditTexts(
        node: AccessibilityNodeInfo,
        matches: MutableList<AccessibilityNodeInfo>
    ) {
        if (node.className?.toString() == "android.widget.EditText" && node.isEditable) {
            matches += AccessibilityNodeInfo.obtain(node)
        }

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                collectEditTexts(child, matches)
            } finally {
                child.recycle()
            }
        }
    }

    /**
     * Prefer the actual text-entry placeholder. Fall back to the containing input bar
     * only when the placeholder tag is absent. Every returned node is an owned copy.
     */
    private fun findWakeUpTarget(root: AccessibilityNodeInfo): Pair<String, AccessibilityNodeInfo>? {
        val placeholders = findNodesByResourceId(root, "chat_voice_placeholder")
        if (placeholders.size > 1) {
            placeholders.forEach { it.recycle() }
            finish("FAILED_AMBIGUOUS_WAKEUP_TARGET")
            return null
        }
        if (placeholders.size == 1) {
            return "chat_voice_placeholder" to placeholders.single()
        }
        placeholders.forEach { it.recycle() }

        val inputBars = findNodesByResourceId(root, "chat_input_bar")
        if (inputBars.size > 1) {
            inputBars.forEach { it.recycle() }
            finish("FAILED_AMBIGUOUS_WAKEUP_TARGET")
            return null
        }
        return inputBars.singleOrNull()?.let { "chat_input_bar" to it }
    }

    /**
     * DeepSeek's current accessibility tree exposes Compose test-tag IDs as raw names
     * (for example "chat_input_bar"), while conventional Android views may expose
     * fully-qualified resource names. Match only those two exact representations.
     *
     * Returned nodes are owned copies; callers must recycle every result.
     */
    private fun findNodesByResourceId(
        root: AccessibilityNodeInfo,
        shortId: String
    ): MutableList<AccessibilityNodeInfo> {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectNodesByResourceId(root, shortId, matches)
        return matches
    }

    private fun collectNodesByResourceId(
        node: AccessibilityNodeInfo,
        shortId: String,
        matches: MutableList<AccessibilityNodeInfo>
    ) {
        val resourceName = node.viewIdResourceName
        if (resourceName == shortId ||
            resourceName == "$DEEPSEEK_PACKAGE:id/$shortId"
        ) {
            matches += AccessibilityNodeInfo.obtain(node)
        }

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                collectNodesByResourceId(child, shortId, matches)
            } finally {
                child.recycle()
            }
        }
    }

    /** Returns the original query result; the caller owns and recycles it. */
    private fun findSingleSend(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = findNodesByResourceId(root, SEND_VIEW_ID)
        if (matches.size > 1) {
            matches.forEach { it.recycle() }
            finish("FAILED_UI_STATE_UNKNOWN_OR_BUSY")
            return null
        }
        return matches.singleOrNull()
    }

    private fun checkGlobalDeadline(): Boolean {
        if (!globalDeadlineExpired.get()) return false
        if (isRunning) finish("FAILED_GLOBAL_TIMEOUT")
        return true
    }

    private fun stageExpired(timeoutMs: Long): Boolean =
        SystemClock.uptimeMillis() - stageStartedAt >= timeoutMs

    private fun isAmbiguousOrFinished(): Boolean =
        stage == Stage.FINISHED || !isRunning

    private var lastWaitingLogAt = 0L
    private var lastPollLogAt = 0L
    private var lastLoggedPackage: String? = null

    private fun logWaiting(message: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastWaitingLogAt >= 1_000L) {
            lastWaitingLogAt = now
            DiagnosticLogger.w(TAG, message)
        }
    }

    private fun finish(result: String) {
        if (stage == Stage.IDLE || stage == Stage.FINISHED) return

        stage = Stage.FINISHED
        pollTask?.let(handler::removeCallbacks)
        globalTimeoutFuture?.cancel(false)
        pollTask = null
        globalTimeoutFuture = null
        payload = ""
        payloadOccurrenceBaseline = null
        wakeUpAttempted = false
        wakeUpPending = false
        wakeUpRetryNotBefore = 0L

        DiagnosticLogger.i(TAG, "transfer finished result=$result")
        onFinished(result)
    }

    fun cancel() {
        if (isRunning) finish("FAILED_CANCELLED")
    }

    fun shutdown() {
        cancel()
        timeoutExecutor.shutdownNow()
    }
}
