package com.hooker.diagnostics

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** Passive observer for any foreground app exposed by Android accessibility APIs. */
class DiagnosticAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: DiagnosticAccessibilityService? = null
        fun isConnected() = active != null
    }

    override fun onServiceConnected() { super.onServiceConnected(); active = this }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        synchronized(DiagnosticStorage.LOCK) {
            val controller = CaptureController(this)
            val session = controller.currentSession() ?: return
            if (session.state != SessionState.RECORDING || !controller.canCaptureNext()) return
            var root: android.view.accessibility.AccessibilityNodeInfo? = null
            try {
                root = try { rootInActiveWindow } catch (error: Exception) {
                    controller.noteError("Active root retrieval failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                    null
                }
                val dir = CaptureController.sessionDirectory(this, session.id)
                val seq = session.nextSequence
                val captureId = java.util.UUID.randomUUID().toString()
                var snapshotPath: String? = null
                var inaccessible = 0
                var truncated = false
                if (root != null) {
                    val snapshot = AccessibilityCollector().snapshot(root, session)
                    inaccessible = snapshot.optInt("inaccessibleNodeCount")
                    truncated = snapshot.optBoolean("nodesTruncated") || snapshot.optBoolean("depthTruncated")
                    snapshot.put("captureId", captureId)
                    val snapshotBytes = snapshot.toString(2).toByteArray(Charsets.UTF_8)
                    if (!controller.canStoreSnapshot(snapshotBytes.size.toLong())) return
                    val folder = File(dir, "accessibility-snapshots").apply { mkdirs() }
                    val name = "snapshot-$seq-$captureId.json"
                    val temp = File(folder, "$name.tmp")
                    FileOutputStream(temp).use { it.write(snapshotBytes); it.fd.sync() }
                    check(temp.renameTo(File(folder, name))) { "Snapshot atomic rename failed" }
                    snapshotPath = "accessibility-snapshots/$name"
                    if (snapshot.optBoolean("captureIncomplete")) controller.noteTruncation(
                        "Snapshot $name incomplete: nodesTruncated=${snapshot.optBoolean("nodesTruncated")}, depthTruncated=${snapshot.optBoolean("depthTruncated")}, inaccessibleNodeCount=$inaccessible")
                } else controller.noteError("Accessibility event had no retrievable active-window root.")
                val windows = WindowCollector.collect(this)
                writeAtomic(File(dir, "windows.json"), windows.toString(2))
                appendObservations(File(dir, "evidence-analysis.json"),
                    ResponseEvidenceAnalyzer.analyze(event.eventType, event.packageName?.toString(), root != null),
                    SubmissionEvidenceAnalyzer.analyze())
                val reliability = ReliabilityAnalyzer.analyze(controller.currentSession() ?: session, inaccessible, truncated)
                writeAtomic(File(dir, "reliability-report.json"), reliability.toString(2))
                EventRecorder(this).record(event, captureId, snapshotPath, windows)
            } catch (error: Exception) {
                controller.noteError("Accessibility callback failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                Log.e("HookerDiagnosticCenter", "Passive capture failed", error)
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
        writeAtomic(file, JSONObject().put("observations", observations).toString(2))
    }

    private fun writeAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        check(temp.renameTo(file)) { "Atomic write failed: ${file.name}" }
    }

    override fun onInterrupt() { CaptureController(this).noteError("Android interrupted the diagnostic accessibility service.") }
    override fun onDestroy() { if (active === this) active = null; super.onDestroy() }
}
