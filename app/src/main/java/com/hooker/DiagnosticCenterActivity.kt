package com.hooker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.DocumentsContract
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.hooker.diagnostics.CaptureController
import com.hooker.diagnostics.CaptureSession
import com.hooker.diagnostics.DiagnosticAccessibilityService
import com.hooker.diagnostics.DiagnosticModeGuard
import com.hooker.diagnostics.EvidenceExporter
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

class DiagnosticCenterActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var panel: TextView
    private lateinit var consent: CheckBox
    private lateinit var sessionPicker: Spinner
    private var sessions: List<CaptureSession> = emptyList()
    private var exportSessionId: String? = null
    private var monitorVisible = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val liveTicker = object : Runnable {
        override fun run() {
            if (monitorVisible) {
                renderLive()
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticModeGuard.setActive(this, true)
        status = TextView(this).apply { textSize = 14f }
        panel = TextView(this).apply { textSize = 14f }
        consent = CheckBox(this).apply {
            text = "I explicitly authorize storing visible text without redaction for this capture session. I understand it may contain sensitive information and will be included in exports."
        }
        sessionPicker = Spinner(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 36, 28, 28) }
        root.addView(TextView(this).apply { text = "Hooker Diagnostic Center"; textSize = 25f })
        root.addView(TextView(this).apply { text = "Passive, application-independent observation. This subsystem never clicks, types, submits, or modifies target applications." })
        root.addView(button("Accessibility Settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        root.addView(button("Exit Diagnostic Center") { DiagnosticModeGuard.setActive(this, false); finish() })
        root.addView(consent)
        root.addView(button("Start Capture") {
            runCatching { CaptureController(this).start(consent.isChecked); consent.isChecked = false; refresh() }
                .onFailure { toast(it.message ?: "Could not start capture") }
        })
        root.addView(button("Pause") { action { CaptureController(this).pause() } })
        root.addView(button("Resume") { action { CaptureController(this).resume() } })
        root.addView(button("Stop") { action { CaptureController(this).stop() } })
        root.addView(TextView(this).apply { text = "Evidence session" })
        root.addView(sessionPicker)
        root.addView(button("Capture") { showCapture() })
        root.addView(button("Live Monitor") { showLive() })
        root.addView(button("Evidence Review") { showEvidence() })
        root.addView(button("Export selected session") { beginExport() })
        root.addView(button("Clear selected terminal session") {
            runCatching {
                val selected = selectedSession() ?: error("No session selected.")
                check(CaptureController(this).clearSession(selected.id)) { "Session could not be cleared." }
                refresh()
                panel.text = "Selected stopped session cleared. Other sessions were not changed."
            }.onFailure { toast(it.message ?: "Could not clear session") }
        })
        root.addView(status)
        root.addView(ScrollView(this).apply { addView(panel) })
        setContentView(root)
        refresh()
        showCapture()
    }

    private fun button(label: String, click: () -> Unit) = Button(this).apply { text = label; setOnClickListener { click() } }
    private fun action(block: () -> Unit) {
        runCatching(block).onFailure { toast(it.message ?: "Capture action failed") }
        refresh()
    }
    private fun selectedSession(): CaptureSession? = sessions.getOrNull(sessionPicker.selectedItemPosition)
    private fun showCapture() {
        monitorVisible = false
        mainHandler.removeCallbacks(liveTicker)
        panel.text = "CAPTURE\nStart creates an isolated session. Pause retains the session and event sequence. Resume continues it. Stop freezes it. Starting a new session never overwrites an earlier one.\n\nPrivacy: redacted by default. Unredacted capture requires explicit per-session authorization."
        refresh()
    }
    private fun showLive() {
        monitorVisible = true
        mainHandler.removeCallbacks(liveTicker)
        refresh()
        renderLive()
        mainHandler.postDelayed(liveTicker, 1000L)
    }
    private fun renderLive() {
        refresh()
        val session = selectedSession()
        if (session == null) { panel.text = "No session selected."; return }
        val dir = CaptureController.sessionDirectory(this, session.id)
        val eventFile = File(dir, "events.jsonl")
        val tail = if (eventFile.exists()) eventFile.readLines().takeLast(20).joinToString("\n") else "No events recorded."
        val device = File(dir, "device.json").takeIf { it.exists() }?.readText() ?: "Device metadata unavailable."
        val windows = File(dir, "windows.json").takeIf { it.exists() }?.readText() ?: "Window metadata unavailable."
        val snapshotDir = File(dir, "accessibility-snapshots")
        val latestSnapshot = snapshotDir.listFiles()?.filter { it.isFile && it.extension == "json" }
            ?.maxByOrNull { it.lastModified() }
        val hierarchy = latestSnapshot?.let {
            runCatching {
                val json = JSONObject(it.readText())
                "File: ${it.name} | nodes: ${json.optInt("nodesEmitted")} | incomplete: ${json.optBoolean("captureIncomplete")} | nodeLimit: ${json.optBoolean("nodesTruncated")} | depthLimit: ${json.optBoolean("depthTruncated")}\nErrors: ${json.optJSONArray("errors")?.toString() ?: "none"}"
            }.getOrDefault("Latest hierarchy snapshot could not be parsed.")
        } ?: "No hierarchy snapshot captured yet."
        panel.text = "LIVE MONITOR\nSession: ${session.id}\nState: ${session.state}\nNext sequence: ${session.nextSequence}\nDropped events: ${session.droppedEvents}\nIncomplete: ${session.incomplete}\n\nDEVICE STATE\n$device\n\nWINDOWS\n$windows\n\nACCESSIBILITY HIERARCHY\n$hierarchy\n\nCOLLECTION LIMITATIONS\n${session.truncationReasons.joinToString("\n").ifBlank { "None recorded." }}\n\nLATEST EVENTS\n$tail"
    }
    private fun showEvidence() {
        monitorVisible = false
        mainHandler.removeCallbacks(liveTicker)
        val session = selectedSession()
        if (session == null) { panel.text = "No session selected."; return }
        val dir = CaptureController.sessionDirectory(this, session.id)
        val analysis = File(dir, "evidence-analysis.json").takeIf { it.exists() }?.readText() ?: "{}"
        val reliability = File(dir, "reliability-report.json").takeIf { it.exists() }?.readText() ?: "{}"
        val snapshotIssues = mutableListOf<String>()
        File(dir, "accessibility-snapshots").listFiles()?.filter { it.isFile && it.extension == "json" }?.forEach { file ->
            runCatching {
                val snapshot = JSONObject(file.readText())
                val missing = mutableListOf<String>()
                val nodes = snapshot.optJSONArray("nodes") ?: JSONArray()
                for (i in 0 until nodes.length()) {
                    val unavailable = nodes.optJSONObject(i)?.optJSONArray("unavailableFields") ?: continue
                    for (j in 0 until unavailable.length()) missing += unavailable.optString(j)
                }
                if (snapshot.optBoolean("captureIncomplete") || missing.isNotEmpty()) {
                    snapshotIssues += "${file.name}: incomplete=${snapshot.optBoolean("captureIncomplete")}, nodesTruncated=${snapshot.optBoolean("nodesTruncated")}, depthTruncated=${snapshot.optBoolean("depthTruncated")}, missingFields=${missing.distinct().joinToString()}"
                }
            }.onFailure { snapshotIssues += "${file.name}: ERROR parsing snapshot: ${it.javaClass.simpleName}" }
        }
        panel.text = "EVIDENCE REVIEW\nSession metadata:\n${session.json().toString(2)}\n\nOBSERVATIONS (OBSERVED / DERIVED / UNKNOWN / ERROR)\n$analysis\n\nCOLLECTION ERRORS\n${session.errors.joinToString("\n").ifBlank { "None recorded." }}\n\nMISSING FIELDS AND SNAPSHOT LIMITATIONS\n${snapshotIssues.joinToString("\n").ifBlank { "None recorded." }}\n\nTRUNCATION / RETENTION\n${session.truncationReasons.joinToString("\n").ifBlank { "None recorded." }}\n\nRELIABILITY\n$reliability\n\nMissing evidence remains UNKNOWN. Generic accessibility activity does not establish response completion or message submission."
        refresh()
    }
    private fun beginExport() {
        monitorVisible = false
        mainHandler.removeCallbacks(liveTicker)
        val session = selectedSession()
        if (session == null) { toast("No session to export."); return }
        exportSessionId = session.id
        panel.text = "EXPORT\nSelected session: ${session.id}\nThe ZIP will be generated, hashed, validated, and then written to your chosen document location. Incomplete sessions remain explicitly marked INCOMPLETE in the manifest.\n\nPrivacy mode: ${if (session.unredactedAuthorized) "UNREDACTED AUTHORIZED (password fields still redacted)" else "REDACTED BY DEFAULT"}."
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "hooker-diagnostic-${session.id}.zip")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_EXPORT)
    }
    @Deprecated("Uses the platform document picker for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        val id = exportSessionId ?: return
        runCatching {
            val result = EvidenceExporter(this).export(id)
            check(result.validationPassed) { "ZIP validation failed: ${result.errors.joinToString()}" }
            contentResolver.openOutputStream(uri)?.use { it.write(result.bytes) } ?: error("Could not open export destination.")
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, "Share validated Hooker evidence ZIP"))
            toast(if (result.complete) "Export validated." else "Export validated but marked INCOMPLETE. Inspect manifest warnings.")
        }.onFailure {
            val partialRemoved = runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }.getOrDefault(false)
            toast("Export failed: ${it.message}. ${if (partialRemoved) "The partial document was removed." else "The incomplete destination was not shared; remove any partial file manually."}")
        }
        refresh()
    }
    @Deprecated("Use the Exit Diagnostic Center control to leave diagnostic mode explicitly")
    override fun onBackPressed() {
        DiagnosticModeGuard.setActive(this, false)
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (monitorVisible) {
            mainHandler.removeCallbacks(liveTicker)
            mainHandler.post(liveTicker)
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(liveTicker)
        super.onPause()
    }

    private fun refresh() {
        val controller = CaptureController(this)
        val current = controller.currentSession()
        val oldSelection = selectedSession()?.id
        sessions = controller.listSessions()
        val labels = sessions.map { "${it.createdAtEpochMs} | ${it.id.take(8)} | ${it.state}" }
        sessionPicker.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val selected = sessions.indexOfFirst { it.id == oldSelection }.takeIf { it >= 0 }
            ?: sessions.indexOfFirst { it.id == current?.id }.coerceAtLeast(0)
        if (sessions.isNotEmpty()) sessionPicker.setSelection(selected)
        status.text = if (current == null) "No active session. Service connected=${DiagnosticAccessibilityService.isConnected()}"
        else "Active session ${current.id} | ${current.state} | events=${current.nextSequence} | dropped=${current.droppedEvents} | incomplete=${current.incomplete} | service=${DiagnosticAccessibilityService.isConnected()}"
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    companion object { private const val REQUEST_EXPORT = 7421 }
}
