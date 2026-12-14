package com.hooker.diagnostics

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

class AccessibilityCollector(
    private val maxNodes: Int = 1200,
    private val maxDepth: Int = 60
) {
    fun snapshot(root: AccessibilityNodeInfo?, session: CaptureSession): JSONObject {
        val captureId = java.util.UUID.randomUUID().toString()
        val nodes = JSONArray()
        val errors = JSONArray()
        val state = Traversal()
        if (root == null) {
            return JSONObject().put("captureId", captureId).put("classification", "UNKNOWN")
                .put("rootAvailable", false).put("nodes", nodes)
                .put("nodesVisited", 0).put("nodesTruncated", false)
                .put("depthTruncated", false).put("captureIncomplete", true)
                .put("configuredMaxNodes", maxNodes).put("configuredMaxDepth", maxDepth)
                .put("errors", JSONArray().put("Active window root unavailable"))
        }
        visit(root, -1, 0, nodes, errors, state, session.unredactedAuthorized)
        val incomplete = state.nodesTruncated || state.depthTruncated || errors.length() > 0
        return JSONObject()
            .put("captureId", captureId)
            .put("classification", if (incomplete) "UNKNOWN" else "OBSERVED")
            .put("rootAvailable", true).put("nodes", nodes)
            .put("nodesVisited", state.visited).put("nodesEmitted", nodes.length())
            .put("nodesTruncated", state.nodesTruncated)
            .put("depthTruncated", state.depthTruncated)
            .put("captureIncomplete", incomplete)
            .put("configuredMaxNodes", maxNodes).put("configuredMaxDepth", maxDepth)
            .put("inaccessibleNodeCount", state.inaccessible)
            .put("errors", errors)
    }

    private fun visit(
        node: AccessibilityNodeInfo, parent: Int, depth: Int, output: JSONArray,
        errors: JSONArray, state: Traversal, unredacted: Boolean
    ) {
        if (output.length() >= maxNodes) { state.nodesTruncated = true; return }
        if (depth > maxDepth) { state.depthTruncated = true; return }
        state.visited++
        val index = output.length()
        val bounds = Rect()
        try { node.getBoundsInScreen(bounds) } catch (error: Exception) {
            errors.put("bounds node[$index]: ${error.javaClass.simpleName}")
        }
        val text = runCatching { node.text }.getOrElse {
            state.inaccessible++
            errors.put("text inaccessible node[$index]: ${it.javaClass.simpleName}")
            null
        }
        val description = runCatching { node.contentDescription }.getOrElse {
            state.inaccessible++
            errors.put("contentDescription inaccessible node[$index]: ${it.javaClass.simpleName}")
            null
        }
        val children = runCatching { node.childCount }.getOrElse {
            state.inaccessible++
            errors.put("childCount inaccessible node[$index]: ${it.javaClass.simpleName}")
            0
        }
        output.put(JSONObject()
            .put("captureId", java.util.UUID.randomUUID().toString())
            .put("index", index).put("parentIndex", parent).put("depth", depth)
            .put("className", runCatching { node.className?.toString() }.getOrNull())
            .put("viewIdResourceName", runCatching { node.viewIdResourceName }.getOrNull())
            .put("bounds", JSONObject().put("left", bounds.left).put("top", bounds.top)
                .put("right", bounds.right).put("bottom", bounds.bottom))
            .put("visibleToUser", runCatching { node.isVisibleToUser }.getOrDefault(false))
            .put("enabled", runCatching { node.isEnabled }.getOrDefault(false))
            .put("clickable", runCatching { node.isClickable }.getOrDefault(false))
            .put("focusable", runCatching { node.isFocusable }.getOrDefault(false))
            .put("focused", runCatching { node.isFocused }.getOrDefault(false))
            .put("editable", runCatching { node.isEditable }.getOrDefault(false))
            .put("scrollable", runCatching { node.isScrollable }.getOrDefault(false))
            .put("childCount", children)
            .put("textEvidence", PrivacyRedactor.describe(text, unredacted))
            .put("contentDescriptionEvidence", PrivacyRedactor.describe(description, unredacted)))
        for (childIndex in 0 until children) {
            if (output.length() >= maxNodes) { state.nodesTruncated = true; break }
            val child = try { node.getChild(childIndex) } catch (error: Exception) {
                state.inaccessible++
                errors.put("child[$childIndex] inaccessible under node[$index]: ${error.javaClass.simpleName}")
                null
            }
            if (child == null) {
                state.inaccessible++
                errors.put("child[$childIndex] unavailable under node[$index]")
                continue
            }
            try { visit(child, index, depth + 1, output, errors, state, unredacted) }
            finally { runCatching { child.recycle() } }
        }
    }

    private class Traversal {
        var visited = 0
        var inaccessible = 0
        var nodesTruncated = false
        var depthTruncated = false
    }
}
