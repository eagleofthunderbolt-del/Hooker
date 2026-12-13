package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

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
        private var latestExtractedAtElapsedRealtime: Long = 0L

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

        @Volatile
        var latestChatGptSendTestStatus: String? = null
            private set

        @Volatile
        var latestBackgroundChatGptInspectionStatus: String? = null
            private set

        fun startBackgroundChatGptInspection(): Boolean {
            val service = activeService
            if (service == null) {
                latestBackgroundChatGptInspectionStatus = "FAILED_SERVICE_DISCONNECTED"
                return false
            }
            return service.startBackgroundChatGptInspectionInternal()
        }

        fun startChatGptSendTest(): Boolean {
            val service = activeService
            if (service == null) {
                latestChatGptSendTestStatus = "FAILED_SERVICE_DISCONNECTED"
                return false
            }
            return service.startChatGptSendTestInternal()
        }

        @Volatile
        var latestAutomationLoopStatus: String? = null
            private set

        fun runAutomationLoop(): Boolean {
            val service = activeService
            if (service == null) {
                latestAutomationLoopStatus = "FAILED_SERVICE_DISCONNECTED"
                return false
            }
            return service.runAutomationLoopInternal()
        }

        fun stopAutomationLoop(): Boolean {
            val service = activeService ?: return false
            service.stopAutomationLoopInternal()
            return true
        }

        fun configureTargetPackages(packages: Set<String>, chatGptPackage: String?) {
            targetPackages = packages.toSet()
            configuredChatGptPackage = chatGptPackage
        }

        fun armChatGptTreeDump(targetText: String = "Test123"): Boolean =
            activeService?.armChatGptCaptureInternal(targetText) ?: false

        fun armChatGptLastMessagesStructureDump(): Boolean =
            activeService?.armChatGptCaptureInternal("STRUCTURE_ONLY", ChatGptCaptureMode.LAST_MESSAGES_STRUCTURE) ?: false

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

        fun armTreeDump(): Boolean = activeService?.armDump() ?: false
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
    @Volatile private var lastMessageDumpArmed = false
    @Volatile private var crossAppTransferArmed = false
    @Volatile private var pendingChatGPTPayload: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var chatGptCaptureMode: ChatGptCaptureMode? = null
    private var chatGptCaptureDeadline = 0L
    private var chatGptCapturePollCount = 0
    private var chatGptCaptureLastPollReason = "NO_POLL_OBSERVATION"
    private var chatGptCaptureLastChatGptScanReason = "NO_CHATGPT_ROOT_OBSERVED"
    private var chatGptCaptureTargetText = "Test123"
    private val diagnosticExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Hooker-ReadOnly-Diagnostics").apply { isDaemon = true }
    }
    private val diagnosticGeneration = AtomicInteger(0)
    @Volatile private var captureScanInProgress = false
    @Volatile private var diagnosticWorkerThread: Thread? = null
    @Volatile private var activeDiagnosticGeneration = -1
    @Volatile private var safetyGateTestArmed = false
    @Volatile private var chatGptDiscoveryTestArmed = false
    private var safetyGateTestDeadline = 0L
    @Volatile private var safetyGateForegroundEventSeen = false
    private var safetyGateWindowId = -1
    private var safetyGateWindowSince = 0L
    private var transferEngine: TransferEngine? = null
    private var automationCoordinator: HookerAutomationLoop.Coordinator? = null
    private var chatGptDestinationAdapter: ChatGptDestinationAdapter? = null
    private var chatGptInsertionDiagnostic: ChatGptInsertionDiagnostic? = null
    private var chatGptSendTestAdapter: ChatGptAdapter? = null
    private var chatGptSendTestPoll: Runnable? = null
    private var chatGptSendTestVerifyDeadlineAt = 0L
    private var chatGptSendTestPositiveObservations = 0
    private var chatGptSendTestLastVerifyReason = "NOT_STARTED"
    @Volatile private var backgroundChatGptInspectionArmed = false
    private var backgroundChatGptInspectionDeadline = 0L
    private var backgroundChatGptInspectionPollInProgress = false
    private val backgroundChatGptInspectionPoll = object : Runnable {
        override fun run() { pollBackgroundChatGptInspection() }
    }
    private val backgroundInspectionForegroundSession = BackgroundInspectionForegroundSession()
    private val automaticBackgroundInspectionArm = object : Runnable {
        override fun run() {
            if (!backgroundInspectionForegroundSession.isHookerForeground() ||
                backgroundChatGptInspectionArmed
            ) return
            startBackgroundChatGptInspectionInternal(automatic = true)
        }
    }

    private enum class ChatGptCaptureMode { TREE, LAST_MESSAGES_STRUCTURE }

    private data class ChatGptTreeInspection(
        val ready: Boolean,
        val contextLimitDetected: Boolean,
        val scanTruncated: Boolean,
        val dump: String?,
        val contextReport: String,
        val probeReport: String?,
        val probeStatus: String?,
        val failureReason: String
    )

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
        if (backgroundChatGptInspectionArmed) {
            latestCrossAppStatus = "FAILED_BACKGROUND_INSPECTION_ACTIVE"
            return false
        }
        if (TransferEngine.DEEPSEEK_PACKAGE !in targetPackages ||
            ChatGptDestinationAdapter.PACKAGE_NAME !in targetPackages
        ) {
            latestCrossAppStatus = "FAILED_SOURCE_OR_CHATGPT_NOT_DETECTED"
            DiagnosticLogger.w(TAG, "Cross-app transfer not armed: DeepSeek and ChatGPT must both be detected")
            return false
        }
        latestExtractedMessage = null
        latestExtractedAtElapsedRealtime = 0L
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

    private fun armDump(): Boolean {
        if (targetPackages.isEmpty()) {
            DiagnosticLogger.w(TAG, "No installed ChatGPT/DeepSeek launcher packages detected")
            return false
        }
        latestDump = null
        lastMessageDumpArmed = false
        crossAppTransferArmed = false
        pendingChatGPTPayload = null
        dumpArmed = true
        DiagnosticLogger.i(TAG, "Tree dump armed; mode=UNFILTERED_STRUCTURAL; targetPackages=" + targetPackages)
        return true
    }

 

    /** Passive inspection only: no app launch, focus change, insertion, or Send. */
    private fun startBackgroundChatGptInspectionInternal(automatic: Boolean = false): Boolean {
        val packageName = configuredChatGptPackage
        if (packageName != ChatGptDestinationAdapter.PACKAGE_NAME || packageName !in targetPackages) {
            latestBackgroundChatGptInspectionStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"; return false
        }
        if (backgroundChatGptInspectionArmed || transferEngine?.isRunning == true ||
            automationCoordinator != null || chatGptDestinationAdapter?.isRunning == true ||
            chatGptInsertionDiagnostic?.isRunning == true || chatGptSendTestAdapter != null ||
            safetyGateTestArmed || chatGptDiscoveryTestArmed || chatGptCaptureMode != null ||
            crossAppTransferArmed || pendingChatGPTPayload != null || captureScanInProgress) {
            latestBackgroundChatGptInspectionStatus = "FAILED_OTHER_OPERATION_ACTIVE"; return false
        }
        latestDump = null
        backgroundChatGptInspectionArmed = true
        backgroundChatGptInspectionPollInProgress = false
        backgroundChatGptInspectionDeadline = SystemClock.elapsedRealtime() + 20_000L
        latestBackgroundChatGptInspectionStatus = if (automatic) {
            "AUTO_ARMED_WAITING_FOR_INACTIVE_CHATGPT_WINDOW"
        } else {
            "ARMED_WAITING_FOR_HOOKER_FOREGROUND_AND_INACTIVE_CHATGPT_WINDOW"
        }
        DiagnosticLogger.i(TAG, "Passive background ChatGPT inspection armed; automatic=" + automatic +
            "; no app activation, insertion, or send")
        if (!mainHandler.post(backgroundChatGptInspectionPoll)) {
            backgroundChatGptInspectionArmed = false
            latestBackgroundChatGptInspectionStatus = "FAILED_POLL_SCHEDULING"; return false
        }
        return true
    }

    private fun pollBackgroundChatGptInspection() {
        if (!backgroundChatGptInspectionArmed || backgroundChatGptInspectionPollInProgress) return
        if (SystemClock.elapsedRealtime() >= backgroundChatGptInspectionDeadline) {
            finishBackgroundChatGptInspection("FAILED_TIMEOUT_NO_INACTIVE_CHATGPT_WINDOW"); return
        }
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank()) { finishBackgroundChatGptInspection("FAILED_CHATGPT_PACKAGE_NOT_DETECTED"); return }
        val resolution = BackgroundChatGptWindowResolver.resolve(this, packageName)
        val root = resolution.root
        if (root == null) {
            latestBackgroundChatGptInspectionStatus = "WAITING:" + resolution.status
            if (!mainHandler.postDelayed(backgroundChatGptInspectionPoll, 500L)) finishBackgroundChatGptInspection("FAILED_POLL_SCHEDULING")
            return
        }
        val capturedWindowId = resolution.windowId
        val capturedBounds = resolution.bounds ?: Rect()
        if (capturedBounds.isEmpty) { root.recycle(); finishBackgroundChatGptInspection("FAILED_TARGET_WINDOW_BOUNDS_UNAVAILABLE"); return }
        backgroundChatGptInspectionPollInProgress = true
        val ownedRoot = AccessibilityNodeInfo.obtain(root)
        root.recycle()
        try {
            diagnosticExecutor.execute {
                val report = try {
                    LastMessageDumper.dumpStructure(
                        packageName, ownedRoot, packageName,
                        windowActive = resolution.isActive,
                        windowFocused = resolution.isFocused
                    )
                } catch (error: Exception) {
                    DiagnosticLogger.e(TAG, "Background structure inspection exception=" + error.javaClass.simpleName); null
                } finally { ownedRoot.recycle() }
                mainHandler.post {
                    backgroundChatGptInspectionPollInProgress = false
                    if (!backgroundChatGptInspectionArmed) return@post
                    val verification = BackgroundChatGptWindowResolver.resolve(this, packageName)
                    val verifiedRoot = verification.root
                    val sameWindow = verification.status == "FOUND_INACTIVE_CHATGPT_WINDOW" &&
                        verification.windowId == capturedWindowId &&
                        verification.bounds == capturedBounds &&
                        verification.isActive == false
                    verifiedRoot?.recycle()
                    if (!sameWindow) { finishBackgroundChatGptInspection("FAILED_BACKGROUND_WINDOW_CHANGED:" + verification.status); return@post }
                    if (report.isNullOrBlank()) { finishBackgroundChatGptInspection("FAILED_STRUCTURE_CAPTURE_UNAVAILABLE"); return@post }
                    latestDump = report + "\n\ninspectionMode=BACKGROUND_INACTIVE_SPLIT_SCREEN" +
                        "\nhookerForegroundVerified=true" + "\nchatGptWindowId=" + capturedWindowId +
                        "\nchatGptWindowBounds=" + capturedBounds.flattenToString() +
                        "\nappActivation=NOT_REQUESTED" + "\ntextInsertion=NOT_PERFORMED" + "\nsend=NOT_PERFORMED"
                    finishBackgroundChatGptInspection("CAPTURED_BACKGROUND_INACTIVE_WINDOW_STRUCTURE_ONLY")
                }
            }
        } catch (error: Exception) {
            ownedRoot.recycle(); backgroundChatGptInspectionPollInProgress = false
            finishBackgroundChatGptInspection("FAILED_WORKER_SUBMISSION:" + error.javaClass.simpleName)
        }
    }

    private fun finishBackgroundChatGptInspection(result: String) {
        backgroundChatGptInspectionArmed = false
        backgroundChatGptInspectionPollInProgress = false
        mainHandler.removeCallbacks(backgroundChatGptInspectionPoll)
        latestBackgroundChatGptInspectionStatus = result
        DiagnosticLogger.i(TAG, "Background ChatGPT inspection finished result=" + result)
        HookerNotifications.postOutcome(this, "Background ChatGPT inspection", result)
        LongToastNotifier.show(this, "Hooker background inspection: " + result)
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
        // This diagnostic only inserts and clears its own exact test draft; it never sends.
        if (transferEngine?.isRunning == true || crossAppTransferArmed ||
            pendingChatGPTPayload != null || chatGptDestinationAdapter?.isRunning == true ||
            chatGptInsertionDiagnostic?.isRunning == true || safetyGateTestArmed ||
            chatGptDiscoveryTestArmed || backgroundChatGptInspectionArmed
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
     * Explicit, one-shot test send into the currently visible ChatGPT conversation.
     * The user must confirm in MainActivity. Uncertain delivery is reported and never retried.
     */
    private fun startChatGptSendTestInternal(): Boolean {
        val packageName = configuredChatGptPackage
        if (packageName != ChatGptDestinationAdapter.PACKAGE_NAME || packageName !in targetPackages) {
            latestChatGptSendTestStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            return false
        }
        if (!BuildConfig.SEND_ENABLED || BuildConfig.DIAGNOSTIC_ONLY ||
            automationCoordinator != null || transferEngine?.isRunning == true ||
            chatGptDestinationAdapter?.isRunning == true ||
            chatGptInsertionDiagnostic?.isRunning == true ||
            chatGptSendTestAdapter != null || safetyGateTestArmed ||
            chatGptDiscoveryTestArmed || chatGptCaptureMode != null ||
            crossAppTransferArmed || pendingChatGPTPayload != null ||
            backgroundChatGptInspectionArmed
        ) {
            latestChatGptSendTestStatus = "FAILED_SEND_TEST_DISABLED_OR_OTHER_OPERATION_ACTIVE"
            return false
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            latestChatGptSendTestStatus = "FAILED_CHATGPT_LAUNCH_INTENT_NOT_FOUND"
            return false
        }
        val adapter = ChatGptAdapter(this)
        chatGptSendTestAdapter = adapter
        latestChatGptSendTestStatus = "LAUNCHING_CHATGPT_FOR_ONE_SHOT_SEND_TEST"
        val payload = "HOOKER_SEND_TEST_${SystemClock.elapsedRealtime()}"
        val runId = "chatgpt-send-test-${SystemClock.elapsedRealtime()}"
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            val send = Runnable {
                chatGptSendTestPoll = null
                if (chatGptSendTestAdapter !== adapter) return@Runnable
                latestChatGptSendTestStatus = "PREPARING_AND_DISPATCHING_ONE_SEND_ATTEMPT"
                adapter.injectAndSend(payload, runId) { attemptResult ->
                    when (attemptResult) {
                        is AdapterResult.Ready -> {
                            latestChatGptSendTestStatus = "ANDROID_SEND_GESTURE_COMPLETED_VERIFYING_UI"
                            beginChatGptSendTestVerification(adapter, attemptResult.value)
                        }
                        is AdapterResult.Failed ->
                            finishChatGptSendTest(adapter, "SEND_NOT_ATTEMPTED:" + attemptResult.reason)
                        is AdapterResult.Unknown ->
                            finishChatGptSendTest(adapter, "SEND_OUTCOME_UNKNOWN_NO_RETRY:" + attemptResult.reason)
                    }
                }
            }
            chatGptSendTestPoll = send
            mainHandler.postDelayed(send, 1_500L)
            DiagnosticLogger.w(TAG, "User-confirmed one-shot ChatGPT send test armed; payloadChars=" + payload.length)
            true
        } catch (error: Exception) {
            finishChatGptSendTest(adapter, "FAILED_CHATGPT_LAUNCH_EXCEPTION:" + error.javaClass.simpleName)
            false
        }
    }


    /**
     * A completed Android gesture proves only that the tap gesture ran. Poll the
     * destination UI for bounded, repeated evidence; never retry the submission.
     * Even a cleared composer plus exact visible text does not prove outgoing
     * message ownership or backend delivery.
     */
    private fun beginChatGptSendTestVerification(
        adapter: ChatGptAdapter,
        attempt: SubmissionAttempt
    ) {
        chatGptSendTestVerifyDeadlineAt = SystemClock.elapsedRealtime() + 6_000L
        chatGptSendTestPositiveObservations = 0
        chatGptSendTestLastVerifyReason = "NO_POST_SEND_OBSERVATION"
        pollChatGptSendTestVerification(adapter, attempt)
    }

    private fun pollChatGptSendTestVerification(
        adapter: ChatGptAdapter,
        attempt: SubmissionAttempt
    ) {
        if (chatGptSendTestAdapter !== adapter) return
        if (SystemClock.elapsedRealtime() >= chatGptSendTestVerifyDeadlineAt) {
            val result = if (chatGptSendTestPositiveObservations == 1) {
                "SEND_GESTURE_COMPLETED_ONE_POSITIVE_UI_OBSERVATION_STABILITY_NOT_CONFIRMED_OUTGOING_OWNERSHIP_UNVERIFIED"
            } else {
                "SEND_GESTURE_COMPLETED_UI_VERIFICATION_TIMED_OUT_DELIVERY_UNCERTAIN:" +
                    chatGptSendTestLastVerifyReason
            }
            finishChatGptSendTest(adapter, result)
            return
        }

        when (val evidence = adapter.verifyUiAcceptance(attempt)) {
            is AdapterResult.Ready -> {
                if (evidence.value.composerEmpty && evidence.value.exactPayloadVisible) {
                    chatGptSendTestPositiveObservations++
                    chatGptSendTestLastVerifyReason = "COMPOSER_EMPTY_AND_EXACT_PAYLOAD_VISIBLE"
                    if (chatGptSendTestPositiveObservations >= 2) {
                        finishChatGptSendTest(
                            adapter,
                            "SEND_GESTURE_COMPLETED_TWO_STABLE_UI_OBSERVATIONS_COMPOSER_CLEARED_EXACT_PAYLOAD_VISIBLE_OUTGOING_OWNERSHIP_UNVERIFIED_BACKEND_UNCONFIRMED"
                        )
                        return
                    }
                } else {
                    chatGptSendTestPositiveObservations = 0
                    chatGptSendTestLastVerifyReason = if (evidence.value.composerEmpty) {
                        "COMPOSER_EMPTY_PAYLOAD_NOT_REOBSERVED"
                    } else {
                        "COMPOSER_NOT_EMPTY"
                    }
                }
            }
            is AdapterResult.Failed -> {
                finishChatGptSendTest(adapter, "SEND_GESTURE_COMPLETED_UI_VERIFY_FAILED:" + evidence.reason)
                return
            }
            is AdapterResult.Unknown -> {
                chatGptSendTestPositiveObservations = 0
                chatGptSendTestLastVerifyReason = evidence.reason
            }
        }

        val next = Runnable {
            chatGptSendTestPoll = null
            pollChatGptSendTestVerification(adapter, attempt)
        }
        chatGptSendTestPoll = next
        if (!mainHandler.postDelayed(next, 500L)) {
            finishChatGptSendTest(adapter, "SEND_GESTURE_COMPLETED_UI_VERIFY_POLL_SCHEDULING_FAILED")
        }
    }

    private fun finishChatGptSendTest(adapter: ChatGptAdapter, result: String) {
        if (chatGptSendTestAdapter !== adapter) return
        chatGptSendTestPoll?.let(mainHandler::removeCallbacks)
        chatGptSendTestPoll = null
        adapter.cancel()
        chatGptSendTestAdapter = null
        latestChatGptSendTestStatus = result
        DiagnosticLogger.i(TAG, "ChatGPT one-shot send test finished result=" + result)
        HookerNotifications.postOutcome(this, "ChatGPT one-shot send test", result)
        LongToastNotifier.show(this, "Hooker ChatGPT send test: " + result)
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
            safetyGateTestArmed || chatGptDiscoveryTestArmed || backgroundChatGptInspectionArmed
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
        if (transferEngine?.isRunning == true || crossAppTransferArmed ||
            pendingChatGPTPayload != null || backgroundChatGptInspectionArmed) {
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

    private fun armChatGptCaptureInternal(
        targetText: String,
        mode: ChatGptCaptureMode = ChatGptCaptureMode.TREE
    ): Boolean {
        val packageName = configuredChatGptPackage
        if (mode == ChatGptCaptureMode.TREE && (targetText.isBlank() || targetText.length > 256)) {
            latestChatGptCaptureStatus = "FAILED_INVALID_PROBE_TARGET"
            DiagnosticLogger.w(TAG, "ChatGPT diagnostic not armed: probe target must contain 1..256 characters")
            return false
        }
        if (packageName.isNullOrBlank() || packageName !in targetPackages || packageName == "com.hooker") {
            latestChatGptCaptureStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            DiagnosticLogger.w(TAG, "ChatGPT diagnostic not armed: valid external ChatGPT package was not identified")
            return false
        }

        cancelDiagnosticScan("CHATGPT_CAPTURE_REARMED")
        mainHandler.removeCallbacks(chatGptCapturePoll)
        latestDump = null
        chatGptCaptureTargetText = targetText
        chatGptCaptureMode = mode
        chatGptCaptureDeadline = SystemClock.elapsedRealtime() + 60_000L
        chatGptCapturePollCount = 0
        chatGptCaptureLastPollReason = "NO_POLL_OBSERVATION"
        chatGptCaptureLastChatGptScanReason = "NO_CHATGPT_ROOT_OBSERVED"
        latestChatGptCaptureStatus = "ARMED_WAITING_FOR_VISIBLE_CHATGPT_WINDOW"
        DiagnosticLogger.i(TAG, "Read-only ChatGPT capture armed; mode=" + mode + "; package=" + packageName + "; polling every 500ms for up to 60s")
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
            cancelDiagnosticScan("CAPTURE_DEADLINE_EXPIRED")
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_TIMEOUT_WAITING_FOR_VISIBLE_CHATGPT_WINDOW_OR_SCAN"
            DiagnosticLogger.w(
                TAG,
                "ChatGPT diagnostic polling timed out" +
                    "; TIMEOUT_REASON=" + chatGptCaptureLastPollReason +
                    "; LAST_CHATGPT_SCAN_REASON=" + chatGptCaptureLastChatGptScanReason +
                    "; pollCount=" + chatGptCapturePollCount
            )
            HookerNotifications.postOutcome(this, "ChatGPT capture", "FAILED_TIMEOUT_WAITING_FOR_VISIBLE_CHATGPT_WINDOW_OR_SCAN")
            LongToastNotifier.show(this, "Hooker: ChatGPT capture timed out")
            return
        }

        if (captureScanInProgress) {
            if (!mainHandler.postDelayed(chatGptCapturePoll, 250L)) {
                cancelDiagnosticScan("POLL_SCHEDULING_FAILED_WHILE_WORKER_ACTIVE")
                chatGptCaptureMode = null
                latestChatGptCaptureStatus = "FAILED_POLL_SCHEDULING"
                chatGptCaptureLastPollReason = "POLL_SCHEDULING_FAILED_WHILE_WORKER_ACTIVE"
                DiagnosticLogger.e(TAG, "ChatGPT capture poll scheduling failed while diagnostic worker remained active")
            }
            return
        }

        val resolution = ChatGptWindowResolver.resolve(this, packageName)
        val root = resolution.root
        try {
            if (root == null) {
                chatGptCaptureLastPollReason = resolution.status
                chatGptCapturePollCount++
                DiagnosticLogger.i(
                    TAG,
                    "ChatGPT capture poll=" + chatGptCapturePollCount +
                        "; TIMEOUT_REASON=" + resolution.status +
                        "; targetPackage=" + packageName
                )
                scheduleNextChatGptCapturePoll()
                return
            }

            val rootPackage = root.packageName?.toString()
            if (rootPackage != packageName || root.windowId != resolution.windowId) {
                chatGptCaptureLastPollReason = "TARGET_WINDOW_ROOT_MISMATCH"
                chatGptCapturePollCount++
                DiagnosticLogger.w(
                    TAG,
                    "ChatGPT capture root mismatch; targetPackage=" + packageName +
                        "; rootPackage=" + (rootPackage ?: "<null>") +
                        "; rootWindowId=" + root.windowId +
                        "; resolvedWindowId=" + resolution.windowId
                )
                scheduleNextChatGptCapturePoll()
                return
            }

            val bounds = resolution.bounds
            if (bounds == null || bounds.isEmpty) {
                chatGptCaptureLastPollReason = "TARGET_WINDOW_BOUNDS_UNAVAILABLE"
                chatGptCapturePollCount++
                DiagnosticLogger.w(TAG, "ChatGPT capture deferred; resolved target window has no usable bounds")
                scheduleNextChatGptCapturePoll()
                return
            }

            DiagnosticLogger.i(
                TAG,
                "ChatGPT target accepted; rootPackage=" + rootPackage +
                    "; windowId=" + root.windowId +
                    "; rootVisibleToUser=" + root.isVisibleToUser +
                    "; windowBounds=[" + bounds.left + "," + bounds.top + "," +
                    bounds.right + "," + bounds.bottom + "]"
            )
            scheduleChatGptCaptureScan(root, Rect(bounds), packageName, mode, chatGptCaptureTargetText)
        } finally {
            root?.recycle()
        }
    }

    private fun scheduleNextChatGptCapturePoll() {
        if (chatGptCaptureMode == null || captureScanInProgress) return
        if (!mainHandler.postDelayed(chatGptCapturePoll, 500L)) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_POLL_SCHEDULING"
            chatGptCaptureLastPollReason = "POLL_SCHEDULING_FAILED"
            DiagnosticLogger.e(TAG, "ChatGPT capture poll scheduling failed; TIMEOUT_REASON=POLL_SCHEDULING_FAILED")
            HookerNotifications.postOutcome(this, "ChatGPT capture", "FAILED_POLL_SCHEDULING")
        }
    }

    private fun scheduleChatGptCaptureScan(
        root: AccessibilityNodeInfo,
        windowBounds: Rect,
        packageName: String,
        mode: ChatGptCaptureMode,
        targetText: String
    ) {
        if (captureScanInProgress) {
            DiagnosticLogger.w(TAG, "ChatGPT diagnostic scan request ignored; captureScanInProgress=true")
            return
        }

        val generation = diagnosticGeneration.incrementAndGet()
        val ownedRoot = AccessibilityNodeInfo.obtain(root)
        val ownedBounds = Rect(windowBounds)
        captureScanInProgress = true
        activeDiagnosticGeneration = generation
        DiagnosticLogger.i(
            TAG,
            "ChatGPT diagnostic worker queued; generation=" + generation +
                "; thread=" + Thread.currentThread().name +
                "; windowBounds=[" + ownedBounds.left + "," + ownedBounds.top + "," +
                ownedBounds.right + "," + ownedBounds.bottom + "]" +
                "; targetChars=" + targetText.length
        )

        try {
            diagnosticExecutor.execute {
                diagnosticWorkerThread = Thread.currentThread()
                val inspection = try {
                    if (generation != diagnosticGeneration.get()) {
                        ChatGptTreeInspection(
                            ready = false,
                            contextLimitDetected = false,
                            scanTruncated = true,
                            dump = null,
                            contextReport = "CONTEXT_LIMIT_SCAN failure=STALE_BEFORE_START",
                            probeReport = null,
                            probeStatus = null,
                            failureReason = "STALE_BEFORE_START"
                        )
                    } else {
                        if (mode == ChatGptCaptureMode.LAST_MESSAGES_STRUCTURE) {
                            val report = LastMessageDumper.dumpStructure(
                                packageName = ownedRoot.packageName?.toString().orEmpty(),
                                root = ownedRoot,
                                expectedPackage = configuredChatGptPackage.orEmpty()
                            )
                            ChatGptTreeInspection(
                                ready = report != null,
                                contextLimitDetected = false,
                                scanTruncated = report?.contains("traversalComplete=false") == true,
                                dump = report,
                                contextReport = "STRUCTURE_DIAGNOSTIC_ONLY",
                                probeReport = null,
                                probeStatus = "NOT_RUN",
                                failureReason = if (report == null) "STRUCTURE_CONTAINER_NOT_FOUND" else "CAPTURED"
                            )
                        } else {
                            inspectChatGptTree(ownedRoot, ownedBounds, targetText)
                        }
                    }
                } catch (error: Exception) {
                    val failure = if (error is InterruptedException) {
                        "WORKER_INTERRUPTED"
                    } else {
                        "INSPECT_EXCEPTION:" + error.javaClass.name
                    }
                    DiagnosticLogger.e(
                        TAG,
                        "ChatGPT diagnostic worker exception; thread=" +
                            Thread.currentThread().name + "; failure=" + failure
                    )
                    ChatGptTreeInspection(
                        ready = false,
                        contextLimitDetected = false,
                        scanTruncated = true,
                        dump = null,
                        contextReport = "CONTEXT_LIMIT_SCAN failure=" + failure,
                        probeReport = null,
                        probeStatus = null,
                        failureReason = failure
                    )
                } finally {
                    ownedRoot.recycle()
                    diagnosticWorkerThread = null
                    Thread.interrupted() // clear cancellation state before the executor reuses this thread
                }

                val posted = mainHandler.post {
                    if (activeDiagnosticGeneration == generation) {
                        captureScanInProgress = false
                        activeDiagnosticGeneration = -1
                    }
                    if (generation != diagnosticGeneration.get()) {
                        DiagnosticLogger.i(TAG, "Discarding stale ChatGPT diagnostic result; generation=" + generation)
                        return@post
                    }
                    if (chatGptCaptureMode == null) return@post

                    if (!inspection.ready) {
                        chatGptCaptureLastChatGptScanReason = inspection.failureReason
                        chatGptCaptureLastPollReason = inspection.failureReason
                        chatGptCapturePollCount++
                        DiagnosticLogger.i(
                            TAG,
                            "ChatGPT diagnostic worker not ready; generation=" + generation +
                                "; failureReason=" + inspection.failureReason +
                                "; pollCount=" + chatGptCapturePollCount
                        )
                        scheduleNextChatGptCapturePoll()
                        return@post
                    }

                    latestDump = (inspection.dump ?: "") + "\n\n" +
                        inspection.contextReport + "\n\n" + (inspection.probeReport ?: "")
                    latestChatGptCaptureStatus = when {
                        inspection.contextLimitDetected -> "CAPTURED_CONTEXT_LIMIT_INDICATOR"
                        inspection.scanTruncated -> "CAPTURED_SCAN_TRUNCATED"
                        else -> "CAPTURED"
                    }
                    chatGptCaptureLastChatGptScanReason = "BACKGROUND_SCAN_CAPTURED"
                    chatGptCaptureLastPollReason = "CAPTURE_READY"
                    chatGptCaptureMode = null
                    DiagnosticLogger.i(
                        TAG,
                        "ChatGPT diagnostic worker captured; mode=" + mode +
                            "; generation=" + generation +
                            "; contextLimit=" + inspection.contextLimitDetected +
                            "; scanTruncated=" + inspection.scanTruncated +
                            "; probeStatus=" + (inspection.probeStatus ?: "NOT_RUN") +
                            "; dumpChars=" + (inspection.dump?.length ?: 0)
                    )
                    HookerNotifications.postOutcome(
                        this,
                        "ChatGPT capture",
                        latestChatGptCaptureStatus ?: "CAPTURED"
                    )
                    LongToastNotifier.show(this, "Hooker: ChatGPT diagnostic captured")
                }
                if (!posted) {
                    DiagnosticLogger.e(TAG, "Unable to post diagnostic result to main thread; generation=" + generation)
                    if (activeDiagnosticGeneration == generation) {
                        captureScanInProgress = false
                        activeDiagnosticGeneration = -1
                    }
                }
            }
        } catch (error: Exception) {
            ownedRoot.recycle()
            if (activeDiagnosticGeneration == generation) {
                captureScanInProgress = false
                activeDiagnosticGeneration = -1
            }
            chatGptCaptureLastPollReason = "WORKER_SUBMISSION_FAILED:" + error.javaClass.name
            DiagnosticLogger.e(TAG, "ChatGPT diagnostic worker submission failed: " + error.javaClass.name)
            scheduleNextChatGptCapturePoll()
        }
    }

    private fun inspectChatGptTree(
        root: AccessibilityNodeInfo,
        windowBounds: Rect,
        targetText: String
    ): ChatGptTreeInspection {
        val workerThread = Thread.currentThread().name
        val rootPackage = root.packageName?.toString()
        val rootWindowId = root.windowId
        DiagnosticLogger.i(
            TAG,
            "Worker inspection starting; thread=" + workerThread +
                "; rootPackage=" + (rootPackage ?: "<null>") +
                "; rootWindowId=" + rootWindowId +
                "; windowBounds=[" + windowBounds.left + "," + windowBounds.top + "," +
                windowBounds.right + "," + windowBounds.bottom + "]" +
                "; targetChars=" + targetText.length
        )
        if (rootPackage != configuredChatGptPackage) {
            return ChatGptTreeInspection(
                ready = false,
                contextLimitDetected = false,
                scanTruncated = false,
                dump = null,
                contextReport = "CONTEXT_LIMIT_SCAN failure=ROOT_PACKAGE_MISMATCH",
                probeReport = null,
                probeStatus = null,
                failureReason = "ROOT_PACKAGE_MISMATCH"
            )
        }

        val contextScan = try {
            ContextLimitIndicatorScanner.scan(root, windowBounds)
        } catch (error: Exception) {
            val failure = if (error is InterruptedException) {
                "CONTEXT_SCAN_INTERRUPTED"
            } else {
                "CONTEXT_SCAN_EXCEPTION:" + error.javaClass.name
            }
            DiagnosticLogger.e(TAG, "Context-limit scan exception; thread=" + workerThread + "; failure=" + failure)
            return ChatGptTreeInspection(
                ready = false,
                contextLimitDetected = false,
                scanTruncated = true,
                dump = null,
                contextReport = "CONTEXT_LIMIT_SCAN failure=" + failure,
                probeReport = null,
                probeStatus = null,
                failureReason = failure
            )
        }

        val missingEditable = !contextScan.hasFocusedVisibleEditable
        val missingIndicator = !contextScan.hasIndicator
        if (missingEditable || missingIndicator) {
            DiagnosticLogger.i(
                TAG,
                "Context-limit gate partial evidence; hasFocusedVisibleEditable=" +
                    contextScan.hasFocusedVisibleEditable +
                    "; hasIndicator=" + contextScan.hasIndicator +
                    "; missingFocusedEditable=" + missingEditable +
                    "; missingIndicator=" + missingIndicator +
                    "; scanTruncated=" + contextScan.truncated
            )
        }
        if (missingEditable && missingIndicator) {
            val failure = if (contextScan.truncated) {
                "CONTEXT_SCAN_INCOMPLETE_NO_POSITIVE_GATE"
            } else {
                "NO_FOCUSED_EDITABLE_AND_NO_CONTEXT_INDICATOR"
            }
            // In split-screen/background diagnostics, composer focus is not a
            // prerequisite. The visible, package-validated ChatGPT window is the
            // capture gate; the probe reports composer discovery independently.
            DiagnosticLogger.w(
                TAG,
                "Context-limit scan has no positive gate evidence; continuing read-only capture" +
                    "; hasFocusedVisibleEditable=false" +
                    "; hasIndicator=false" +
                    "; missingFocusedEditable=true" +
                    "; missingIndicator=true" +
                    "; scanTruncated=" + contextScan.truncated +
                    "; contextFailure=" + failure
            )
        }

        if (Thread.currentThread().isInterrupted) throw InterruptedException("diagnostic interrupted")
        val dump = AccessibilityTreeDumper.dump(
            packageName = rootPackage.orEmpty(),
            root = root,
            applyFilter = false
        )
        if (Thread.currentThread().isInterrupted) throw InterruptedException("diagnostic interrupted")
        val probe = ChatGptTextObservabilityProbe.evaluate(root, targetText, windowBounds)
        DiagnosticLogger.i(
            TAG,
            "ChatGPT read-only text probe; thread=" + workerThread +
                "; status=" + probe.status +
                "; targetChars=" + targetText.length +
                "; scrollableCount=" + probe.scrollableCount +
                "; composerCount=" + probe.composerCount +
                "; matchedTextViews=" + probe.matchedTextViews +
                "; visibleMatches=" + probe.visibleMatches +
                "; offscreenMatches=" + probe.offscreenMatches +
                "; visitedNodes=" + probe.visitedNodes +
                "; incompleteReason=" + probe.incompleteReason
        )

        return ChatGptTreeInspection(
            ready = true,
            contextLimitDetected = contextScan.hasIndicator,
            scanTruncated = contextScan.truncated,
            dump = dump,
            contextReport = contextScan.report,
            probeReport = probe.toReport(targetText.length, windowBounds),
            probeStatus = probe.status,
            failureReason = "NONE"
        )
    }

    /**
     * User-triggered one-shot DeepSeek -> ChatGPT transfer coordinator.
     * It does not launch or rearrange apps. If the source adapter cannot prove
     * semantic assistant authorship, the coordinator stops before insertion.
     * If eligible, the destination adapter can insert and make one Send attempt.
     */
    private fun runAutomationLoopInternal(): Boolean {
        if (!HookerNotifications.canReportOutcomes(this)) {
            latestAutomationLoopStatus = "FAILED_OUTCOME_NOTIFICATION_UNAVAILABLE"
            return false
        }
        if (!BuildConfig.SEND_ENABLED || BuildConfig.DIAGNOSTIC_ONLY) {
            latestAutomationLoopStatus = "FAILED_SEND_DISABLED_BY_BUILD_CONFIGURATION"
            return false
        }
        if (TransferEngine.DEEPSEEK_PACKAGE !in targetPackages ||
            configuredChatGptPackage != ChatGptDestinationAdapter.PACKAGE_NAME ||
            configuredChatGptPackage !in targetPackages
        ) {
            latestAutomationLoopStatus = "FAILED_SOURCE_OR_DESTINATION_PACKAGE_NOT_DETECTED"
            return false
        }
        if (automationCoordinator != null ||
            transferEngine?.isRunning == true ||
            chatGptDestinationAdapter?.isRunning == true ||
            chatGptInsertionDiagnostic?.isRunning == true ||
            safetyGateTestArmed || chatGptDiscoveryTestArmed ||
            chatGptCaptureMode != null || crossAppTransferArmed ||
            pendingChatGPTPayload != null || backgroundChatGptInspectionArmed
        ) {
            latestAutomationLoopStatus = "FAILED_OTHER_OPERATION_ACTIVE"
            return false
        }

        val deepSeekSource = DeepSeekAdapter(this)
        val chatGptSource = ChatGptSourceAdapter(this)
        val chatGptDestination = ChatGptAdapter(this)
        val deepSeekDestination = DeepSeekDestinationAdapter(this)
        val coordinator = HookerAutomationLoop.Coordinator(
            sources = listOf(
                deepSeekSource,
                chatGptSource,
                deepSeekSource,
                chatGptSource,
                deepSeekSource,
                chatGptSource
            ),
            destinations = listOf(
                chatGptDestination,
                deepSeekDestination,
                chatGptDestination,
                deepSeekDestination,
                chatGptDestination
            )
        ) { result ->
            automationCoordinator = null
            latestAutomationLoopStatus = result
            DiagnosticLogger.i(TAG, "Automation loop finished; result=" + result)
            HookerNotifications.postOutcome(this, "Hooker automation loop", result)
            LongToastNotifier.show(this, "Hooker automation: " + result)
        }
        automationCoordinator = coordinator
        latestAutomationLoopStatus = "RUNNING_WAITING_FOR_DEEPSEEK_GENERATION"
        if (!coordinator.start()) {
            automationCoordinator = null
            latestAutomationLoopStatus = "FAILED_AUTOMATION_LOOP_START"
            return false
        }
        DiagnosticLogger.i(
            TAG,
            "Automation loop started; waiting for a visible DeepSeek Stop control, then stable completion; payloads are not logged"
        )
        return true
    }

    private fun stopAutomationLoopInternal() {
        val coordinator = automationCoordinator
        if (coordinator == null) {
            latestAutomationLoopStatus = "NO_ACTIVE_AUTOMATION_LOOP"
            return
        }
        latestAutomationLoopStatus = "CANCELLATION_REQUESTED"
        DiagnosticLogger.i(TAG, "Automation loop cancellation requested by user")
        coordinator.cancel()
    }

    private fun startDeepSeekTestInternal(): Boolean {
        if (!HookerNotifications.canReportOutcomes(this)) {
            latestTransferStatus = "FAILED_OUTCOME_NOTIFICATION_UNAVAILABLE"
            return false
        }
        if (!BuildConfig.SEND_ENABLED || BuildConfig.DIAGNOSTIC_ONLY) {
            latestTransferStatus = "FAILED_SEND_DISABLED"
            DiagnosticLogger.w(TAG, "DeepSeek send test blocked by build safety flags")
            return false
        }
        if (transferEngine?.isRunning == true || backgroundChatGptInspectionArmed) {
            latestTransferStatus = if (backgroundChatGptInspectionArmed) {
                "FAILED_BACKGROUND_INSPECTION_ACTIVE"
            } else {
                "FAILED_TRANSFER_ALREADY_RUNNING"
            }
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
        latestExtractedAtElapsedRealtime = SystemClock.elapsedRealtime()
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

        // Automatically arm one bounded, read-only background-window inspection
        // when Hooker enters the foreground. A transition to another app ends
        // that session and cancels pending/active inspection; content-change
        // events from an inactive split-screen pane do not reset the session.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val wasHookerForeground = backgroundInspectionForegroundSession.isHookerForeground()
            val shouldAutoArm = backgroundInspectionForegroundSession.onWindowStateChanged(packageName)
            if (shouldAutoArm) {
                mainHandler.removeCallbacks(automaticBackgroundInspectionArm)
                if (!mainHandler.postDelayed(automaticBackgroundInspectionArm, 750L)) {
                    latestBackgroundChatGptInspectionStatus = "FAILED_AUTO_ARM_SCHEDULING"
                }
            } else if (packageName != "com.hooker" && wasHookerForeground) {
                mainHandler.removeCallbacks(automaticBackgroundInspectionArm)
                if (backgroundChatGptInspectionArmed) {
                    finishBackgroundChatGptInspection("FAILED_HOOKER_LEFT_FOREGROUND")
                }
            }
        }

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

            dumpArmed = false
            latestDump = AccessibilityTreeDumper.dump(packageName, root, applyFilter = false)
            DiagnosticLogger.i(
                TAG,
                "Diagnostic tree captured; mode=UNFILTERED_STRUCTURAL; chars=" +
                    (latestDump?.length ?: 0)
            )
        } finally {
            root?.recycle()
        }
    }

    private fun cancelDiagnosticScan(reason: String) {
        diagnosticGeneration.incrementAndGet()
        diagnosticWorkerThread?.interrupt()
        DiagnosticLogger.w(TAG, "Read-only diagnostic cancellation requested; reason=" + reason)
    }

    override fun onInterrupt() {
        backgroundInspectionForegroundSession.reset()
        mainHandler.removeCallbacks(automaticBackgroundInspectionArm)
        if (backgroundChatGptInspectionArmed) {
            finishBackgroundChatGptInspection("CANCELLED_SERVICE_INTERRUPTED")
        }
        chatGptCaptureMode = null
        cancelDiagnosticScan("SERVICE_INTERRUPTED")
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
        chatGptSendTestPoll?.let(mainHandler::removeCallbacks)
        chatGptSendTestPoll = null
        chatGptSendTestAdapter?.cancel()
        chatGptSendTestAdapter = null
        pendingChatGPTPayload = null
        DiagnosticLogger.w(TAG, "Accessibility service interrupted; pending ChatGPT work cancelled")
    }

    override fun onDestroy() {
        dumpArmed = false
        lastMessageDumpArmed = false
        crossAppTransferArmed = false
        chatGptCaptureMode = null
        cancelDiagnosticScan("SERVICE_DESTROYED")
        diagnosticExecutor.shutdown()
        safetyGateTestArmed = false
        chatGptDiscoveryTestArmed = false
        mainHandler.removeCallbacks(safetyGatePoll)
        mainHandler.removeCallbacks(chatGptCapturePoll)
        mainHandler.removeCallbacks(backgroundChatGptInspectionPoll)
        mainHandler.removeCallbacks(automaticBackgroundInspectionArm)
        backgroundInspectionForegroundSession.reset()
        backgroundChatGptInspectionArmed = false
        pendingChatGPTPayload = null
        automationCoordinator?.cancel()
        automationCoordinator = null
        transferEngine?.shutdown()
        transferEngine = null
        chatGptDestinationAdapter?.shutdown()
        chatGptDestinationAdapter = null
        chatGptInsertionDiagnostic?.shutdown()
        chatGptInsertionDiagnostic = null
        chatGptSendTestPoll?.let(mainHandler::removeCallbacks)
        chatGptSendTestPoll = null
        chatGptSendTestAdapter?.cancel()
        chatGptSendTestAdapter = null
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}


