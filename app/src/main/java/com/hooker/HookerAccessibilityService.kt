package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import android.graphics.Rect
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

        fun configureTargetPackages(packages: Set<String>, chatGptPackage: String?) {
            targetPackages = packages.toSet()
            configuredChatGptPackage = chatGptPackage
        }

        fun armChatGptTreeDump(): Boolean =
            activeService?.armChatGptCaptureInternal(lastMessageOnly = false) ?: false

        fun armChatGptLastMessageDump(): Boolean =
            activeService?.armChatGptCaptureInternal(lastMessageOnly = true) ?: false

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
    private var transferEngine: TransferEngine? = null

    private enum class ChatGptCaptureMode { TREE, LAST_MESSAGE }

    private val chatGptCapturePoll = object : Runnable {
        override fun run() {
            pollForChatGptCapture()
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
        DiagnosticLogger.i(TAG, "Tree dump armed. Target packages=" + targetPackages + ".")
        return true
    }

 
    /**
     * Arms a bounded poll. Capture only after ChatGPT itself is the active window
     * and a visible, focused editable control is present. A visible EditText alone
     * is not treated as proof that the keyboard is open.
     */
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
        latestChatGptCaptureStatus = "ARMED_WAITING_FOR_FOCUSED_COMPOSER"
        DiagnosticLogger.i(TAG, "ChatGPT diagnostic armed for package=" + packageName + "; polling every 500ms for up to 60s")
        mainHandler.post(chatGptCapturePoll)
        return true
    }

    private fun pollForChatGptCapture() {
        val mode = chatGptCaptureMode ?: return
        val packageName = configuredChatGptPackage
        if (packageName.isNullOrBlank()) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_CHATGPT_PACKAGE_NOT_DETECTED"
            return
        }

        if (SystemClock.elapsedRealtime() >= chatGptCaptureDeadline) {
            chatGptCaptureMode = null
            latestChatGptCaptureStatus = "FAILED_TIMEOUT_WAITING_FOR_FOCUSED_COMPOSER"
            DiagnosticLogger.w(TAG, "ChatGPT diagnostic polling timed out; no focused visible editable node was found")
            Toast.makeText(this, "Hooker: ChatGPT capture timed out", Toast.LENGTH_LONG).show()
            return
        }

        var capturedRoot: AccessibilityNodeInfo? = null
        var contextScan: ContextLimitIndicatorScanner.Result? = null
        val root = rootInActiveWindow
        try {
            if (root?.packageName?.toString() == packageName) {
                contextScan = ContextLimitIndicatorScanner.scan(root)
                val composerFocused = containsFocusedVisibleEditableNode(root, 0, intArrayOf(1_500))
                // A visible context-limit banner is itself a valid capture trigger;
                // otherwise wait until the user focuses a visible editable composer.
                if (composerFocused || contextScan?.hasIndicator == true) {
                    capturedRoot = AccessibilityNodeInfo.obtain(root)
                }
            }
        } finally {
            root?.recycle()
        }

        if (capturedRoot != null) {
            try {
                val dump = if (mode == ChatGptCaptureMode.LAST_MESSAGE) {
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
                latestDump = dump + "\\n\\n" + contextReport
                latestChatGptCaptureStatus = when {
                    contextScan?.hasIndicator == true -> "CAPTURED_CONTEXT_LIMIT_INDICATOR"
                    mode == ChatGptCaptureMode.LAST_MESSAGE && dump.startsWith("CHATGPT_MESSAGE_LIST_NOT_FOUND") ->
                        "CAPTURED_TREE_MESSAGE_CONTAINER_UNKNOWN"
                    else -> "CAPTURED"
                }
                chatGptCaptureMode = null
                DiagnosticLogger.i(TAG, "ChatGPT diagnostic captured; mode=" + mode + "; chars=" + dump.length)
                Toast.makeText(this, "Hooker: ChatGPT diagnostic captured", Toast.LENGTH_LONG).show()
                return
            } finally {
                capturedRoot.recycle()
            }
        }

        mainHandler.postDelayed(chatGptCapturePoll, 500L)
    }

    private fun containsFocusedVisibleEditableNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        budget: IntArray
    ): Boolean {
        if (depth > 30 || budget[0]-- <= 0) return false

        val className = node.className?.toString().orEmpty()
        val editable = node.isEditable || className.endsWith("EditText")
        if (editable && node.isVisibleToUser && node.isFocused) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() > 0 && bounds.height() > 0) return true
        }

        for (index in 0 until node.childCount) {
            if (budget[0] <= 0) return false
            val child = node.getChild(index) ?: continue
            try {
                if (containsFocusedVisibleEditableNode(child, depth + 1, budget)) return true
            } finally {
                child.recycle()
            }
        }
        return false
    }

    private fun startDeepSeekTestInternal(): Boolean {
        if (transferEngine?.isRunning == true) {
            latestTransferStatus = "FAILED_TRANSFER_ALREADY_RUNNING"
            return false
        }
        latestTransferStatus = "RUNNING"
        val engine = TransferEngine(this) { result ->
            latestTransferStatus = result
            DiagnosticLogger.i(TAG, "DeepSeek transfer result=" + result)
            Toast.makeText(this, "Hooker: " + result, Toast.LENGTH_LONG).show()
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
                val result = ChatGptDestinationAdapter.send(root, pendingChatGPTPayload.orEmpty())
                pendingChatGPTPayload = null
                latestCrossAppStatus = result
                DiagnosticLogger.i(TAG, "Cross-app transfer stopped safely: " + result)
                Toast.makeText(this, "Hooker: " + result, Toast.LENGTH_LONG).show()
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

        dumpArmed = false
        val root = rootInActiveWindow
        try {
            latestDump = AccessibilityTreeDumper.dump(packageName, root)
        } finally {
            root?.recycle()
        }
        DiagnosticLogger.i(TAG, "Diagnostic tree captured; chars=" + (latestDump?.length ?: 0))
    }

    override fun onInterrupt() {
        transferEngine?.cancel()
        DiagnosticLogger.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        dumpArmed = false
        lastMessageDumpArmed = false
        crossAppTransferArmed = false
        chatGptCaptureMode = null
        mainHandler.removeCallbacks(chatGptCapturePoll)
        pendingChatGPTPayload = null
        transferEngine?.cancel()
        transferEngine = null
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
