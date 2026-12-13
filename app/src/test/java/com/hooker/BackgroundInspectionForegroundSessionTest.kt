package com.hooker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundInspectionForegroundSessionTest {
    @Test fun armsOnceWhenHookerEntersForeground() {
        val session = BackgroundInspectionForegroundSession()
        assertTrue(session.onWindowStateChanged("com.hooker"))
        assertFalse(session.onWindowStateChanged("com.hooker"))
        assertTrue(session.isHookerForeground())
    }

    @Test fun anotherPackageEndsSessionAndAllowsNextHookerEntry() {
        val session = BackgroundInspectionForegroundSession()
        assertTrue(session.onWindowStateChanged("com.hooker"))
        assertFalse(session.onWindowStateChanged("com.openai.chatgpt"))
        assertFalse(session.isHookerForeground())
        assertTrue(session.onWindowStateChanged("com.hooker"))
    }

    @Test fun resetAllowsFreshSession() {
        val session = BackgroundInspectionForegroundSession()
        assertTrue(session.onWindowStateChanged("com.hooker"))
        session.reset()
        assertFalse(session.isHookerForeground())
        assertTrue(session.onWindowStateChanged("com.hooker"))
    }

    @Test fun contentEventsDoNotChangeSessionBecauseOnlyWindowStateIsFed() {
        val session = BackgroundInspectionForegroundSession()
        assertTrue(session.onWindowStateChanged("com.hooker"))
        // The service deliberately does not feed TYPE_WINDOW_CONTENT_CHANGED here.
        assertTrue(session.isHookerForeground())
        assertFalse(session.onWindowStateChanged("com.hooker"))
    }
}
