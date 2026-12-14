package com.hooker

internal enum class CaptureStatus {
    IDLE, ARMED, WAITING_FOR_ROOT, CAPTURED, FAILED_ROOT_VALIDATION, FAILED_CAPTURE,
    FAILED_SERVICE_INTERRUPTED, FAILED_SERVICE_STOPPED
}

internal object CaptureEligibility {
    fun isMatchingTarget(eventPackage: String?, rootPackage: String?, targetPackages: Set<String>): Boolean {
        if (eventPackage.isNullOrBlank() || rootPackage.isNullOrBlank()) return false
        return eventPackage == rootPackage && eventPackage in targetPackages
    }
}

internal object CaptureLifecycle {
    fun interruptionStatus(current: CaptureStatus): CaptureStatus =
        if (current == CaptureStatus.ARMED || current == CaptureStatus.WAITING_FOR_ROOT) {
            CaptureStatus.FAILED_SERVICE_INTERRUPTED
        } else {
            current
        }
}

internal class RootRetryPolicy(private val maxAttempts: Int = 5) {
    init { require(maxAttempts > 0) { "maxAttempts must be positive" } }
    var attemptCount: Int = 0
        private set
    fun recordFailure(): Boolean {
        if (attemptCount < maxAttempts) attemptCount++
        return attemptCount >= maxAttempts
    }
    fun reset() { attemptCount = 0 }
}
