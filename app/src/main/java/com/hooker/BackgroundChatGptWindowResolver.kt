package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** Resolves ChatGPT from an inactive app window only while Hooker owns the active window. */
internal object BackgroundChatGptWindowResolver {
    data class Resolution(
        val status: String,
        val root: AccessibilityNodeInfo?,
        val windowId: Int,
        val bounds: Rect?,
        val isActive: Boolean? = null,
        val isFocused: Boolean? = null
    )
    private data class Candidate(
        val root: AccessibilityNodeInfo,
        val windowId: Int,
        val bounds: Rect,
        val isActive: Boolean,
        val isFocused: Boolean
    )

    internal fun isEligibleInactiveTargetWindow(
        rootPackage: String?, expectedPackage: String, isApplicationWindow: Boolean,
        isActive: Boolean, isVisible: Boolean, rootWindowId: Int, windowId: Int, hasNonEmptyBounds: Boolean
    ): Boolean = rootPackage == expectedPackage && isApplicationWindow && !isActive &&
        isVisible && rootWindowId == windowId && hasNonEmptyBounds

    fun resolve(service: AccessibilityService, expectedPackage: String): Resolution {
        if (expectedPackage.isBlank() || expectedPackage == "com.hooker")
            return Resolution("INVALID_TARGET_PACKAGE", null, -1, null)
        val activeRoot = try { service.rootInActiveWindow } catch (_: Exception) { null }
        val hookerForeground = try { activeRoot?.packageName?.toString() == "com.hooker" }
            catch (_: Exception) { false } finally { activeRoot?.recycle() }
        if (!hookerForeground) return Resolution("HOOKER_NOT_FOREGROUND", null, -1, null)
        val available = try { service.windows } catch (_: Exception) {
            return Resolution("WINDOW_ENUMERATION_FAILED", null, -1, null)
        }
        val candidates = mutableListOf<Candidate>()
        var unresolved = 0
        try {
            for (window in available) {
                var root: AccessibilityNodeInfo? = null
                try {
                    if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val bounds = Rect().also(window::getBoundsInScreen)
                    root = try { window.root } catch (_: Exception) { null }
                    val rootPackage = try { root?.packageName?.toString() } catch (_: Exception) { null }
                    if (root == null || rootPackage.isNullOrBlank()) { unresolved++; continue }
                    val eligible = isEligibleInactiveTargetWindow(
                        rootPackage, expectedPackage, true, window.isActive, root.isVisibleToUser,
                        root.windowId, window.id, !bounds.isEmpty
                    )
                    if (eligible) {
                        candidates += Candidate(root, window.id, Rect(bounds), window.isActive, window.isFocused)
                        root = null
                    }
                } finally { root?.recycle(); window.recycle() }
            }
        } catch (error: Exception) {
            candidates.forEach { it.root.recycle() }
            return Resolution("WINDOW_ENUMERATION_FAILED:" + error.javaClass.simpleName, null, -1, null)
        }
        if (unresolved > 0) { candidates.forEach { it.root.recycle() }; return Resolution("UNRESOLVED_APPLICATION_WINDOWS:" + unresolved, null, -1, null) }
        if (candidates.isEmpty()) return Resolution("INACTIVE_CHATGPT_WINDOW_NOT_FOUND", null, -1, null)
        if (candidates.size != 1) { candidates.forEach { it.root.recycle() }; return Resolution("INACTIVE_CHATGPT_WINDOW_AMBIGUOUS:" + candidates.size, null, -1, null) }
        val selected = candidates.single()
        return Resolution(
            "FOUND_INACTIVE_CHATGPT_WINDOW", selected.root, selected.windowId,
            selected.bounds, selected.isActive, selected.isFocused
        )
    }
}