/**
 * Read-only, exact-text observability probe for a single explicitly supplied test string.
 *
 * The composer and history region are discovered independently from the full window tree.
 * Among visible scrollable nodes, the candidate with the largest screen-bounds area is
 * selected. Equal-largest candidates are ambiguous and fail closed.
 *
 * Composer exclusion is based only on accessibility-tree paths. If the composer is a
 * descendant of the selected scrollable, its subtree is skipped. If it is a sibling,
 * it is naturally outside the selected subtree and does not invalidate discovery.
 * No screen-rectangle intersection is used to infer tree membership.
 */
internal object ChatGptTextObservabilityProbe {
    private const val MAX_NODES = 3_000
    private const val MAX_DEPTH = 60
    private const val COMPOSER_TOP_FRACTION = 0.60f

    data class Result(
        val status: String,
        val scrollableCount: Int,
        val composerCount: Int,
        val matchedTextViews: Int,
        val visitedNodes: Int,
        val incompleteReason: String,
        val visibleMatches: Int = 0,
        val offscreenMatches: Int = 0
    ) {
        fun toReport(targetChars: Int, windowBounds: Rect): String = buildString {
            appendLine("HOOKER_TEXT_PROBE_BEGIN")
            appendLine("status=$status")
            appendLine("targetChars=$targetChars")
            appendLine("windowBounds=[${windowBounds.left},${windowBounds.top},${windowBounds.right},${windowBounds.bottom}]")
            appendLine("scrollableCount=$scrollableCount")
            appendLine("composerCount=$composerCount")
            appendLine("matchedTextViews=$matchedTextViews")
            appendLine("visibleMatches=$visibleMatches")
            appendLine("offscreenMatches=$offscreenMatches")
            appendLine("visitedNodes=$visitedNodes")
            appendLine("incompleteReason=$incompleteReason")
            appendLine("rawTextLogged=false")
            appendLine("HOOKER_TEXT_PROBE_END")
        }
    }

