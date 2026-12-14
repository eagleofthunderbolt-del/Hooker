package com.hooker.diagnostics

/** Rate-limits expensive hierarchy snapshots without dropping the underlying event journal. */
class SnapshotThrottle(private val intervalMs: Long = 500L) {
    private val lastCapture = mutableMapOf<String, Long>()
    @Synchronized
    fun shouldCapture(key: String, elapsedRealtimeMs: Long): Boolean {
        val previous = lastCapture[key]
        if (previous != null && elapsedRealtimeMs - previous < intervalMs) return false
        lastCapture[key] = elapsedRealtimeMs
        return true
    }
}
