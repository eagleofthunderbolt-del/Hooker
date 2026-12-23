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

/**
 * Releases a diagnostics-owned child without replacing an in-flight fatal traversal failure.
 * Ordinary recycle Exceptions remain best-effort; fatal cleanup failures propagate after
 * being attached to an existing primary failure when one is already in flight.
 */
internal object DiagnosticsNodeCleanup {
    fun <T, R> withRecycled(node: T, block: () -> R, recycle: (T) -> Unit): R {
        var primaryFailure: Throwable? = null
        try {
            return block()
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            recycle(node, primaryFailure, recycle)
        }
    }

    private fun <T> recycle(node: T, primaryFailure: Throwable?, recycle: (T) -> Unit) {
        try {
            recycle(node)
        } catch (error: Throwable) {
            if (error !is Exception) {
                val primary = primaryFailure
                when {
                    primary == null -> throw error
                    primary is Exception -> {
                        if (primary !== error) error.addSuppressed(primary)
                        throw error
                    }
                    primary !== error -> primary.addSuppressed(error)
                }
            }
        }
    }
}

/**
 * Local-only diagnostic recorder. Text is redacted by default: only lengths and
 * SHA-256 fingerprints are persisted. Fingerprints are not anonymization.
 */
class AccessibilityDiagnostics(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, FILE_NAME)
    private val retentionFile = File(appContext.filesDir, RETENTION_FILE_NAME)
    private val recordStore = DiagnosticRecordStore(file, retentionFile, MAX_FILE_BYTES)
    @Volatile private var lastStorageFailure: String? = null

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
        root?.let {
            try {
                appendNodeTree(it, -1, 0, nodes, traversal)
            } catch (error: Exception) {
                traversal.incomplete = true
                traversal.errors += "ROOT_TRAVERSAL_ERROR(${error.javaClass.simpleName})"
            }
        }
        val eventTexts = JSONArray().apply {
            event.text?.forEach { item ->
                val evidence = DiagnosticRecordPolicy.textEvidence(item?.toString().orEmpty())
                put(JSONObject()
                    .put("characterCount", evidence.characterCount)
                    .put("utf8ByteCount", evidence.utf8ByteCount)
                    .put("sha256", evidence.sha256))
            }
        }
        val record = JSONObject()
            .put("capturedAtEpochMs", System.currentTimeMillis())
            .put("capturedAtElapsedRealtimeMs", now)
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("targetAppVersion", try {
                appContext.packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
            } catch (_: Exception) {
                "unknown"
            })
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
            .put("device", try {
                deviceMetadata()
            } catch (error: Exception) {
                JSONObject()
                    .put("status", "ERROR")
                    .put("errorType", error.javaClass.simpleName)
            })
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
        val snapshot = recordStore.snapshot()
        buildString {
            appendLine("Hooker accessibility diagnostics")
            appendLine("Privacy: visible text is redacted; lengths and SHA-256 fingerprints are stored.")
            appendLine("Warning: hashes are integrity aids, not anonymization.")
            appendLine("Packages: ${TARGET_PACKAGES.joinToString()}")
            appendLine("Android SDK: ${Build.VERSION.SDK_INT}")
            appendLine("Captured records: ${snapshot.recordCount}")
            appendLine("Dropped records due to storage limit: ${snapshot.retention.droppedRecords}")
            appendLine("Retention status: ${snapshot.retentionStatus}")
            appendLine("Retention reason: ${snapshot.retention.reason}")
            appendLine("Retention metadata status: ${snapshot.retentionMetadataStatus}")
            appendLine("Records read status: ${snapshot.recordsReadStatus}")
            appendLine("Last storage failure: ${lastStorageFailure ?: "NONE"}")
            appendLine("--- JSONL ---")
            append(snapshot.records)
        }
    }

    fun clear() = synchronized(STORAGE_LOCK) { recordStore.clear(); lastStorageFailure = null }

    fun recordCount(): Int = recordStore.recordCount()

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
        if (DiagnosticRecordPolicy.nodesLimitReached(output.length(), MAX_NODES)) {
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
        val textEvidence = DiagnosticRecordPolicy.textEvidence(text)
        val descriptionEvidence = DiagnosticRecordPolicy.textEvidence(description)
        val actions = JSONArray().apply { node.actionList.forEach { put(it.id) } }
        // Keep serialized metadata and the traversal range on the same node snapshot.
        val childCount = node.childCount
        output.put(JSONObject()
            .put("index", index)
            .put("parentIndex", parentIndex)
            .put("depth", depth)
            .put("childCount", childCount)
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
            .put("textCharacterCount", textEvidence.characterCount)
            .put("textUtf8ByteCount", textEvidence.utf8ByteCount)
            .put("textSha256", textEvidence.sha256)
            .put("contentDescriptionCharacterCount", descriptionEvidence.characterCount)
            .put("contentDescriptionUtf8ByteCount", descriptionEvidence.utf8ByteCount)
            .put("contentDescriptionSha256", descriptionEvidence.sha256)
            .put("actions", actions))

        for (childIndex in 0 until childCount) {
            if (DiagnosticRecordPolicy.nodesLimitReached(output.length(), MAX_NODES)) {
                status.nodesTruncated = true
                status.incomplete = true
                break
            }
            val child = try {
                node.getChild(childIndex)
            } catch (_: Exception) {
                null
            }
            if (child == null) {
                status.inaccessibleChildCount++
                status.incomplete = true
                status.errors += "CHILD_NODE_UNAVAILABLE(parentIndex=$index, childIndex=$childIndex)"
                continue
            }
            DiagnosticsNodeCleanup.withRecycled(child, {
                try {
                    if (DiagnosticRecordPolicy.depthLimitReached(depth, MAX_DEPTH)) {
                        status.depthTruncated = true
                        status.incomplete = true
                    } else {
                        appendNodeTree(child, index, depth + 1, output, status)
                    }
                } catch (error: Exception) {
                    status.incomplete = true
                    status.errors += "NODE_TRAVERSAL_ERROR(${error.javaClass.simpleName})"
                }
            }) { it.recycle() }
        }
    }

    private fun appendBounded(line: String) {
        when (val result = recordStore.append(line)) {
            DiagnosticRecordStore.AppendResult.Appended -> Unit
            is DiagnosticRecordStore.AppendResult.Dropped -> Unit
            is DiagnosticRecordStore.AppendResult.Failed -> {
                lastStorageFailure = "${result.operation}(${result.errorType})"
            }
        }
    }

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
