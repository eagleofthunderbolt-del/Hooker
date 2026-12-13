package com.hooker

import android.accessibilityservice.AccessibilityService
import android.database.StaleDataException
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Locale

/**
 * Bounded, read-only DeepSeek extraction. A scan is tied to the expected application
 * window, prunes off-window and above-composer branches, and retries one stale snapshot.
 */
internal class DeepSeekSourceAdapter(
    private val service: AccessibilityService
) {
    companion object {
        private const val SOURCE_PACKAGE = "com.deepseek.chat"
        private const val REGENERATE = "regenerate"
        private const val MAX_DISCOVERED = 256
        private const val MAX_DEPTH = 32
        private const val MAX_ANCESTORS = 6
        private const val MIN_PAYLOAD_CHARS = 50
        private const val MAX_PAYLOAD_CHARS = 4_000
        private const val BOTTOM_REGION_FRACTION = 0.70f
        private val ignoredLabels = setOf(
            "copy", "read aloud", "share", "regenerate", "send",
            "good response", "bad response", "edit", "retry"
        )
    }

    private class StaleScan : RuntimeException()
    private class IncompleteScan(val reason: String) : RuntimeException()

    private data class Entry(val node: AccessibilityNodeInfo, val depth: Int)

    private class Budget {
        var discovered = 0
        fun take() {
            discovered++
            if (discovered > MAX_DISCOVERED) {
                throw IncompleteScan("MAX_DISCOVERED_256")
            }
        }
    }

    fun extractLatestMessage(expectedWindow: AdapterWindow): String? {
        if (expectedWindow.packageName != SOURCE_PACKAGE || !expectedWindow.hasValidBounds) {
            return null
        }

        repeat(2) { attempt ->
            var root: AccessibilityNodeInfo? = null
            try {
                val activeRoot = guarded { service.rootInActiveWindow }
                    ?: throw IncompleteScan("ACTIVE_ROOT_UNAVAILABLE")
                root = activeRoot
                val packageName = guarded { activeRoot.packageName?.toString() }
                val windowId = guarded { activeRoot.windowId }
                if (packageName != SOURCE_PACKAGE || windowId != expectedWindow.windowId) {
                    throw IncompleteScan("ACTIVE_WINDOW_IDENTITY_MISMATCH")
                }
                return scan(activeRoot, expectedWindow)
            } catch (_: StaleDataException) {
                DiagnosticLogger.w(
                    "Hooker",
                    "DeepSeek extraction snapshot stale; retry=${attempt + 1}/2"
                )
                if (attempt == 1) return null
            } catch (error: IncompleteScan) {
                DiagnosticLogger.w("Hooker", "DeepSeek extraction failed closed; reason=${error.reason}")
                return null
            } catch (_: StaleScan) {
                DiagnosticLogger.w("Hooker", "DeepSeek extraction snapshot stale; retry=${attempt + 1}/2")
                if (attempt == 1) return null
            } catch (error: Exception) {
                DiagnosticLogger.w(
                    "Hooker",
                    "DeepSeek extraction failed closed; exception=${error.javaClass.simpleName}"
                )
                return null
            } finally {
                try {
                    root?.let { guarded { it.recycle() } }
                } catch (_: Exception) {
                    // A stale snapshot is already discarded; recycling is best-effort.
                }
            }
        }
        return null
    }

    private fun scan(root: AccessibilityNodeInfo, expectedWindow: AdapterWindow): String {
        val windowBounds = expectedWindow.asRect()
        val bottomRegionTop = windowBounds.top +
            (windowBounds.height() * BOTTOM_REGION_FRACTION).toInt()
        val budget = Budget()
        val queue = ArrayDeque<Entry>()
        var composerTop: Int? = null
        var composerCount = 0
        var regenerateCount = 0
        var regenerateNode: AccessibilityNodeInfo? = null

        queue.addLast(Entry(guarded { AccessibilityNodeInfo.obtain(root) }, 0))
        try {
            while (queue.isNotEmpty()) {
                val entry = queue.removeFirst()
                val node = entry.node
                try {
                    if (entry.depth > MAX_DEPTH) {
                        throw IncompleteScan("MAX_DEPTH")
                    }
                    budget.take()

                    val bounds = Rect().also { rect -> guarded { node.getBoundsInScreen(rect) } }
                    val visible = guarded { node.isVisibleToUser }
                    val intersectsWindow = !bounds.isEmpty && Rect.intersects(windowBounds, bounds)

                    // Keep the root as a traversal anchor. Every descendant must
                    // intersect the target window and overlap the bottom 30% region.
                    if (entry.depth > 0 &&
                        (!visible || !intersectsWindow || bounds.bottom <= bottomRegionTop ||
                            (composerTop != null && bounds.bottom <= composerTop!!)
                    )) {
                        continue
                    }

                    val className = guarded { node.className?.toString() }
                    val editable = guarded { node.isEditable }
                    val enabled = guarded { node.isEnabled }
                    if (className == "android.widget.EditText" && editable && enabled && visible) {
                        composerCount++
                        if (composerCount > 1) throw IncompleteScan("COMPOSER_AMBIGUOUS")
                        composerTop = bounds.top
                    }

                    val description = guarded { node.contentDescription?.toString() }
                    val text = guarded { node.text?.toString() }
                    if (description?.trim()?.lowercase(Locale.ROOT) == REGENERATE ||
                        text?.trim()?.lowercase(Locale.ROOT) == REGENERATE
                    ) {
                        regenerateCount++
                        if (regenerateCount > 1) throw IncompleteScan("REGENERATE_ACTION_AMBIGUOUS")
                        regenerateNode = guarded { AccessibilityNodeInfo.obtain(node) }
                    }

                    val childCount = guarded { node.childCount }
                    for (index in 0 until childCount) {
                        if (budget.discovered + queue.size >= MAX_DISCOVERED) {
                            throw IncompleteScan("MAX_DISCOVERED_256")
                        }
                        val child = guarded { node.getChild(index) }
                            ?: throw IncompleteScan("CHILD_UNAVAILABLE")
                        queue.addLast(Entry(child, entry.depth + 1))
                    }
                } finally {
                    try { guarded { node.recycle() } } catch (_: Exception) { }
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                try { guarded { queue.removeFirst().node.recycle() } } catch (_: Exception) { }
            }
        }

        if (composerCount != 1 || composerTop == null) {
            try { regenerateNode?.let { guarded { it.recycle() } } } catch (_: Exception) { }
            throw IncompleteScan("COMPOSER_NOT_UNIQUE")
        }
        val action = regenerateNode
            ?: throw IncompleteScan("REGENERATE_ACTION_NOT_FOUND")
        if (regenerateCount != 1) {
            try { guarded { action.recycle() } } catch (_: Exception) { }
            throw IncompleteScan("REGENERATE_ACTION_NOT_UNIQUE")
        }

        try {
            var ancestor = guarded { action.parent }
            var level = 0
            while (ancestor != null && level < MAX_ANCESTORS) {
                level++
                val current = ancestor
                val next: AccessibilityNodeInfo?
                try {
                    val bounds = Rect().also { rect -> guarded { current.getBoundsInScreen(rect) } }
                    val visible = guarded { current.isVisibleToUser }
                    if (visible && !bounds.isEmpty && Rect.intersects(windowBounds, bounds) &&
                        bounds.bottom > composerTop!!
                    ) {
                        val extracted = collectText(current, windowBounds, composerTop!!, budget)
                        if (extracted.length in MIN_PAYLOAD_CHARS..MAX_PAYLOAD_CHARS) {
                            val digest = sha256(extracted)
                            DiagnosticLogger.i(
                                "Hooker",
                                "DeepSeek extraction accepted; sha256=$digest; chars=${extracted.length}"
                            )
                            return extracted
                        }
                    }
                    next = guarded { current.parent }
                } finally {
                    try { guarded { current.recycle() } } catch (_: Exception) { }
                }
                ancestor = next
            }
        } finally {
            try { guarded { action.recycle() } } catch (_: Exception) { }
        }
        throw IncompleteScan("VALIDATED_MESSAGE_CONTAINER_NOT_FOUND")
    }

    private fun collectText(
        container: AccessibilityNodeInfo,
        windowBounds: Rect,
        composerTop: Int,
        budget: Budget
    ): String {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(guarded { AccessibilityNodeInfo.obtain(container) })
        val chunks = linkedSetOf<String>()
        try {
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                try {
                    budget.take()
                    val bounds = Rect().also { rect -> guarded { node.getBoundsInScreen(rect) } }
                    val visible = guarded { node.isVisibleToUser }
                    if (!visible || bounds.isEmpty || !Rect.intersects(windowBounds, bounds) ||
                        bounds.bottom <= composerTop
                    ) continue

                    val description = guarded { node.contentDescription?.toString() }
                    val ownText = guarded { node.text?.toString() }
                    val normalizedDescription = description?.trim()?.lowercase(Locale.ROOT)
                    val normalizedText = ownText?.trim()?.lowercase(Locale.ROOT)
                    if (normalizedDescription in ignoredLabels || normalizedText in ignoredLabels) {
                        continue
                    }

                    if (!ownText.isNullOrBlank()) {
                        chunks.add(ownText.trim())
                        continue
                    }

                    val childCount = guarded { node.childCount }
                    for (index in 0 until childCount) {
                        if (budget.discovered + queue.size >= MAX_DISCOVERED) {
                            throw IncompleteScan("MAX_DISCOVERED_256")
                        }
                        val child = guarded { node.getChild(index) }
                            ?: throw IncompleteScan("CHILD_UNAVAILABLE")
                        queue.addLast(child)
                    }
                } finally {
                    try { guarded { node.recycle() } } catch (_: Exception) { }
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                try { guarded { queue.removeFirst().recycle() } } catch (_: Exception) { }
            }
        }
        return chunks.joinToString("\n").trim()
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    private inline fun <T> guarded(block: () -> T): T {
        try {
            return block()
        } catch (error: StaleDataException) {
            throw error
        }
    }
}
