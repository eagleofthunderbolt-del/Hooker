package com.hooker

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Local-only diagnostics. Visible text is never stored, only its length and SHA-256. */
class AccessibilityDiagnostics(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, FILE_NAME)

    @Synchronized
    fun record(event: AccessibilityEvent, root: AccessibilityNodeInfo?) {
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in TARGET_PACKAGES) return
        val now = SystemClock.elapsedRealtime()
        val key = "$packageName:${event.eventType}"
        val previous = lastRecorded[key] ?: 0L
        if (now - previous < EVENT_THROTTLE_MS) return
        lastRecorded[key] = now

        val record = JSONObject()
            .put("capturedAtEpochMs", System.currentTimeMillis())
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("targetAppVersion", runCatching {
                appContext.packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
            }.getOrDefault("unknown"))
            .put("packageName", packageName)
            .put("windowId", event.windowId)
            .put("eventType", event.eventType)
            .put("eventTypeName", eventTypeName(event.eventType))
            .put("contentChangeTypes", event.contentChangeTypes)
            .put("scrollX", event.scrollX)
            .put("scrollY", event.scrollY)
            .put("fromIndex", event.fromIndex)
            .put("toIndex", event.toIndex)
            .put("itemCount", event.itemCount)
            .put("textItemCount", event.text?.size ?: 0)
            .put("eventTextFingerprints", JSONArray().apply {
                event.text?.forEach { put(fingerprint(it?.toString().orEmpty())) }
            })
            .put("rootAvailable", root != null)
            .put("nodes", JSONArray())

        root?.let { appendNodeTree(it, -1, 0, record.getJSONArray("nodes")) }
        appendBounded(record.toString())
    }

    @Synchronized
    fun export(): String {
        if (!file.exists() || file.length() == 0L) return ""
        return buildString {
            appendLine("Hooker accessibility diagnostics")
            appendLine("Privacy: visible text is redacted; only lengths and SHA-256 fingerprints are stored.")
            appendLine("Packages: ${TARGET_PACKAGES.joinToString()}")
            appendLine("Android SDK: ${Build.VERSION.SDK_INT}")
            appendLine("Captured records: ${file.readLines().size}")
            appendLine("--- JSONL ---")
            append(file.readText())
        }
    }

    @Synchronized
    fun clear() { file.delete() }

    @Synchronized
    fun recordCount(): Int = if (file.exists()) file.useLines { it.count() } else 0

    private fun appendNodeTree(node: AccessibilityNodeInfo, parentIndex: Int, depth: Int, output: JSONArray) {
        if (output.length() >= MAX_NODES || depth > MAX_DEPTH) return
        val index = output.length()
        val bounds = Rect().also(node::getBoundsInScreen)
        val text = node.text?.toString().orEmpty()
        val description = node.contentDescription?.toString().orEmpty()
        val actions = JSONArray().apply { node.actionList.forEach { put(it.id) } }
        output.put(JSONObject()
            .put("index", index)
            .put("parentIndex", parentIndex)
            .put("depth", depth)
            .put("childCount", node.childCount)
            .put("className", node.className?.toString().orEmpty())
            .put("viewIdResourceName", node.viewIdResourceName.orEmpty())
            .put("bounds", JSONObject()
                .put("left", bounds.left).put("top", bounds.top)
                .put("right", bounds.right).put("bottom", bounds.bottom))
            .put("visibleToUser", node.isVisibleToUser)
            .put("enabled", node.isEnabled)
            .put("clickable", node.isClickable)
            .put("longClickable", node.isLongClickable)
            .put("focusable", node.isFocusable)
            .put("focused", node.isFocused)
            .put("editable", node.isEditable)
            .put("scrollable", node.isScrollable)
            .put("selected", node.isSelected)
            .put("checkable", node.isCheckable)
            .put("checked", node.isChecked)
            .put("textLength", text.length)
            .put("textSha256", fingerprint(text))
            .put("contentDescriptionLength", description.length)
            .put("contentDescriptionSha256", fingerprint(description))
            .put("actions", actions))

        for (childIndex in 0 until node.childCount) {
            if (output.length() >= MAX_NODES) break
            val child = runCatching { node.getChild(childIndex) }.getOrNull() ?: continue
            try { appendNodeTree(child, index, depth + 1, output) }
            finally { runCatching { child.recycle() } }
        }
    }

    private fun appendBounded(line: String) {
        if (file.exists() && file.length() + line.length + 1 > MAX_FILE_BYTES) file.delete()
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use {
            it.append(line)
            it.newLine()
        }
    }

    private fun fingerprint(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun eventTypeName(type: Int): String = when (type) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "WINDOW_STATE_CHANGED"
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "WINDOW_CONTENT_CHANGED"
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> "VIEW_SCROLLED"
        AccessibilityEvent.TYPE_VIEW_FOCUSED -> "VIEW_FOCUSED"
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> "VIEW_TEXT_CHANGED"
        AccessibilityEvent.TYPE_VIEW_CLICKED -> "VIEW_CLICKED"
        else -> "OTHER"
    }

    companion object {
        private const val FILE_NAME = "accessibility-diagnostics.jsonl"
        private const val EVENT_THROTTLE_MS = 250L
        private const val MAX_NODES = 1200
        private const val MAX_DEPTH = 60
        private const val MAX_FILE_BYTES = 900_000L
        val TARGET_PACKAGES = setOf("agogo.browser", "com.openai.chatgpt")
        private val lastRecorded = mutableMapOf<String, Long>()
    }
}
