package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/** Accessibility bridge for diagnostics and the explicitly user-triggered transfers. */
class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"

        @Volatile private var activeService: HookerAccessibilityService? = null
        @Volatile private var targetPackages: Set<String> = emptySet()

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

        fun configureTargetPackages(packages: Set<String>) {
            targetPackages = packages.toSet()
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
    private var transferEngine: TransferEngine? = null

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
        pendingChatGPTPayload = null
        transferEngine?.cancel()
        transferEngine = null
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
