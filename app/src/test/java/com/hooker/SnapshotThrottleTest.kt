package com.hooker.diagnostics

import org.junit.Assert.*
import org.junit.Test

class SnapshotThrottleTest {
    @Test fun throttlesSnapshotsPerWindowWithoutChangingSessionState() {
        val throttle = SnapshotThrottle(500L)
        assertTrue(throttle.shouldCapture("app:1", 1000L))
        assertFalse(throttle.shouldCapture("app:1", 1200L))
        assertTrue(throttle.shouldCapture("app:2", 1200L))
        assertTrue(throttle.shouldCapture("app:1", 1500L))
    }
}
