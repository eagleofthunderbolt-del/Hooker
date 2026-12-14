package com.hooker

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Local-only diagnostic recorder. Text is redacted by default: only lengths and
 * SHA-256 fingerprints are persisted. Fingerprints are not anonymization.
 */
class AccessibilityDiagnostics(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, FILE_NAME)
    private val retentionFile = File(appContext.filesDir, RETENTION_FILE_NAME)

    fun record(event: AccessibilityEvent, root: AccessibilityNodeInfo?) = synchronized(STORAGE_LOCK) {
        val packageName = event.packageName?.toString() ?: return@synchronized
        if (packageName !in TARGET_PACKAGES) return@synchronized
        val now = SystemClock.elapsedRealtime()
        val key = "$packageName:${event.eventType}"
        val previous = lastRecorded[key] ?: 0L
        if (now - previous < EVENT_THROTTLE_MS) return@synchronized
        lastRecorded[key] = now

        val traversal = TraversalStatus()
        val nodes = JSONArray()
        root?.let { appendNodeTree(it, -1, 0, nodes, traversal) }
        val eventTexts = JSONArray().apply {
            event.text?.forEach { item ->
                val value = item?.toString().orEmpty()
                put(JSONObject()
                    .put("characterCount", value.length)
                    .put("utf8ByteCount", value.toByteArray(Charsets.UTF_8).size)
                    .put("sha256", fingerprint(value)))
            }
        }
        val record = JSONObject()
            .put("capturedAtEpochMs", System.currentTimeMillis())
            .put("capturedAtElapsedRealtimeMs", now)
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
            .put("eventTextEvidence", eventTexts)
            .put("rootAvailable", root != null)
            .put("device", deviceMetadata())
            .put("nodes", nodes)
            .put("configuredMaxNodes", MAX_NODES)
            .put("configuredMaxDepth", MAX_DEPTH)
            .put("actualNodeCount", nodes.length())
            .put("nodesTruncated", traversal.nodesTruncated)
            .put("depthTruncated", traversal.depthTruncated)
            .put("inaccessibleChildCount", traversal.inaccessibleChildCount)
            .put("captureErrors", JSONArray(traversal.errors))
            .put("captureIncomplete", root == null || traversal.incomplete)
        appendBounded(record.toString())
    }

    fun export(): String = synchronized(STORAGE_LOCK) {
        val retained = readRetentionState()
        buildString {
            appendLine("Hooker accessibility diagnostics")
            appendLine("Privacy: visible text is redacted; lengths and SHA-256 fingerprints are stored.")
            appendLine("Warning: hashes are integrity aids, not anonymization.")
            appendLine("Packages: ${TARGET_PACKAGES.joinToString()}")
            appendLine("Android SDK: ${Build.VERSION.SDK_INT}")
            appendLine("Captured records: ${if (file.exists()) file.useLines { it.count() } else 0}")
            appendLine("Dropped records due to storage limit: ${retained.droppedRecords}")
            appendLine("Retention status: ${if (retained.droppedRecords == 0L) "COMPLETE_WITHIN_CONFIGURED_LIMIT" else "INCOMPLETE_RECORDS_DROPPED"}")
            appendLine("Retention reason: ${retained.reason}")
            appendLine("--- JSONL ---")
            if (file.exists()) append(file.readText())
        }
    }

    fun clear() = synchronized(STORAGE_LOCK) {
        file.delete()
        retentionFile.delete()
    }

    fun recordCount(): Int = synchronized(STORAGE_LOCK) {
        if (file.exists()) file.useLines { it.count() } else 0
    }

    private fun deviceMetadata(): JSONObject {
        val metrics = android.util.DisplayMetrics()
        val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        @Suppress("DEPRECATION")
        val rotation = windowManager?.defaultDisplay?.rotation
        return JSONObject()
            .put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL)
            .put("androidRelease", Build.VERSION.RELEASE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("displayWidthPixels", metrics.widthPixels)
            .put("displayHeightPixels", metrics.heightPixels)
            .put("displayDensity", metrics.density)
            .put("displayDensityDpi", metrics.densityDpi)
            .put("orientation", appContext.resources.configuration.orientation)
            .put("rotation", rotation ?: JSONObject.NULL)
    }

    private data class TraversalStatus(
        var nodesTruncated: Boolean = false,
        var depthTruncated: Boolean = false,
        var inaccessibleChildCount: Int = 0,
        var incomplete: Boolean = false,
        val errors: MutableList<String> = mutableListOf()
    )

    private fun appendNodeTree(
        node: AccessibilityNodeInfo,
        parentIndex: Int,
        depth: Int,
        output: JSONArray,
        status: TraversalStatus
    ) {
        if (output.length() >= MAX_NODES) {
            status.nodesTruncated = true
            status.incomplete = true
            return
        }
        if (depth > MAX_DEPTH) {
            status.depthTruncated = true
            status.incomplete = true
            return
        }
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
            .put("textCharacterCount", text.length)
            .put("textUtf8ByteCount", text.toByteArray(Charsets.UTF_8).size)
            .put("textSha256", fingerprint(text))
            .put("contentDescriptionCharacterCount", description.length)
            .put("contentDescriptionUtf8ByteCount", description.toByteArray(Charsets.UTF_8).size)
            .put("contentDescriptionSha256", fingerprint(description))
            .put("actions", actions))

        for (childIndex in 0 until node.childCount) {
            if (output.length() >= MAX_NODES) {
                status.nodesTruncated = true
                status.incomplete = true
                break
            }
            val child = runCatching { node.getChild(childIndex) }.getOrNull()
            if (child == null) {
                status.inaccessibleChildCount++
                status.incomplete = true
                status.errors += "CHILD_NODE_UNAVAILABLE(parentIndex=$index, childIndex=$childIndex)"
                continue
            }
            try {
                if (depth >= MAX_DEPTH) {
                    status.depthTruncated = true
                    status.incomplete = true
                } else {
                    appendNodeTree(child, index, depth + 1, output, status)
                }
            } catch (error: Exception) {
                status.incomplete = true
                status.errors += "NODE_TRAVERSAL_ERROR(${error.javaClass.simpleName})"
            } finally {
                runCatching { child.recycle() }
            }
        }
    }

    private fun appendBounded(line: String) {
        val bytes = line.toByteArray(Charsets.UTF_8).size + 1L
        val currentBytes = if (file.exists()) file.length() else 0L
        if (currentBytes + bytes > MAX_FILE_BYTES) {
            val state = readRetentionState()
            writeRetentionState(state.copy(
                droppedRecords = state.droppedRecords + 1,
                reason = "MAX_FILE_BYTES_REACHED; existing records preserved; subsequent records dropped"
            ))
            return
        }
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).bufferedWriter(Charsets.UTF_8).use {
            it.append(line)
            it.newLine()
        }
    }

    private data class RetentionState(val droppedRecords: Long = 0, val reason: String = "NONE")

    private fun readRetentionState(): RetentionState {
        if (!retentionFile.exists()) return RetentionState()
        return runCatching {
            val json = JSONObject(retentionFile.readText())
            RetentionState(json.optLong("droppedRecords"), json.optString("reason", "UNKNOWN"))
        }.getOrDefault(RetentionState(reason = "RETENTION_METADATA_UNREADABLE"))
    }

    private fun writeRetentionState(state: RetentionState) {
        retentionFile.parentFile?.mkdirs()
        val temp = File(retentionFile.parentFile, retentionFile.name + ".tmp")
        temp.writeText(JSONObject()
            .put("droppedRecords", state.droppedRecords)
            .put("reason", state.reason)
            .put("updatedAtEpochMs", System.currentTimeMillis()).toString(), Charsets.UTF_8)
        if (!temp.renameTo(retentionFile)) {
            retentionFile.writeText(temp.readText(), Charsets.UTF_8)
            temp.delete()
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
        private const val RETENTION_FILE_NAME = "accessibility-diagnostics-retention.json"
        private const val EVENT_THROTTLE_MS = 250L
        private const val MAX_NODES = 1200
        private const val MAX_DEPTH = 60
        private const val MAX_FILE_BYTES = 900_000L
        private val STORAGE_LOCK = Any()
        private val lastRecorded = mutableMapOf<String, Long>()
        val TARGET_PACKAGES = setOf("agogo.browser", "com.openai.chatgpt")
    }
}