    private data class Entry(
        val node: AccessibilityNodeInfo,
        val depth: Int,
        val path: List<Int>
    )

    fun evaluate(root: AccessibilityNodeInfo, targetText: String, windowBounds: Rect): Result {
        val rootPackage = root.packageName?.toString()
        val rootWindowId = root.windowId
        DiagnosticLogger.i(
            "Hooker",
            "Text probe starting; thread=" + Thread.currentThread().name +
                "; rootPackage=" + (rootPackage ?: "<null>") +
                "; rootWindowId=" + rootWindowId +
                "; windowBounds=[" + windowBounds.left + "," + windowBounds.top + "," +
                windowBounds.right + "," + windowBounds.bottom + "]"
        )
        if (rootPackage.isNullOrBlank() || rootPackage == "com.hooker") {
            return Result("FAILED_WRONG_PACKAGE", 0, 0, 0, 0, "WRONG_PACKAGE")
        }
        if (targetText.isEmpty()) {
            return Result("FAILED_EMPTY_TARGET", 0, 0, 0, 0, "EMPTY_TARGET")
        }

        if (windowBounds.isEmpty) {
            return Result("FAILED_WINDOW_BOUNDS", 0, 0, 0, 0, "WINDOW_BOUNDS_UNAVAILABLE")
        }
        val composerTop = windowBounds.top +
            (windowBounds.height() * COMPOSER_TOP_FRACTION).toInt()
        DiagnosticLogger.i(
            "Hooker",
            "Text probe geometry; windowBounds=[" + windowBounds.left + "," +
                windowBounds.top + "," + windowBounds.right + "," + windowBounds.bottom +
                "]; composerTopThreshold=" + composerTop
        )

        val queue = java.util.ArrayDeque<Entry>()
        queue.addLast(Entry(AccessibilityNodeInfo.obtain(root), 0, emptyList()))
        var visited = 0
        var scrollableCount = 0
        var largestArea = -1L
        var largestCandidateCount = 0
        var scrollablePath: List<Int>? = null
        var scrollableNode: AccessibilityNodeInfo? = null
        val composerPaths = mutableListOf<List<Int>>()
        var incompleteReason = "NONE"

        try {
            while (queue.isNotEmpty()) {
                val entry = queue.removeFirst()
                val node = entry.node
                try {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("text probe interrupted")
                    visited++
                    if (visited > MAX_NODES) {
                        incompleteReason = "NODE_BUDGET"
                        break
                    }
                    if (entry.depth > MAX_DEPTH) {
                        incompleteReason = "DEPTH_LIMIT"
                        break
                    }

                    val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                    if (node.isScrollable && node.isVisibleToUser && !bounds.isEmpty) {
                        scrollableCount++
                        val area = bounds.width().toLong() * bounds.height().toLong()
                        when {
                            area > largestArea -> {
                                scrollableNode?.recycle()
                                scrollableNode = AccessibilityNodeInfo.obtain(node)
                                scrollablePath = entry.path
                                largestArea = area
                                largestCandidateCount = 1
                            }
                            area == largestArea -> {
                                largestCandidateCount++
                            }
                        }
                    }

                    if (node.className?.toString() == "android.widget.EditText" &&
                        node.isEditable && node.isClickable && node.isEnabled &&
                        node.isVisibleToUser && !bounds.isEmpty &&
                        bounds.top >= composerTop &&
                        bounds.left >= windowBounds.left && bounds.right <= windowBounds.right &&
                        bounds.bottom <= windowBounds.bottom
                    ) {
                        composerPaths.add(entry.path)
                    }

                    val childCount = node.childCount
                    if (entry.depth >= MAX_DEPTH && childCount > 0) {
                        incompleteReason = "DEPTH_LIMIT"
                        break
                    }
                    for (index in 0 until childCount) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("text probe interrupted")
                        if (visited + queue.size >= MAX_NODES) {
                            incompleteReason = "NODE_BUDGET"
                            break
                        }
                        val child = try {
                            node.getChild(index)
                        } catch (_: Exception) {
                            incompleteReason = "CHILD_ACCESS_EXCEPTION"
                            break
                        }
                        if (child == null) {
                            incompleteReason = "CHILD_UNAVAILABLE"
                            break
                        }
                        queue.addLast(Entry(child, entry.depth + 1, entry.path + index))
                    }
                    if (incompleteReason != "NONE") break
                } finally {
                    node.recycle()
                }
            }
        } catch (error: Exception) {
            incompleteReason = if (error is InterruptedException || Thread.currentThread().isInterrupted) {
                "CANCELLED"
            } else {
                "TRAVERSAL_EXCEPTION:" + error.javaClass.simpleName
            }
        } finally {
            while (queue.isNotEmpty()) {
                try { queue.removeFirst().node.recycle() } catch (_: Exception) { }
            }
        }

