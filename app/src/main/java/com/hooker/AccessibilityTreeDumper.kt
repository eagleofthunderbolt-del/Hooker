package com.hooker

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/** Read-only structural diagnostics. Raw node.text is never logged. */
object AccessibilityTreeDumper {
    private const val TAG = "HookerTree"
    private const val MAX_NODES = 3000
    private const val MAX_DEPTH = 40
    private val safeLabels = setOf(
        "send", "send message", "send prompt", "send message to chatgpt",
        "send message to gemini", "submit", "submit prompt", "stop", "stop generating",
        "copy", "copy response", "regenerate", "edit", "share",
        "more", "more options", "attach", "add attachment",
        "voice", "voice mode", "search", "new chat", "back",
        "close", "cancel", "retry", "read aloud"
    )

    fun dump(packageName: String, root: AccessibilityNodeInfo?) {
        if (root == null) {
            Log.w(TAG, "DUMP package=$packageName root=null")
            return
        }
        Log.i(TAG, "DUMP_BEGIN package=$packageName")
        val snapshot = AccessibilityNodeInfo.obtain(root)
        val count: Int
        try {
            count = visit(snapshot, 0, 0)
        } finally {
            snapshot.recycle()
        }
        Log.i(TAG, "DUMP_END package=$packageName nodes=$count")
    }

    private fun visit(node: AccessibilityNodeInfo, depth: Int, count: Int): Int {
        if (depth > MAX_DEPTH || count >= MAX_NODES) return count
        val nextCount = count + 1
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val rawDescription = node.contentDescription?.toString()
        val description = safeDescription(rawDescription)
        val indent = "  ".repeat(depth.coerceAtMost(12))
        Log.i(
            TAG,
            "$indent node=$nextCount depth=$depth" +
                " class=${node.className ?: "null"}" +
                " viewId=${node.viewIdResourceName ?: "null"}" +
                " contentDescription=$description" +
                " contentDescriptionLength=${rawDescription?.length ?: 0}" +
                " editable=${node.isEditable}" +
                " clickable=${node.isClickable}" +
                " scrollable=${node.isScrollable}" +
                " visible=${node.isVisibleToUser}" +
                " enabled=${node.isEnabled}" +
                " bounds=[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]" +
                " childCount=${node.childCount}"
        )
        var total = nextCount
        for (i in 0 until node.childCount) {
            if (total >= MAX_NODES) {
                Log.w(TAG, "NODE_LIMIT reason=max_nodes")
                break
            }
            val child = node.getChild(i) ?: continue
            try {
                total = visit(child, depth + 1, total)
            } finally {
                child.recycle()
            }
        }
        return total
    }

    private fun safeDescription(value: String?): String {
        if (value == null) return "null"
        return if (value.trim().lowercase() in safeLabels) {
            value.replace("\n", " ").take(80)
        } else {
            "[REDACTED]"
        }
    }
}
