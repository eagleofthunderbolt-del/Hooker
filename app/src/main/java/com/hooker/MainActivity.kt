package com.hooker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
import com.hooker.diagnostics.EvidenceExporter
import com.hooker.diagnostics.SessionState
import java.io.File

class MainActivity : Activity() {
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
        root.addView(button("Clear selected stopped session") {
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
        val tail = if (eventFile.exists()) eventFile.readLines().takeLast(25).joinToString("\n") else "No events recorded."
        panel.text = "LIVE MONITOR\nSession: ${session.id}\nState: ${session.state}\nNext sequence: ${session.nextSequence}\nDropped events: ${session.droppedEvents}\n\nLatest event records:\n$tail"
    }
    private fun showEvidence() {
        monitorVisible = false
        mainHandler.removeCallbacks(liveTicker)
        val session = selectedSession()
        if (session == null) { panel.text = "No session selected."; return }
        val dir = CaptureController.sessionDirectory(this, session.id)
        val analysis = File(dir, "evidence-analysis.json").takeIf { it.exists() }?.readText() ?: "{}"
        val reliability = File(dir, "reliability-report.json").takeIf { it.exists() }?.readText() ?: "{}"
        panel.text = "EVIDENCE REVIEW\nSession metadata:\n${session.json().toString(2)}\n\nObservations:\n$analysis\n\nReliability:\n$reliability\n\nMissing evidence remains UNKNOWN. Generic accessibility activity does not establish response completion or message submission."
        refresh()
    }
    private fun beginExport() {
        monitorVisible = false
        mainHandler.removeCallbacks(liveTicker)
        val session = selectedSession()
        if (session == null) { toast("No session to export."); return }
        exportSessionId = session.id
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
        }.onFailure { toast("Export failed: ${it.message}") }
        refresh()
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