        if (incompleteReason != "NONE") {
            scrollableNode?.recycle()
            return Result(
                "UNKNOWN_INCOMPLETE_TREE",
                scrollableCount,
                composerPaths.size,
                0,
                visited,
                incompleteReason
            )
        }

        if (scrollableNode == null || scrollablePath == null) {
            return Result(
                "FAILED_SCROLLABLE_NOT_FOUND",
                scrollableCount,
                composerPaths.size,
                0,
                visited,
                "NONE"
            )
        }
        if (largestCandidateCount != 1) {
            scrollableNode.recycle()
            return Result(
                "FAILED_SCROLLABLE_LARGEST_TIE",
                scrollableCount,
                composerPaths.size,
                0,
                visited,
                "NONE"
            )
        }
        // Composer identity is reported independently. A missing or ambiguous
        // composer must not prevent a read-only scan of the uniquely selected history
        // container; without one unique path, no composer subtree is excluded.
        val selectedScrollablePath = scrollablePath
        val composerPath = composerPaths.singleOrNull()
        val contentQueue = java.util.ArrayDeque<Entry>()
        contentQueue.addLast(Entry(AccessibilityNodeInfo.obtain(scrollableNode), 0, emptyList()))
        scrollableNode.recycle()
        var contentVisited = 0
        var matches = 0
        var visibleMatches = 0
        var offscreenMatches = 0
        incompleteReason = "NONE"

