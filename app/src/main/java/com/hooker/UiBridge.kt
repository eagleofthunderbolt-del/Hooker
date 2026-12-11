package com.hooker

import android.view.accessibility.AccessibilityNodeInfo
import android.os.Build
import java.util.Locale

/**
 * Fail-closed accessibility helpers. Android does not expose a universal
 * "assistant message" role, so an app adapter must expose a recognizable
 * role marker before text can be treated as an assistant response.
 */
object UiBridge {
    const val PACKAGE_A = "com.openai.chatgpt"
    const val PACKAGE_B = "com.google.android.apps.bard"

    private val assistantMarkers = listOf("assistant", "model response", "assistant message")
    private val sendLabels = setOf("send", "send message")

    fun extractLatestAssistantMessage(
        activePackage: String?,
        requestedPackage: String,
        root: AccessibilityNodeInfo?
    ): String? {
        if (activePackage != requestedPackage || root == null) return null
        val candidates = mutableListOf<String>()
        collectAssistantText(root, false, candidates)
        return candidates.lastOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun collectAssistantText(
        node: AccessibilityNodeInfo,
        assistantContext: Boolean,
        output: MutableList<String>
    ) {
        if (!node.isVisibleToUser) return
        val metadata = listOfNotNull(
            node.viewIdResourceName,
            node.contentDescription?.toString(),
            (if (Build.VERSION.SDK_INT >= 28) node.roleDescription?.toString() else null)
        ).joinToString(" ").lowercase(Locale.ROOT)
        val markedAssistant = assistantContext || assistantMarkers.any(metadata::contains)

        val text = node.text?.toString()?.trim().orEmpty()
        if (markedAssistant && text.isNotEmpty() && !node.isEditable) output.add(text)

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collectAssistantText(child, markedAssistant, output)
            } finally {
                child.recycle()
            }
        }
    }

    fun findComposer(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isVisibleToUser && root.isEditable && root.isEnabled) {
            return AccessibilityNodeInfo.obtain(root)
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val found = try { findComposer(child) } finally { child.recycle() }
            if (found != null) return found
        }
        return null
    }

    fun findExplicitSendControl(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val label = sequenceOf(
            root.text?.toString(),
            root.contentDescription?.toString()
        ).filterNotNull().joinToString(" ").trim().lowercase(Locale.ROOT)
        if (root.isVisibleToUser && root.isEnabled && label in sendLabels) {
            return AccessibilityNodeInfo.obtain(root)
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val found = try { findExplicitSendControl(child) } finally { child.recycle() }
            if (found != null) return found
        }
        return null
    }
}
