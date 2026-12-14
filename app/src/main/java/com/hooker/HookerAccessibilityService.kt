package com.hooker

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Diagnostic-only service: no clicks, typing, launching, or submissions. */
class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "Hooker"
        private const val MAX_ROOT_ATTEMPTS = 5
        @Volatile private var activeService: HookerAccessibilityService? = null
        @Volatile private var targetPackages: Set<String> = emptySet()
        @Volatile var latestDump: String? = null
            private set
        @Volatile internal var latestCaptureStatus: CaptureStatus = CaptureStatus.IDLE
            private set
        fun configureTargetPackages(packages: Set<String>) { targetPackages = packages.toSet() }
        fun armTreeDump(): Boolean = activeService?.armDump() ?: false
        fun isConnected(): Boolean = activeService != null
    }

    @Volatile private var dumpArmed = false
    private val rootRetryPolicy = RootRetryPolicy(MAX_ROOT_ATTEMPTS)

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        Log.i(TAG, "Diagnostic service connected; read-only mode")
    }

    private fun armDump(): Boolean {
        if (targetPackages.isEmpty()) {
            Log.w(TAG, "No installed ChatGPT/DeepSeek launcher packages detected")
            return false
        }
        latestDump = null
        latestCaptureStatus = CaptureStatus.ARMED
        rootRetryPolicy.reset()
        dumpArmed = true
        Log.i(TAG, "Tree dump armed. Target packages=$targetPackages. Switch to ChatGPT or DeepSeek.")
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!dumpArmed || event == null) return
        val packageName = event.packageName?.toString() ?: return
        val targets = targetPackages
        if (packageName !in targets) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val root = try {
            rootInActiveWindow
        } catch (error: Exception) {
            recordRootFailure("root_access_exception")
            Log.e(TAG, "Could not obtain active accessibility root", error)
            return
        }
        if (root == null) {
            recordRootFailure("root_unavailable")
            return
        }
        try {
            val rootPackage = root.packageName?.toString()
            if (!CaptureEligibility.isMatchingTarget(packageName, rootPackage, targets)) {
                recordRootFailure("root_package_mismatch")
                return
            }
            dumpArmed = false
            latestDump = AccessibilityTreeDumper.dump(packageName, root)
            latestCaptureStatus = CaptureStatus.CAPTURED
            Log.i(TAG, "Diagnostic tree captured in memory; chars=${latestDump?.length ?: 0}")
        } catch (error: Exception) {
            dumpArmed = false
            latestDump = null
            latestCaptureStatus = CaptureStatus.FAILED_CAPTURE
            Log.e(TAG, "Read-only tree capture failed; no diagnostic output retained", error)
        } finally {
            root.recycle()
        }
    }

    private fun recordRootFailure(reason: String) {
        val terminal = rootRetryPolicy.recordFailure()
        if (terminal) {
            dumpArmed = false
            latestCaptureStatus = CaptureStatus.FAILED_ROOT_VALIDATION
            Log.e(TAG, "Capture stopped after ${rootRetryPolicy.attemptCount} qualifying events; reason=$reason")
        } else {
            latestCaptureStatus = CaptureStatus.WAITING_FOR_ROOT
            Log.w(TAG, "Target root not ready; retaining capture arm. attempt=${rootRetryPolicy.attemptCount}/$MAX_ROOT_ATTEMPTS reason=$reason")
        }
    }

    override fun onInterrupt() {
        if (dumpArmed) {
            dumpArmed = false
            rootRetryPolicy.reset()
            latestDump = null
            latestCaptureStatus = CaptureLifecycle.interruptionStatus(latestCaptureStatus)
            Log.w(TAG, "Accessibility service interrupted while capture was armed; capture disarmed")
        } else {
            Log.w(TAG, "Accessibility service interrupted; no capture was armed")
        }
    }

    override fun onDestroy() {
        if (activeService === this) {
            if (dumpArmed) {
                latestCaptureStatus = CaptureStatus.FAILED_SERVICE_STOPPED
                Log.w(TAG, "Accessibility service stopped while a diagnostic capture was armed")
            }
            activeService = null
        }
        dumpArmed = false
        super.onDestroy()
    }
}