        try {
            while (contentQueue.isNotEmpty()) {
                val entry = contentQueue.removeFirst()
                val node = entry.node
                try {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("text probe interrupted")
                    val absolutePath = selectedScrollablePath + entry.path
                    // Exclude only the composer branch when its actual tree path is
                    // inside the selected scrollable. A sibling composer is not a match.
                    if (composerPath != null && isPrefix(composerPath, absolutePath)) continue

                    contentVisited++
                    if (contentVisited > MAX_NODES) {
                        incompleteReason = "NODE_BUDGET"
                        break
                    }
                    if (entry.depth > MAX_DEPTH) {
                        incompleteReason = "DEPTH_LIMIT"
                        break
                    }

                    if (node.className?.toString() == "android.widget.TextView") {
                        val bounds = Rect().also(node::getBoundsInScreen)
                        val visibleToUser = node.isVisibleToUser
                        val intersectsWindow = !bounds.isEmpty && Rect.intersects(windowBounds, bounds)
                        val observedText = try {
                            node.text?.toString()
                        } catch (error: Exception) {
                            incompleteReason = "TEXT_READ_EXCEPTION:" + error.javaClass.simpleName
                            null
                        }
                        if (incompleteReason != "NONE") break
                        if (observedText?.equals(targetText, ignoreCase = true) == true) {
                            matches++
                            val isVisibleMatch = visibleToUser && intersectsWindow
                            if (isVisibleMatch) visibleMatches++ else offscreenMatches++
                            DiagnosticLogger.i(
                                "Hooker",
                                "Text probe case-insensitive match; bounds=[" + bounds.left + "," + bounds.top +
                                    "," + bounds.right + "," + bounds.bottom + "]" +
                                    "; visibleToUser=" + visibleToUser +
                                    "; intersectsTargetWindow=" + intersectsWindow +
                                    "; classification=" + if (isVisibleMatch) "VISIBLE" else "OFFSCREEN_OR_HIDDEN"
                            )
                        }
                    }

                    val childCount = node.childCount
                    if (entry.depth >= MAX_DEPTH && childCount > 0) {
                        incompleteReason = "DEPTH_LIMIT"
                        break
                    }
                    for (index in 0 until childCount) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("text probe interrupted")
                        if (contentVisited + contentQueue.size >= MAX_NODES) {
                            incompleteReason = "NODE_BUDGET"
                            break
                        }
                        val child = try {
                            node.getChild(index)
                        } catch (_: Exception) {
                            incompleteReason = "CHILD_ACCESS_EXCEPTION"
                            break
                        }
                        if (child == null) {
                            incompleteReason = "CHILD_UNAVAILABLE"
                            break
                        }
                        contentQueue.addLast(Entry(child, entry.depth + 1, entry.path + index))
                    }
                    if (incompleteReason != "NONE") break
                } finally {
                    node.recycle()
                }
            }
        } catch (error: Exception) {
            incompleteReason = if (error is InterruptedException || Thread.currentThread().isInterrupted) {
                "CANCELLED"
            } else {
                "TRAVERSAL_EXCEPTION:" + error.javaClass.simpleName
            }
        } finally {
            while (contentQueue.isNotEmpty()) {
                try { contentQueue.removeFirst().node.recycle() } catch (_: Exception) { }
            }
        }

        val status = when {
            incompleteReason != "NONE" -> "UNKNOWN_INCOMPLETE_CONTENT_TREE"
            matches > 1 -> "AMBIGUOUS_MULTIPLE_MATCHES"
            matches == 1 && composerPath != null -> "MATCHED_EXACTLY_ONCE"
            matches == 1 -> "MATCHED_EXACTLY_ONCE_COMPOSER_UNVERIFIED"
            composerPath == null -> "TARGET_NOT_OBSERVED_COMPOSER_UNVERIFIED"
            else -> "TARGET_NOT_OBSERVED"
        }
        return Result(
            status,
            scrollableCount,
            composerPaths.size,
            matches,
            visited + contentVisited,
            incompleteReason,
            visibleMatches,
            offscreenMatches
        )
    }

    private fun isPrefix(prefix: List<Int>, path: List<Int>): Boolean {
        if (prefix.size > path.size) return false
        for (index in prefix.indices) {
            if (prefix[index] != path[index]) return false
        }
        return true
    }
}


