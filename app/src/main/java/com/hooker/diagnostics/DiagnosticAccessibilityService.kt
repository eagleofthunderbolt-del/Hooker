package com.hooker.diagnostics

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** Passive observer for any foreground app exposed by Android accessibility APIs. */
class DiagnosticAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: DiagnosticAccessibilityService? = null
        private val snapshotThrottle = SnapshotThrottle(500L)
        private val snapshotEventTypes = setOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED
        )
        fun isConnected() = active != null
    }

    override fun onServiceConnected() { super.onServiceConnected(); active = this }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        synchronized(DiagnosticStorage.LOCK) {
            val controller = CaptureController(this)
            val session = controller.currentSession() ?: return
            if (session.state != SessionState.RECORDING) return
            val captureId = java.util.UUID.randomUUID().toString()
            if (!controller.canCaptureNext(captureId, event.eventTime)) return
            val dir = CaptureController.sessionDirectory(this, session.id)
            val snapshotKey = "${event.packageName?.toString().orEmpty()}:${event.windowId}"
            val shouldSnapshot = event.eventType in snapshotEventTypes &&
                snapshotThrottle.shouldCapture(snapshotKey, SystemClock.elapsedRealtime())
            var snapshotStatus = when {
                event.eventType !in snapshotEventTypes -> "SKIPPED_EVENT_TYPE"
                !shouldSnapshot -> "SKIPPED_THROTTLED"
                else -> "PENDING"
            }
            var root: AccessibilityNodeInfo? = null
            var snapshotPath: String? = null
            var windows: JSONObject? = null
            try {
                if (shouldSnapshot) {
                    root = try { rootInActiveWindow } catch (error: Exception) {
                        controller.noteError("Active root retrieval failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                        null
                    }
                    if (root == null) {
                        snapshotStatus = "ROOT_UNAVAILABLE"
                        controller.noteError("Eligible accessibility event had no retrievable active-window root.")
                    } else {
                        val snapshot = AccessibilityCollector().snapshot(root, session)
                        val inaccessible = snapshot.optInt("inaccessibleNodeCount")
                        val truncated = snapshot.optBoolean("nodesTruncated") || snapshot.optBoolean("depthTruncated")
                        snapshot.put("captureId", captureId)
                            .put("capturedAtEpochMs", System.currentTimeMillis())
                            .put("capturedAtElapsedRealtimeMs", SystemClock.elapsedRealtime())
                        val snapshotBytes = snapshot.toString(2).toByteArray(Charsets.UTF_8)
                        if (!controller.canStoreSnapshot(snapshotBytes.size.toLong())) {
                            snapshotStatus = "SKIPPED_STORAGE_LIMIT"
                        } else {
                            val folder = File(dir, "accessibility-snapshots").apply { mkdirs() }
                            val name = "snapshot-${session.nextSequence}-$captureId.json"
                            writeAtomic(File(folder, name), snapshotBytes)
                            snapshotPath = "accessibility-snapshots/$name"
                            snapshotStatus = if (snapshot.optBoolean("captureIncomplete")) "CAPTURED_INCOMPLETE" else "CAPTURED"
                            if (snapshot.optBoolean("captureIncomplete")) controller.noteTruncation(
                                "Snapshot $name incomplete: nodesTruncated=${snapshot.optBoolean("nodesTruncated")}, depthTruncated=${snapshot.optBoolean("depthTruncated")}, inaccessibleNodeCount=$inaccessible")
                        }
                        windows = WindowCollector.collect(this)
                        writeAtomic(File(dir, "windows.json"), windows.toString(2).toByteArray(Charsets.UTF_8))
                        appendObservations(File(dir, "evidence-analysis.json"),
                            ResponseEvidenceAnalyzer.analyze(event.eventType, event.packageName?.toString(), true),
                            SubmissionEvidenceAnalyzer.analyze())
                        val reliability = ReliabilityAnalyzer.analyze(controller.currentSession() ?: session, inaccessible, truncated)
                        writeAtomic(File(dir, "reliability-report.json"), reliability.toString(2).toByteArray(Charsets.UTF_8))
                    }
                }
                EventRecorder(this).record(event, captureId, snapshotPath, snapshotStatus, windows)
            } catch (error: Exception) {
                controller.noteError("Accessibility callback failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                Log.e("HookerDiagnosticCenter", "Passive capture failed", error)
                runCatching { EventRecorder(this).record(event, captureId, snapshotPath, "ERROR", windows) }
            } finally { runCatching { root?.recycle() } }
        }
    }

    private fun appendObservations(file: File, response: JSONArray, submission: JSONArray) {
        val observations = JSONArray()
        if (file.exists()) runCatching {
            val previous = JSONObject(file.readText()).optJSONArray("observations")
            if (previous != null) for (i in 0 until previous.length()) observations.put(previous.get(i))
        }.onFailure { CaptureController(this).noteError("Prior evidence analysis could not be read: ${it.javaClass.simpleName}") }
        for (i in 0 until response.length()) observations.put(response.get(i))
        for (i in 0 until submission.length()) observations.put(submission.get(i))
        writeAtomic(file, JSONObject().put("observations", observations).toString(2).toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
        check(temp.renameTo(file)) { "Atomic write failed: ${file.name}" }
    }

    override fun onInterrupt() { CaptureController(this).noteError("Android interrupted the diagnostic accessibility service.") }
    override fun onDestroy() { if (active === this) active = null; super.onDestroy() }
}
