package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Accessibility bridge for diagnostics and the explicitly user-triggered transfers. */
class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"

        @Volatile private var activeService: HookerAccessibilityService? = null
        @Volatile private var targetPackages: Set<String> = emptySet()
        @Volatile private var configuredChatGptPackage: String? = null

        @Volatile
        var latestDump: String? = null
            private set

        @Volatile
        var latestTransferStatus: String? = null
            private set

        @Volatile
        var latestExtractedMessage: String? = null
            private set

        @Volatile
        var latestCrossAppStatus: String? = null
            private set

        @Volatile
        var latestChatGptCaptureStatus: String? = null
            private set

        @Volatile
        var latestChatGptSafetyGateStatus: String? = null
            private set

        @Volatile
        var latestChatGptDiscoveryStatus: String? = null
            private set

        @Volatile
        var latestChatGptInsertionStatus: String? = null
            private set

        fun configureTargetPackages(packages: Set<String>, chatGptPackage: String?) {
            targetPackages = packages.toSet()
            configuredChatGptPackage = chatGptPackage
        }

        fun armChatGptTreeDump(): Boolean =
            activeService?.armChatGptCaptureInternal(lastMessageOnly = false) ?: false

        fun armChatGptLastMessageDump(): Boolean =
            activeService?.armChatGptCaptureInternal(lastMessageOnly = true) ?: false

        fun armChatGptSafetyGateTest(): Boolean =
            activeService?.armChatGptSafetyGateTestInternal() ?: false

        fun startChatGptDiscoveryTest(): Boolean {
            val service = activeService
            if (service == null) {
                latestChatGptDiscoveryStatus = "FAILED_SERVICE_DISCONNECTED"
                return false
            }
            return service.startChatGptDiscoveryTestInternal()
        }

        fun startChatGptInsertionDiagnostic(): Boolean {
            val service = activeService
            if (service == null) {
                latestChatGptInsertionStatus = "FAILED_SERVICE_DISCONNECTED"
                return false
            }
            return service.startChatGptInsertionDiagnosticInternal()
        }

        fun armTreeDump(): Boolean = activeService?.armDump(applyFilter = true) ?: false

        fun armUnfilteredTreeDump(): Boolean =
            activeService?.armDump(applyFilter = false) ?: false
        fun armLastMessageDump(): Boolean = activeService?.armLastMessageDumpInternal() ?: false
        fun armDeepSeekToChatGPTTransfer(): Boolean =
            activeService?.armDeepSeekToChatGPTTransferInternal() ?: false

        fun isConnected(): Boolean = activeService != null

        fun startDeepSeekTest(): Boolean {
            val service = activeService
            if (service == null) {
                latestTransferStatus = "FAILED_SERVICE_DISCONNECTED"
                return false
            }
            return service.startDeepSeekTestInternal()
        }
    }

    @Volatile private var dumpArmed = false
    @Volatile private var dumpApplyFilter = true
    @Volatile private var lastMessageDumpArmed = false
    @Volatile private var crossAppTransferArmed = false
    @Volatile private var pendingChatGPTPayload: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var chatGptCaptureMode: ChatGptCaptureMode? = null
    private var chatGptCaptureDeadline = 0L
    private var chatGptCapturePollCount = 0
    private var chatGptCaptureLastPollReason = "NO_POLL_OBSERVATION"
    private var chatGptCaptureLastChatGptScanReason = "NO_CHATGPT_ROOT_OBSERVED"
    @Volatile private var safetyGateTestArmed = false
    @Volatile private var chatGptDiscoveryTestArmed = false
    private var safetyGateTestDeadline = 0L
    @Volatile private var safetyGateForegroundEventSeen = false
    private var safetyGateWindowId = -1
    private var safetyGateWindowSince = 0L
    private var transferEngine: TransferEngine? = null
    private var chatGptDestinationAdapter: ChatGptDestinationAdapter? = null
    private var chatGptInsertionDiagnostic: ChatGptInsertionDiagnostic? = null

    private enum class ChatGptCaptureMode { TREE, LAST_MESSAGE }

    private val chatGptCapturePoll = object : Runnable {
        override fun run() {
            pollForChatGptCapture()
        }
    }

    private val safetyGatePoll = object : Runnable {
        override fun run() {
            pollChatGptSafetyGate()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        DiagnosticLogger.i(TAG, "Accessibility service connected")
    }

    private fun armDeepSeekToChatGPTTransferInternal(): Boolean {
        if (TransferEngine.DEEPSEEK_PACKAGE !in targetPackages ||
            ChatGptDestinationAdapter.PACKAGE_NAME !in targetPackages
        ) {
            latestCrossAppStatus = "FAILED_SOURCE_OR_CHATGPT_NOT_DETECTED"
            DiagnosticLogger.w(TAG, "Cross-app transfer not armed: DeepSeek and ChatGPT must both be detected")
            return false
        }
        latestExtractedMessage = null
        latestDump = null
        latestCrossAppStatus = "WAITING_FOR_DEEPSEEK_SOURCE"
        dumpArmed = false
        lastMessageDumpArmed = false
        pendingChatGPTPayload = null
        crossAppTransferArmed = true
        DiagnosticLogger.i(TAG, "DeepSeek-to-ChatGPT extraction armed; no message content is logged")
        return true
    }

    private fun armLastMessageDumpInternal(): Boolean {
        if (TransferEngine.DEEPSEEK_PACKAGE !in targetPackages) {
            DiagnosticLogger.w(TAG, "DeepSeek package is not in the detected target list")
            return false
        }
        latestDump = null
        dumpArmed = false
        crossAppTransferArmed = false
        pendingChatGPTPayload = null
        lastMessageDumpArmed = true
        DiagnosticLogger.i(TAG, "Last-message extraction dump armed for DeepSeek")
        return true
    }

    private fun armDump(applyFilter: Boolean): Boolean {
        if (targetPackages.isEmpty()) {
            DiagnosticLogger.w(TAG, "No installed ChatGPT/DeepSeek launcher packages detected")
            return false
        }
        latestDump = null
        lastMessageDumpArmed = false
        crossAppTransferArmed = false
        pendingChatGPTPayload = null
        dumpApplyFilter = applyFilter
        dumpArmed = true
        DiagnosticLogger.i(
            TAG,
            "Tree dump armed; mode=" + (if (applyFilter) "FILTERED" else "UNFILTERED_STRUCTURAL") +
                "; targetPackages=" + targetPackages
        )
        return true
    }

 

    /**
     * User-triggered ChatGPT insertion-only diagnostic. No Send or Stop control is
     * ever activated; cleanup is allowed only for the exact fixed test payload.
     */
    private fun startChatGptInsertionDiagnosticInternal(): Boolean {
        val packageName = configuredChatGptPackage
        if (packageName != ChatGptDestinationAdapter.PACKAGE_NAME || packageName !in targetPackages) {
            latestChatGptInsertionStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            return false
        }
        if (!BuildConfig.DIAGNOSTIC_ONLY || BuildConfig.SEND_ENABLED ||
            transferEngine?.isRunning == true || crossAppTransferArmed ||
            pendingChatGPTPayload != null || chatGptDestinationAdapter?.isRunning == true ||
            chatGptInsertionDiagnostic?.isRunning == true || safetyGateTestArmed ||
            chatGptDiscoveryTestArmed
        ) {
            latestChatGptInsertionStatus = "FAILED_DIAGNOSTIC_CONFIGURATION_OR_OTHER_OPERATION_ACTIVE"
            return false
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            latestChatGptInsertionStatus = "FAILED_CHATGPT_LAUNCH_INTENT_NOT_FOUND"
            return false
        }
        val diagnostic = ChatGptInsertionDiagnostic(this) { result ->
            latestChatGptInsertionStatus = result
            DiagnosticLogger.i(TAG, "ChatGPT insertion diagnostic result=" + result)
            HookerNotifications.postOutcome(this, "ChatGPT insertion diagnostic", result)
            LongToastNotifier.show(this, "Hooker insertion: " + result)
            chatGptInsertionDiagnostic = null
        }
        chatGptInsertionDiagnostic = diagnostic
        latestChatGptInsertionStatus = "LAUNCHING_CHATGPT_FOR_INSERTION_DIAGNOSTIC"
        if (!diagnostic.start()) {
            chatGptInsertionDiagnostic = null
            latestChatGptInsertionStatus = "FAILED_DIAGNOSTIC_START"
            return false
        }
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            DiagnosticLogger.i(TAG, "ChatGPT insertion-only diagnostic launch requested; Send and Stop are never activated")
            true
        } catch (error: Exception) {
            diagnostic.cancel()
            chatGptInsertionDiagnostic = null
            latestChatGptInsertionStatus = "FAILED_CHATGPT_LAUNCH_EXCEPTION"
            DiagnosticLogger.e(TAG, "ChatGPT insertion diagnostic launch failed: " + error.javaClass.simpleName)
            false
        }
    }

    /**
     * Launch ChatGPT and invoke the read-only destination adapter with a fixed,
     * non-user dummy value. The adapter records only its length and performs no
     * text insertion, click, gesture, or submission.
     */
    private fun startChatGptDiscoveryTestInternal(): Boolean {
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank() || packageName !in targetPackages ||
            packageName != ChatGptDestinationAdapter.PACKAGE_NAME
        ) {
            latestChatGptDiscoveryStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            return false
        }
        if (transferEngine?.isRunning == true || crossAppTransferArmed ||
            pendingChatGPTPayload != null || chatGptDestinationAdapter?.isRunning == true ||
            safetyGateTestArmed || chatGptDiscoveryTestArmed
        ) {
            latestChatGptDiscoveryStatus = "FAILED_OTHER_OPERATION_ACTIVE"
            return false
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            latestChatGptDiscoveryStatus = "FAILED_CHATGPT_LAUNCH_INTENT_NOT_FOUND"
            return false
        }

        mainHandler.removeCallbacks(chatGptCapturePoll)
        mainHandler.removeCallbacks(safetyGatePoll)
        chatGptCaptureMode = null
        dumpArmed = false
        lastMessageDumpArmed = false
        chatGptDiscoveryTestArmed = true
        pendingChatGPTPayload = "HOOKER_READ_ONLY_DISCOVERY_DUMMY"
        latestChatGptDiscoveryStatus = "LAUNCHING_CHATGPT"
        DiagnosticLogger.i(TAG, "Isolated ChatGPT read-only discovery armed; DeepSeek extraction bypassed")

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            DiagnosticLogger.i(TAG, "ChatGPT launch requested for isolated read-only discovery test")
            true
        } catch (error: Exception) {
            chatGptDiscoveryTestArmed = false
            pendingChatGPTPayload = null
            latestChatGptDiscoveryStatus =
                "FAILED_CHATGPT_LAUNCH_EXCEPTION:" + (error.message ?: error.javaClass.simpleName)
            DiagnosticLogger.e(TAG, "Isolated ChatGPT discovery launch failed: " + error.javaClass.simpleName)
            false
        }
    }

    /**
     * Arms a bounded poll. Capture when ChatGPT is active and either a visible,
     * focused editable control or a visible known context-limit indicator is found.
     * Focus is a composer-activation proxy, not proof that the software keyboard is open.
     */
    private fun armChatGptSafetyGateTestInternal(): Boolean {
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank() || packageName !in targetPackages) {
            latestChatGptSafetyGateStatus = "FAILED_SAFETY_CHECK:CHATGPT_PACKAGE_NOT_DETECTED"
            return false
        }
        if (transferEngine?.isRunning == true || crossAppTransferArmed || pendingChatGPTPayload != null) {
            latestChatGptSafetyGateStatus = "FAILED_SAFETY_CHECK:OTHER_TRANSFER_ACTIVE"
            return false
        }

        // Resolve the exact package discovered by MainActivity. Do not silently fall
        // back to a hard-coded ChatGPT package or scan Hooker's own window.
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            latestChatGptSafetyGateStatus = "FAILED_SAFETY_CHECK:CHATGPT_LAUNCH_INTENT_NOT_FOUND"
            DiagnosticLogger.e(TAG, "Safety-gate test cannot launch detected ChatGPT package=$packageName")
            return false
        }

        mainHandler.removeCallbacks(chatGptCapturePoll)
        mainHandler.removeCallbacks(safetyGatePoll)
        chatGptCaptureMode = null
        dumpArmed = false
        lastMessageDumpArmed = false
        safetyGateTestArmed = true
        safetyGateTestDeadline = SystemClock.elapsedRealtime() + 60_000L
        safetyGateForegroundEventSeen = false
        safetyGateWindowId = -1
        safetyGateWindowSince = 0L
        latestChatGptSafetyGateStatus = "LAUNCHING_CHATGPT"
        DiagnosticLogger.i(TAG, "Read-only safety-gate test launching detected ChatGPT package=$packageName")

        if (!mainHandler.post(safetyGatePoll)) {
            safetyGateTestArmed = false
            latestChatGptSafetyGateStatus = "FAILED_SAFETY_CHECK:POLL_SCHEDULING_FAILED"
            DiagnosticLogger.e(TAG, "ChatGPT safety-gate poll could not be scheduled")
            return false
        }

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            DiagnosticLogger.i(TAG, "ChatGPT launch intent dispatched; waiting for TYPE_WINDOW_STATE_CHANGED before scanning")
            true
        } catch (error: Exception) {
            finishSafetyGateTest(
                "FAILED_SAFETY_CHECK:CHATGPT_LAUNCH_EXCEPTION:" +
                    (error.message ?: error.javaClass.simpleName)
            )
            false
        }
    }

    private fun pollChatGptSafetyGate() {
        if (!safetyGateTestArmed) return
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank()) {
            finishSafetyGateTest("FAILED_SAFETY_CHECK:CHATGPT_PACKAGE_NOT_DETECTED")
            return
        }
        if (SystemClock.elapsedRealtime() >= safetyGateTestDeadline) {
            finishSafetyGateTest("FAILED_SAFETY_CHECK:TIMEOUT_WAITING_FOR_CHATGPT_WINDOW_STATE_CHANGED")
            return
        }

        val root = rootInActiveWindow
        try {
            // A root belonging to ChatGPT is not sufficient by itself: require the
            // matching TYPE_WINDOW_STATE_CHANGED event observed after this test began.
            if (safetyGateForegroundEventSeen && root?.packageName?.toString() == packageName) {
                val now = SystemClock.elapsedRealtime()
                if (root.windowId != safetyGateWindowId) {
                    safetyGateWindowId = root.windowId
                    safetyGateWindowSince = now
                    DiagnosticLogger.i(TAG, "Safety-gate test confirmed ChatGPT foreground windowId=" + root.windowId + "; waiting for stable window")
                } else if (now - safetyGateWindowSince >= 1_000L) {
                    val activeWindowBounds = findActiveWindowBounds(root.windowId)
                    val result = ChatGptSafetyGate.evaluate(root, activeWindowBounds)
                    result.diagnostics.forEach { detail ->
                        DiagnosticLogger.i(TAG, "Safety-gate evidence: " + detail)
                    }
                    finishSafetyGateTest(
                        result.status.name + ":" + result.reason +
                            ";composerBounds=" + (result.composerBounds?.flattenToString() ?: "none") +
                            ";messageListBounds=" + (result.messageListBounds?.flattenToString() ?: "none") +
                            ";outsideIndicators=" + result.outsideIndicatorCount
                    )
                    return
                }
            } else {
                safetyGateWindowId = -1
                safetyGateWindowSince = 0L
            }
        } finally {
            root?.recycle()
        }

        if (!mainHandler.postDelayed(safetyGatePoll, 500L)) {
            finishSafetyGateTest("FAILED_SAFETY_CHECK:POLL_SCHEDULING_FAILED")
        }
    }


    /**
     * Return bounds for the exact active accessibility window containing root.
     * Every AccessibilityWindowInfo returned by windows is recycled.
     */
    private fun findActiveWindowBounds(windowId: Int): android.graphics.Rect? {
        var match: android.graphics.Rect? = null
        try {
            for (window in windows) {
                try {
                    if (window.id == windowId) {
                        match = android.graphics.Rect().also(window::getBoundsInScreen)
                    }
                } finally {
                    window.recycle()
                }
            }
        } catch (error: Exception) {
            DiagnosticLogger.w(
                TAG,
                "Unable to inspect active accessibility window bounds: " +
                    error.javaClass.simpleName
            )
            return null
        }
        return match
    }

    private fun finishSafetyGateTest(result: String) {
        safetyGateTestArmed = false
        safetyGateForegroundEventSeen = false
        mainHandler.removeCallbacks(safetyGatePoll)
        latestChatGptSafetyGateStatus = result
        DiagnosticLogger.i(TAG, "ChatGPT safety-gate result=" + result)
        HookerNotifications.postOutcome(this, "ChatGPT safety gate", result)
        LongToastNotifier.show(this, "Hooker safety gate: " + result)
    }

    private fun armChatGptCaptureInternal(lastMessageOnly: Boolean): Boolean {
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank() || packageName !in targetPackages) {
            latestChatGptCaptureStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            DiagnosticLogger.w(TAG, "ChatGPT diagnostic not armed: launcher package was not identified")
            return false
        }

        mainHandler.removeCallbacks(chatGptCapturePoll)
        latestDump = null
        chatGptCaptureMode = if (lastMessageOnly) ChatGptCaptureMode.LAST_MESSAGE else ChatGptCaptureMode.TREE
        chatGptCaptureDeadline = SystemClock.elapsedRealtime() + 60_000L
        chatGptCapturePollCount = 0
        chatGptCaptureLastPollReason = "NO_POLL_OBSERVATION"
        chatGptCaptureLastChatGptScanReason = "NO_CHATGPT_ROOT_OBSERVED"
        latestChatGptCaptureStatus = "ARMED_WAITING_FOR_COMPOSER_OR_CONTEXT_INDICATOR"
        DiagnosticLogger.i(TAG, "ChatGPT diagnostic armed for package=" + packageName + "; polling every 500ms for up to 60s")
        if (!mainHandler.post(chatGptCapturePoll)) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_POLL_SCHEDULING"
            DiagnosticLogger.e(TAG, "ChatGPT diagnostic poll could not be scheduled")
            return false
        }
        return true
    }

    private fun pollForChatGptCapture() {
        val mode = chatGptCaptureMode ?: return
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank()) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            chatGptCaptureLastPollReason = "CHATGPT_PACKAGE_UNAVAILABLE"
            DiagnosticLogger.e(TAG, "ChatGPT capture poll stopped; TIMEOUT_REASON=CHATGPT_PACKAGE_UNAVAILABLE")
            return
        }

        if (SystemClock.elapsedRealtime() >= chatGptCaptureDeadline) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_TIMEOUT_WAITING_FOR_COMPOSER_OR_CONTEXT_INDICATOR"
            DiagnosticLogger.w(
                TAG,
                "ChatGPT diagnostic polling timed out" +
                    "; TIMEOUT_REASON=" + chatGptCaptureLastPollReason +
                    "; LAST_CHATGPT_SCAN_REASON=" + chatGptCaptureLastChatGptScanReason +
                    "; pollCount=" + chatGptCapturePollCount
            )
            HookerNotifications.postOutcome(this, "ChatGPT capture", "FAILED_TIMEOUT_WAITING_FOR_COMPOSER_OR_CONTEXT_INDICATOR")
            LongToastNotifier.show(this, "Hooker: ChatGPT capture timed out")
            return
        }

        var capturedRoot: AccessibilityNodeInfo? = null
        var scanResult: ContextLimitIndicatorScanner.Result? = null
        var activePackage = "<null>"
        var pollReason = "NULL_ROOT"
        val root = rootInActiveWindow
        try {
            if (root != null) {
                activePackage = root.packageName?.toString() ?: "<null-package>"
                if (activePackage != packageName) {
                    pollReason = "WRONG_PACKAGE"
                } else {
                    scanResult = ContextLimitIndicatorScanner.scan(root)
                    val result = scanResult
                    chatGptCaptureLastChatGptScanReason = when {
                        result?.hasFocusedVisibleEditable == true -> "FOCUSED_VISIBLE_EDITABLE_FOUND"
                        result?.hasIndicator == true -> "CONTEXT_INDICATOR_FOUND"
                        result?.truncated == true -> "SCAN_TRUNCATED_NO_MATCH"
                        else -> "NO_FOCUSED_EDITABLE_OR_CONTEXT_INDICATOR"
                    }
                    pollReason = chatGptCaptureLastChatGptScanReason
                    // Capture either when the composer is focused/visible, or when a known
                    // context-limit banner is visible. The latter works even with no focus.
                    if (result?.hasFocusedVisibleEditable == true || result?.hasIndicator == true) {
                        capturedRoot = AccessibilityNodeInfo.obtain(root)
                        pollReason = "CAPTURE_READY"
                    }
                }
            }
        } finally {
            root?.recycle()
        }

        if (capturedRoot != null) {
            chatGptCaptureLastPollReason = "CAPTURE_READY"
            DiagnosticLogger.i(
                TAG,
                "ChatGPT capture poll ready; pollCount=" + chatGptCapturePollCount +
                    "; TIMEOUT_REASON=CAPTURE_READY" +
                    "; LAST_CHATGPT_SCAN_REASON=" + chatGptCaptureLastChatGptScanReason +
                    "; activePackage=" + activePackage
            )
            try {
                val contextScan = scanResult
                val contextLimitDetected = contextScan?.hasIndicator == true
                // A context-limit capture is structural only. Do not collect chat text
                // from LastMessageDumper when the reason for capture is a warning banner.
                val dump = if (mode == ChatGptCaptureMode.LAST_MESSAGE && !contextLimitDetected) {
                    LastMessageDumper.dump(packageName, capturedRoot, packageName, "chat_message_list")
                        ?: buildString {
                            appendLine("CHATGPT_MESSAGE_LIST_NOT_FOUND")
                            appendLine("The assumed chat_message_list ID was not exposed.")
                            appendLine("The following structural tree contains no raw node text.")
                            append(AccessibilityTreeDumper.dump(packageName, capturedRoot))
                        }
                } else {
                    AccessibilityTreeDumper.dump(packageName, capturedRoot)
                }
                val contextReport = contextScan?.report ?: "CONTEXT_LIMIT_SCAN unavailable"
                latestDump = dump + "\n\n" + contextReport
                latestChatGptCaptureStatus = when {
                    contextLimitDetected -> "CAPTURED_CONTEXT_LIMIT_INDICATOR"
                    contextScan?.truncated == true -> "CAPTURED_SCAN_TRUNCATED"
                    mode == ChatGptCaptureMode.LAST_MESSAGE &&
                        dump.startsWith("CHATGPT_MESSAGE_LIST_NOT_FOUND") ->
                        "CAPTURED_TREE_MESSAGE_CONTAINER_UNKNOWN"
                    else -> "CAPTURED"
                }
                chatGptCaptureMode = null
                DiagnosticLogger.i(
                    TAG,
                    "ChatGPT diagnostic captured; mode=" + mode +
                        "; contextLimit=" + contextLimitDetected +
                        "; scanTruncated=" + (contextScan?.truncated == true) +
                        "; chars=" + dump.length
                )
                HookerNotifications.postOutcome(this, "ChatGPT capture", latestChatGptCaptureStatus ?: "CAPTURED")
                LongToastNotifier.show(this, "Hooker: ChatGPT diagnostic captured")
                return
            } finally {
                capturedRoot.recycle()
            }
        }

        chatGptCapturePollCount++
        chatGptCaptureLastPollReason = pollReason
        DiagnosticLogger.i(
            TAG,
            "ChatGPT capture poll=" + chatGptCapturePollCount +
                " TIMEOUT_REASON=" + pollReason +
                " activePackage=" + activePackage +
                " scanTruncated=" + (scanResult?.truncated ?: false)
        )

        if (!mainHandler.postDelayed(chatGptCapturePoll, 500L)) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_POLL_SCHEDULING"
            chatGptCaptureLastPollReason = "POLL_SCHEDULING_FAILED"
            DiagnosticLogger.e(TAG, "ChatGPT capture poll scheduling failed; TIMEOUT_REASON=POLL_SCHEDULING_FAILED")
            HookerNotifications.postOutcome(this, "ChatGPT capture", "FAILED_POLL_SCHEDULING")
        }
    }

    private fun startDeepSeekTestInternal(): Boolean {
        if (!BuildConfig.SEND_ENABLED || BuildConfig.DIAGNOSTIC_ONLY) {
            latestTransferStatus = "FAILED_SEND_DISABLED"
            DiagnosticLogger.w(TAG, "DeepSeek send test blocked by build safety flags")
            return false
        }
        if (transferEngine?.isRunning == true) {
            latestTransferStatus = "FAILED_TRANSFER_ALREADY_RUNNING"
            return false
        }
        latestTransferStatus = "RUNNING"
        val engine = TransferEngine(this) { result ->
            latestTransferStatus = result
            DiagnosticLogger.i(TAG, "DeepSeek transfer result=" + result)
            HookerNotifications.postOutcome(this, "DeepSeek test", result)
            LongToastNotifier.show(this, "Hooker: " + result)
            transferEngine = null
        }
        transferEngine = engine
        val started = engine.start(TransferEngine.TEST_PAYLOAD)
        if (!started && latestTransferStatus == "RUNNING") {
            latestTransferStatus = "FAILED_START"
            transferEngine = null
        }
        return started
    }

    private fun captureAndLaunchChatGPT(root: AccessibilityNodeInfo) {
        val extracted = ExtractionEngine.extractLatestAssistantMessage(root)
        if (extracted.isNullOrBlank()) {
            DiagnosticLogger.w(TAG, "Extraction pending: no text-bearing message child found")
            return
        }

        crossAppTransferArmed = false
        latestExtractedMessage = extracted
        latestCrossAppStatus = "SOURCE_EXTRACTED_LAUNCHING_CHATGPT"
        pendingChatGPTPayload = extracted
        DiagnosticLogger.i(TAG, "Latest DeepSeek message extracted; chars=" + extracted.length + "; content omitted from logs")

        val launchIntent = packageManager.getLaunchIntentForPackage(ChatGptDestinationAdapter.PACKAGE_NAME)
        if (launchIntent == null) {
            pendingChatGPTPayload = null
            latestCrossAppStatus = "FAILED_CHATGPT_LAUNCH_INTENT_NOT_FOUND"
            DiagnosticLogger.w(TAG, "ChatGPT launch intent unavailable; extracted source remains available to copy")
            return
        }

        try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            latestCrossAppStatus = "WAITING_FOR_CHATGPT_FOREGROUND"
            DiagnosticLogger.i(TAG, "ChatGPT launch requested after source extraction")
        } catch (error: Exception) {
            pendingChatGPTPayload = null
            latestCrossAppStatus = "FAILED_CHATGPT_LAUNCH_EXCEPTION"
            DiagnosticLogger.e(TAG, "ChatGPT launch failed: " + (error.message ?: error.javaClass.simpleName))
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString() ?: return

        // The test scan is gated by a real foreground transition event from the
        // discovered ChatGPT package, not merely by Hooker's current root window.
        if (safetyGateTestArmed &&
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            packageName == configuredChatGptPackage
        ) {
            safetyGateForegroundEventSeen = true
            safetyGateWindowId = -1
            safetyGateWindowSince = 0L
            DiagnosticLogger.i(
                TAG,
                "Safety-gate test received TYPE_WINDOW_STATE_CHANGED from ChatGPT package=$packageName windowId=" +
                    event.windowId
            )
        }

        if (packageName == TransferEngine.DEEPSEEK_PACKAGE && transferEngine?.isRunning == true) {
            val root = rootInActiveWindow
            try {
                transferEngine?.onAccessibilityEvent(event, root)
            } finally {
                root?.recycle()
            }
            return
        }

        if (crossAppTransferArmed && packageName == TransferEngine.DEEPSEEK_PACKAGE) {
            if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
            val root = rootInActiveWindow
            try {
                if (root?.packageName?.toString() == TransferEngine.DEEPSEEK_PACKAGE) {
                    captureAndLaunchChatGPT(root)
                }
            } finally {
                root?.recycle()
            }
            return
        }

        if (pendingChatGPTPayload != null &&
            packageName == ChatGptDestinationAdapter.PACKAGE_NAME
        ) {
            if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
            val root = rootInActiveWindow
            try {
                if (root?.packageName?.toString() != ChatGptDestinationAdapter.PACKAGE_NAME) return
                var adapter = chatGptDestinationAdapter
                if (adapter == null) {
                    adapter = ChatGptDestinationAdapter(this) { result ->
                        pendingChatGPTPayload = null
                        chatGptDestinationAdapter = null
                        if (chatGptDiscoveryTestArmed) {
                            chatGptDiscoveryTestArmed = false
                            latestChatGptDiscoveryStatus = result
                            DiagnosticLogger.i(TAG, "Isolated ChatGPT discovery result=$result")
                            HookerNotifications.postOutcome(this, "ChatGPT discovery", result)
                            LongToastNotifier.show(this, "Hooker discovery: " + result)
                        } else {
                            latestCrossAppStatus = result
                            DiagnosticLogger.i(TAG, "Cross-app transfer result=$result")
                            HookerNotifications.postOutcome(this, "Cross-app transfer", result)
                            LongToastNotifier.show(this, "Hooker: " + result)
                        }
                    }
                    chatGptDestinationAdapter = adapter
                }
                if (!adapter.isRunning) {
                    adapter.start(pendingChatGPTPayload.orEmpty())
                }
            } finally {
                root?.recycle()
            }
            return
        }

        if (lastMessageDumpArmed && packageName == TransferEngine.DEEPSEEK_PACKAGE) {
            if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return

            val root = rootInActiveWindow
            try {
                val captured = LastMessageDumper.dump(packageName, root)
                if (captured != null) {
                    latestDump = captured
                    lastMessageDumpArmed = false
                    DiagnosticLogger.i(TAG, "Last-message extraction dump captured; chars=" + captured.length)
                } else {
                    DiagnosticLogger.w(TAG, "Last-message dump waiting: unique visible chat_message_list not available yet")
                }
            } finally {
                root?.recycle()
            }
            return
        }

        if (!dumpArmed || packageName !in targetPackages) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return

        val root = rootInActiveWindow
        try {
            val rootPackage = root?.packageName?.toString()
            if (rootPackage != packageName) {
                DiagnosticLogger.w(
                    TAG,
                    "Tree dump deferred: eventPackage=" + packageName +
                        "; activeRootPackage=" + (rootPackage ?: "<null>")
                )
                return
            }

            val applyFilter = dumpApplyFilter
            dumpArmed = false
            latestDump = AccessibilityTreeDumper.dump(
                packageName,
                root,
                applyFilter = applyFilter
            )
            DiagnosticLogger.i(
                TAG,
                "Diagnostic tree captured; mode=" +
                    (if (applyFilter) "FILTERED" else "UNFILTERED_STRUCTURAL") +
                    "; chars=" + (latestDump?.length ?: 0)
            )
        } finally {
            root?.recycle()
        }
    }

    override fun onInterrupt() {
        chatGptCaptureMode = null
        safetyGateTestArmed = false
        chatGptDiscoveryTestArmed = false
        safetyGateForegroundEventSeen = false
        mainHandler.removeCallbacks(safetyGatePoll)
        mainHandler.removeCallbacks(chatGptCapturePoll)
        transferEngine?.cancel()
        chatGptDestinationAdapter?.cancel()
        chatGptDestinationAdapter = null
        chatGptInsertionDiagnostic?.cancel()
        chatGptInsertionDiagnostic = null
        pendingChatGPTPayload = null
        DiagnosticLogger.w(TAG, "Accessibility service interrupted; pending ChatGPT work cancelled")
    }

    override fun onDestroy() {
        dumpArmed = false
        lastMessageDumpArmed = false
        crossAppTransferArmed = false
        chatGptCaptureMode = null
        safetyGateTestArmed = false
        chatGptDiscoveryTestArmed = false
        mainHandler.removeCallbacks(safetyGatePoll)
        mainHandler.removeCallbacks(chatGptCapturePoll)
        pendingChatGPTPayload = null
        transferEngine?.shutdown()
        transferEngine = null
        chatGptDestinationAdapter?.shutdown()
        chatGptDestinationAdapter = null
        chatGptInsertionDiagnostic?.shutdown()
        chatGptInsertionDiagnostic = null
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