/**
 * Resolves one current ChatGPT application window independently of window focus.
 * A missing, invalid, or non-unique target window is never guessed.
 * The returned root is owned by the caller and must be recycled.
 */
internal object ChatGptWindowResolver {
    data class Resolution(
        val status: String,
        val root: AccessibilityNodeInfo?,
        val windowId: Int,
        val bounds: Rect?
    )

    private data class Candidate(
        val root: AccessibilityNodeInfo,
        val windowId: Int,
        val bounds: Rect
    ) {
        val area: Long
            get() = bounds.width().toLong() * bounds.height().toLong()
    }

    private data class UnresolvedWindow(
        val windowId: Int,
        val bounds: Rect
    ) {
        val area: Long
            get() = bounds.width().toLong() * bounds.height().toLong()
    }

    private fun overlapsAtLeastHalfOfSmaller(first: Rect, second: Rect): Boolean {
        val intersection = Rect(first)
        if (!intersection.intersect(second)) return false

        val intersectionArea =
            intersection.width().toLong() * intersection.height().toLong()
        val firstArea = first.width().toLong() * first.height().toLong()
        val secondArea = second.width().toLong() * second.height().toLong()
        val smallerArea = minOf(firstArea, secondArea)

        // Compare against ceil(smallerArea / 2) without multiplying and risking overflow.
        val minimumOverlap = smallerArea / 2L + smallerArea % 2L
        return smallerArea > 0L && intersectionArea >= minimumOverlap
    }

