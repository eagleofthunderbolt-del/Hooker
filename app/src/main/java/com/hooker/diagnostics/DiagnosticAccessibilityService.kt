package com.hooker.diagnostics

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.io.File
import java.io.FileOutputStream

/** Passive observer. It never performs an AccessibilityNodeInfo action. */
class DiagnosticAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val controller = CaptureController(this)
        val session = controller.currentSession() ?: return
        if (session.state != SessionState.RECORDING) return
        try {
            val root = try { rootInActiveWindow } catch (error: Exception) {
                controller.noteError("Active root retrieval failed: ${error.javaClass.simpleName}")
                null
            }
            val snapshotName = if (root != null) "accessibility-${session.nextSequence}.json" else null
            if (root != null && snapshotName != null) {
                try {
                    val snapshot = AccessibilityCollector().snapshot(root, session)
                    val dir = CaptureController.sessionDirectory(this, session.id)
                    val snapshots = File(dir, "accessibility-snapshots").apply { mkdirs() }
                    val output = File(snapshots, snapshotName)
                    FileOutputStream(output).use { it.write(snapshot.toString(2).toByteArray(Charsets.UTF_8)); it.fd.sync() }
                    if (snapshot.optBoolean("captureIncomplete")) controller.noteTruncation(
                        "Accessibility snapshot $snapshotName is incomplete: ${snapshot.optJSONArray("errors")?.length() ?: 0} collection errors.")
                    File(dir, "evidence-analysis.json").writeText(
                        JSONObjectCompat.mergeObservations(File(dir, "evidence-analysis.json"), ResponseEvidenceAnalyzer.analyze(event.eventType, event.packageName?.toString(), true), SubmissionEvidenceAnalyzer.analyze()),
                        Charsets.UTF_8)
                } catch (error: Exception) {
                    controller.noteError("Snapshot write failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                }
            }
            val windows = WindowCollector.collect(this)
            File(CaptureController.sessionDirectory(this, session.id), "windows.json")
                .writeText(windows.toString(2), Charsets.UTF_8)
            EventRecorder(this).record(event, snapshotName, windows)
        } catch (error: Exception) {
            controller.noteError("Accessibility callback failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            Log.e("HookerDiagnosticCenter", "Passive capture failed", error)
        } finally {
            runCatching { rootInActiveWindow?.recycle() }
        }
    }

    override fun onInterrupt() {
        CaptureController(this).noteError("Android interrupted the diagnostic accessibility service.")
    }
}

private object JSONObjectCompat {
    fun mergeObservations(file: File, response: org.json.JSONArray, submission: org.json.JSONArray): String {
        val all = org.json.JSONArray()
        if (file.exists()) runCatching {
            val old = org.json.JSONObject(file.readText()).optJSONArray("observations")
            if (old != null) for (i in 0 until old.length()) all.put(old.get(i))
        }
        for (i in 0 until response.length()) all.put(response.get(i))
        for (i in 0 until submission.length()) all.put(submission.get(i))
        return org.json.JSONObject().put("observations", all).toString(2)
    }
}
