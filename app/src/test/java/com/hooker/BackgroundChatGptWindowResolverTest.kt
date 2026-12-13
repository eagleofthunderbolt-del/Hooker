package com.hooker

import android.graphics.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundChatGptWindowResolverTest {
    @Test fun onlyVisibleInactiveChatGptApplicationWindowIsEligible() {
        val bounds = Rect(0, 0, 500, 800)
        fun eligible(pkg: String? = "com.openai.chatgpt", app: Boolean = true, active: Boolean = false,
            visible: Boolean = true, rootId: Int = 7, windowId: Int = 7, rect: Rect = bounds) =
            BackgroundChatGptWindowResolver.isEligibleInactiveTargetWindow(
                pkg, "com.openai.chatgpt", app, active, visible, rootId, windowId, rect
            )
        assertTrue(eligible())
        assertFalse(eligible(active = true))
        assertFalse(eligible(app = false))
        assertFalse(eligible(pkg = "com.hooker"))
        assertFalse(eligible(visible = false))
        assertFalse(eligible(rootId = 8))
        assertFalse(eligible(windowId = 8))
        assertFalse(eligible(rect = Rect()))
    }
}