    fun resolve(
        service: android.accessibilityservice.AccessibilityService,
        packageName: String
    ): Resolution {
        if (packageName == "com.hooker") {
            DiagnosticLogger.e("Hooker", "Window resolver rejected Hooker's own package as a target")
            return Resolution("TARGET_PACKAGE_IS_HOOKER", null, -1, null)
        }

        val availableWindows = try {
            service.windows
        } catch (error: Exception) {
            DiagnosticLogger.e("Hooker", "Window enumeration failed; exception=" + error.javaClass.name)
            return Resolution("WINDOW_ENUMERATION_FAILED", null, -1, null)
        }

        val targetCandidates = mutableListOf<Candidate>()
        val unresolvedWindows = mutableListOf<UnresolvedWindow>()

        try {
            for (window in availableWindows) {
                var root: AccessibilityNodeInfo? = null
                try {
                    val bounds = Rect().also(window::getBoundsInScreen)
                    val windowType = window.type
                    if (windowType != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION || bounds.isEmpty) {
                        continue
                    }

                    root = try {
                        window.root
                    } catch (error: Exception) {
                        DiagnosticLogger.w(
                            "Hooker",
                            "Window resolver root access failed; windowId=" + window.id +
                                "; bounds=[" + bounds.left + "," + bounds.top + "," +
                                bounds.right + "," + bounds.bottom + "]; exception=" + error.javaClass.name
                        )
                        null
                    }

                    if (root == null) {
                        unresolvedWindows.add(UnresolvedWindow(window.id, bounds))
                        DiagnosticLogger.w(
                            "Hooker",
                            "Window resolver recorded unresolved application window; windowId=" + window.id +
                                "; bounds=[" + bounds.left + "," + bounds.top + "," +
                                bounds.right + "," + bounds.bottom + "]"
                        )
                        continue
                    }

                    val rootPackage = try { root.packageName?.toString() } catch (_: Exception) { null }
                    if (rootPackage.isNullOrBlank()) {
                        unresolvedWindows.add(UnresolvedWindow(window.id, bounds))
                        DiagnosticLogger.w(
                            "Hooker",
                            "Window resolver recorded application window with unknown package; windowId=" + window.id +
                                "; bounds=[" + bounds.left + "," + bounds.top + "," +
                                bounds.right + "," + bounds.bottom + "]"
                        )
                        continue
                    }

                    val visible = try { root.isVisibleToUser } catch (_: Exception) { false }
                    DiagnosticLogger.i(
                        "Hooker",
                        "Window enumeration; windowId=" + window.id +
                            "; type=" + windowType +
                            "; rootPackage=" + rootPackage +
                            "; rootVisibleToUser=" + visible +
                            "; bounds=[" + bounds.left + "," + bounds.top + "," +
                            bounds.right + "," + bounds.bottom + "]"
                    )

                    if (rootPackage == packageName) {
                        targetCandidates.add(Candidate(root, window.id, bounds))
                        root = null
                    }
                } finally {
                    try { root?.recycle() } catch (_: Exception) { }
                    window.recycle()
                }
            }
        } catch (error: Exception) {
            targetCandidates.forEach { try { it.root.recycle() } catch (_: Exception) { } }
            DiagnosticLogger.e("Hooker", "Window enumeration aborted; exception=" + error.javaClass.name)
            return Resolution("WINDOW_ENUMERATION_FAILED", null, -1, null)
        }

        if (targetCandidates.isEmpty()) {
            return Resolution(
                if (unresolvedWindows.isNotEmpty()) "TARGET_WINDOW_ROOT_UNAVAILABLE" else "TARGET_WINDOW_NOT_FOUND",
                null, -1, null
            )
        }

        val ranked = targetCandidates.sortedByDescending { it.area }
        val largest = ranked.first()
        val tiedLargest = ranked.count { it.area == largest.area } > 1
        val unresolvedCouldOutrank = unresolvedWindows.any { unresolved ->
            targetCandidates.any { candidate ->
                overlapsAtLeastHalfOfSmaller(unresolved.bounds, candidate.bounds)
            }
        }

        if (unresolvedCouldOutrank) {
            targetCandidates.forEach { try { it.root.recycle() } catch (_: Exception) { } }
            val blockers = unresolvedWindows.filter { unresolved ->
                targetCandidates.any { candidate ->
                    overlapsAtLeastHalfOfSmaller(unresolved.bounds, candidate.bounds)
                }
            }
                .joinToString(" | ") {
                    "windowId=" + it.windowId + ";area=" + it.area + ";bounds=[" +
                        it.bounds.left + "," + it.bounds.top + "," + it.bounds.right + "," + it.bounds.bottom + "]"
                }
            DiagnosticLogger.w(
                "Hooker",
                "Window resolver deferred: unresolved application window could equal or exceed largest target; blockers=" + blockers
            )
            return Resolution("TARGET_WINDOW_ROOT_UNAVAILABLE", null, -1, null)
        }

        if (tiedLargest) {
            targetCandidates.forEach { try { it.root.recycle() } catch (_: Exception) { } }
            val tied = ranked.filter { it.area == largest.area }.joinToString(" | ") {
                "windowId=" + it.windowId + ";area=" + it.area + ";bounds=[" +
                    it.bounds.left + "," + it.bounds.top + "," + it.bounds.right + "," + it.bounds.bottom + "]"
            }
            DiagnosticLogger.w("Hooker", "Target window largest-area tie; targetPackage=" + packageName + "; candidates=" + tied)
            return Resolution("TARGET_WINDOW_AMBIGUOUS", null, -1, null)
        }

        val selected = largest
        val identityValid = try { selected.root.windowId == selected.windowId } catch (_: Exception) { false }
        val visibleValid = try { selected.root.isVisibleToUser } catch (_: Exception) { false }
        if (!identityValid || !visibleValid || selected.bounds.isEmpty) {
            targetCandidates.forEach { try { it.root.recycle() } catch (_: Exception) { } }
            return Resolution(
                if (!visibleValid) "TARGET_WINDOW_NOT_VISIBLE" else "TARGET_WINDOW_INVALID",
                null, -1, null
            )
        }

        targetCandidates.filter { it !== selected }.forEach {
            try { it.root.recycle() } catch (_: Exception) { }
        }
        DiagnosticLogger.i(
            "Hooker",
            "ChatGPT target accepted by largest-area selection; rootPackage=" + packageName +
                "; windowId=" + selected.windowId +
                "; area=" + selected.area +
                "; windowBounds=[" + selected.bounds.left + "," + selected.bounds.top + "," +
                selected.bounds.right + "," + selected.bounds.bottom + "]"
        )
        return Resolution("FOUND", selected.root, selected.windowId, selected.bounds)
    }
}
