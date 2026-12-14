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
        val state = TraversalLimitTracker(maxNodes, maxDepth)
        if (root == null) {
            return JSONObject().put("captureId", captureId).put("classification", "UNKNOWN")
                .put("rootAvailable", false).put("nodes", nodes)
                .put("nodesVisited", 0).put("nodesTruncated", false)
                .put("depthTruncated", false).put("captureIncomplete", true)
                .put("configuredMaxNodes", maxNodes).put("configuredMaxDepth", maxDepth)
                .put("inaccessibleNodeCount", 0).put("errors", JSONArray().put("Active window root unavailable"))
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
            .put("inaccessibleNodeCount", state.inaccessibleCount)
            .put("errors", errors)
    }

    private fun visit(
        node: AccessibilityNodeInfo, parent: Int, depth: Int, output: JSONArray,
        errors: JSONArray, state: TraversalLimitTracker, unredacted: Boolean
    ) {
        if (!state.enter(depth)) return
        val index = output.length()
        val unavailable = JSONArray()
        fun <T> read(field: String, fallback: T, getter: () -> T): T = try { getter() } catch (error: Exception) {
            state.inaccessibleCount++
            unavailable.put(field)
            errors.put("$field inaccessible at node[$index]: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            fallback
        }
        val bounds = Rect()
        try { node.getBoundsInScreen(bounds) } catch (error: Exception) {
            state.inaccessibleCount++
            unavailable.put("bounds")
            errors.put("bounds inaccessible at node[$index]: ${error.javaClass.simpleName}")
        }
        val password = read("password", false) { node.isPassword }
        val text = read("text", null as CharSequence?) { node.text }
        val description = read("contentDescription", null as CharSequence?) { node.contentDescription }
        val children = read("childCount", 0) { node.childCount }
        val className = read("className", null as String?) { node.className?.toString() }
        val viewId = read("viewIdResourceName", null as String?) { node.viewIdResourceName }
        val visible = read("visibleToUser", false) { node.isVisibleToUser }
        val enabled = read("enabled", false) { node.isEnabled }
        val clickable = read("clickable", false) { node.isClickable }
        val focusable = read("focusable", false) { node.isFocusable }
        val focused = read("focused", false) { node.isFocused }
        val editable = read("editable", false) { node.isEditable }
        val scrollable = read("scrollable", false) { node.isScrollable }
        val longClickable = read("longClickable", false) { node.isLongClickable }
        val selected = read("selected", false) { node.isSelected }
        val checkable = read("checkable", false) { node.isCheckable }
        val checked = read("checked", false) { node.isChecked }
        val actionIds = read("actions", emptyList<Int>()) { node.actionList.map { it.id } }
        output.put(JSONObject()
            .put("captureId", java.util.UUID.randomUUID().toString())
            .put("classification", if (unavailable.length() == 0) "OBSERVED" else "ERROR")
            .put("unavailableFields", unavailable)
            .put("index", index).put("parentIndex", parent).put("depth", depth)
            .put("className", className).put("viewIdResourceName", viewId)
            .put("bounds", JSONObject().put("left", bounds.left).put("top", bounds.top)
                .put("right", bounds.right).put("bottom", bounds.bottom))
            .put("visibleToUser", visible).put("enabled", enabled)
            .put("clickable", clickable).put("focusable", focusable)
            .put("focused", focused).put("editable", editable).put("scrollable", scrollable)
            .put("longClickable", longClickable).put("selected", selected)
            .put("checkable", checkable).put("checked", checked).put("password", password)
            .put("actions", JSONArray(actionIds))
            .put("childCount", children)
            .put("textEvidence", PrivacyRedactor.describe(text, unredacted, password))
            .put("contentDescriptionEvidence", PrivacyRedactor.describe(description, unredacted, password)))
        for (childIndex in 0 until children) {
            if (output.length() >= maxNodes) { state.markNodesTruncated(); break }
            val child = try { node.getChild(childIndex) } catch (error: Exception) {
                state.inaccessibleCount++
                errors.put("child[$childIndex] inaccessible under node[$index]: ${error.javaClass.simpleName}")
                null
            }
            if (child == null) {
                state.inaccessibleCount++
                errors.put("child[$childIndex] unavailable under node[$index]")
                continue
            }
            try { visit(child, index, depth + 1, output, errors, state, unredacted) }
            finally { runCatching { child.recycle() } }
        }
    }

}
