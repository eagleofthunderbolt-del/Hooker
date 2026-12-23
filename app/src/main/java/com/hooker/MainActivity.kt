package com.hooker

import android.app.Activity
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class MainActivity : Activity() {
    private lateinit var sourceSpinner: Spinner
    private lateinit var destinationSpinner: Spinner
    private lateinit var status: TextView
    private var pendingCaptureAction: String? = null
    private var captureHandled = false
    private data class Endpoint(val packageName: String, val label: String)
    private val endpoints by lazy {
        listOf(Endpoint("agogo.browser", "Agogo"), Endpoint("com.openai.chatgpt", "ChatGPT"))
            .filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sourceSpinner = Spinner(this)
        destinationSpinner = Spinner(this)
        status = TextView(this).apply { textSize = 15f }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, endpoints.map { it.label }).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        sourceSpinner.adapter = adapter
        destinationSpinner.adapter = adapter
        sourceSpinner.setSelection(endpoints.indexOfFirst { it.packageName == "agogo.browser" }.coerceAtLeast(0))
        destinationSpinner.setSelection(endpoints.indexOfFirst { it.packageName == "com.openai.chatgpt" }.coerceAtLeast(0))
        val enable = Button(this).apply {
            text = "Enable Accessibility Service"
            setOnClickListener { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val start = Button(this).apply { text = "Start transfer"; setOnClickListener { startWorkflow() } }
        val openSource = Button(this).apply {
            text = "Open source AI"
            setOnClickListener {
                endpoints.getOrNull(sourceSpinner.selectedItemPosition)?.let { openSelected(it.packageName, it.label) }
                    ?: run { status.text = "No source AI is available to launch." }
            }
        }
        val openDestination = Button(this).apply {
            text = "Open destination AI"
            setOnClickListener {
                endpoints.getOrNull(destinationSpinner.selectedItemPosition)?.let { openSelected(it.packageName, it.label) }
                    ?: run { status.text = "No destination AI is available to launch." }
            }
        }
        val copyDiagnostics = Button(this).apply {
            text = "Copy Diagnostics"
            setOnClickListener { copyDiagnostics() }
        }
        val refresh = Button(this).apply { text = "Refresh status"; setOnClickListener { renderStatus() } }
        val exportDiagnostics = Button(this).apply {
            text = "Export diagnostics"
            setOnClickListener { exportDiagnostics() }
        }
        val clearDiagnostics = Button(this).apply {
            text = "Clear diagnostics"
            setOnClickListener {
                runCatching { AccessibilityDiagnostics(this@MainActivity).clear() }
                    .onSuccess { Toast.makeText(this@MainActivity, "Diagnostics cleared.", Toast.LENGTH_SHORT).show() }
                    .onFailure { showUiFailure("Clear diagnostics", it) }
            }
        }
        val reset = Button(this).apply {
            text = "Reset workflow"
            setOnClickListener {
                runCatching { WorkflowStore(this@MainActivity).reset() }
                    .onSuccess { result ->
                        status.text = when (result.disposition) {
                            WorkflowResetDisposition.PRESERVED_UNRESOLVED ->
                                "Reset recorded. An unresolved send was preserved as UNKNOWN; execution identity retained and automatic retry remains disabled."
                            WorkflowResetDisposition.ABANDONED_BEFORE_DISPATCH ->
                                "Reset recorded. Pre-dispatch workflow abandoned; execution history retained."
                            WorkflowResetDisposition.TERMINAL_STATE_RETAINED ->
                                "Reset recorded. Terminal workflow history retained."
                            WorkflowResetDisposition.NONE -> "Reset did not produce a disposition."
                        }
                    }
                    .onFailure { showUiFailure("Reset workflow", it) }
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 32)
            addView(TextView(this@MainActivity).apply { text = "Hooker"; textSize = 28f })
            addView(TextView(this@MainActivity).apply { text = "Source AI application" })
            addView(sourceSpinner)
            addView(TextView(this@MainActivity).apply { text = "Destination AI application" })
            addView(destinationSpinner)
            addView(enable); addView(start); addView(openSource); addView(openDestination); addView(refresh)
            addView(copyDiagnostics); addView(exportDiagnostics); addView(clearDiagnostics); addView(reset); addView(status)
        })
        handleIntent(intent)
        renderStatus()
        if (endpoints.size < 2) status.text = "Agogo and ChatGPT must both be installed."
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureHandled = false
        handleIntent(intent)
        renderStatus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) handlePendingCapture()
    }

    private fun handleIntent(intent: Intent?) {
        pendingCaptureAction = intent?.action?.takeIf {
            it == ACTION_CAPTURE_SOURCE || it == ACTION_CAPTURE_DESTINATION
        }
        if (pendingCaptureAction != null) handlePendingCapture()
    }

    private fun handlePendingCapture() {
        val action = pendingCaptureAction ?: return
        if (captureHandled || !hasWindowFocus()) return
        captureHandled = true
        pendingCaptureAction = null
        captureClipboard(action)
    }

    private fun copyDiagnostics() {
        try {
            val workflow = WorkflowStore(this).load()
            val report = buildString {
                appendLine("Hooker diagnostic bundle")
                appendLine("Crash report:")
                appendLine(CrashDiagnostics(this@MainActivity).report())
                appendLine()
                appendLine("Accessibility diagnostics:")
                appendLine(AccessibilityDiagnostics(this@MainActivity).export())
                appendLine()
                appendLine("Workflow phase: ${workflow?.phase ?: "NONE"}")
                if (workflow != null) appendLine("Workflow failure: ${workflow.failureReason.ifBlank { "NONE" }}")
            }
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Hooker diagnostics", report))
            Toast.makeText(this, "Diagnostics copied. Review before sharing; diagnostic data can still be sensitive.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Could not copy diagnostics (${error.javaClass.simpleName}).", Toast.LENGTH_LONG).show()
        }
    }

    private fun openSelected(packageName: String, label: String) {
        try {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
                ?: throw IllegalStateException("No launchable activity found. Check that the app is installed and enabled.")
            startActivity(launch)
            status.text = "Opened $label."
        } catch (error: Exception) {
            status.text = "Could not open $label (${error.javaClass.simpleName}): ${error.message ?: "unknown error"}"
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
        }
    }

    private fun exportDiagnostics() {
        try {
            exportDiagnosticsSafely()
        } catch (error: Exception) {
            showUiFailure("Export diagnostics", error)
        }
    }

    private fun exportDiagnosticsSafely() {
        val report = AccessibilityDiagnostics(this).export()
        if (report.isBlank()) {
            Toast.makeText(this, "No Agogo or ChatGPT diagnostics captured yet. Open either app first.", Toast.LENGTH_LONG).show()
            return
        }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Hooker accessibility diagnostics")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        startActivity(Intent.createChooser(share, "Export Hooker diagnostics"))
    }

    private fun startWorkflow() {
        try {
            startWorkflowSafely()
        } catch (error: Exception) {
            fail("Start transfer failed (${error.javaClass.simpleName}): ${error.message ?: "unknown error"}")
        }
    }

    private fun startWorkflowSafely() {
        if (endpoints.size < 2) { status.text = "Agogo and ChatGPT are required."; return }
        val source = endpoints[sourceSpinner.selectedItemPosition]
        val destination = endpoints[destinationSpinner.selectedItemPosition]
        if (source.packageName == destination.packageName) {
            status.text = "Choose two different applications."; return
        }
        if (!HookerAccessibilityService.isConnected()) {
            status.text = "Enable Hooker's Accessibility Service first."; return
        }
        val existing = WorkflowStore(this).load()
        if (existing != null && existing.phase.isPostDispatchUnresolved) {
            status.text = "Start blocked: an unresolved execution is retained. Resolve it before starting another transfer."
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val oldText = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val store = WorkflowStore(this)
        val candidate = WorkflowSnapshot(
            WorkflowPhase.FINDING_SOURCE_LATEST, source.packageName, destination.packageName,
            clipboardBeforeCopyHash = sha256(oldText),
            workflowId = UUID.randomUUID().toString(),
            executionId = UUID.randomUUID().toString()
        )
        // New workflow identity is installed only through the store's atomic start boundary.
        if (!store.startNewWorkflow(candidate)) {
            status.text = "Start refused: an existing workflow is active or state changed. Refresh status before retrying."
            return
        }
        val persisted = store.load()
        if (persisted?.workflowId != candidate.workflowId ||
            persisted.executionId != candidate.executionId ||
            persisted.phase != WorkflowPhase.FINDING_SOURCE_LATEST) {
            status.text = "Start refused: workflow state changed or could not be persisted. Refresh status before retrying."
            return
        }
        if (!store.runIfCurrent(persisted) { launchEndpoint(source.packageName) }) {
            status.text = "Start cancelled: workflow state changed before source launch."
        }
    }

    private fun captureClipboard(action: String) {
        try {
            captureClipboardSafely(action)
        } catch (error: Exception) {
            fail("Clipboard capture failed (${error.javaClass.simpleName}): ${error.message ?: "unknown error"}")
        }
    }

    private fun captureClipboardSafely(action: String) {
        val store = WorkflowStore(this)
        val state = store.load() ?: return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        if (text.isNullOrEmpty()) { fail("Clipboard did not contain a text response."); return }
        val hash = sha256(text)
        if (hash == state.clipboardBeforeCopyHash) {
            fail("Copy action did not produce new clipboard content; refusing stale data."); return
        }
        val memory = ResponseMemoryStore(File(filesDir, "response-memory"))
        if (action == ACTION_CAPTURE_DESTINATION) {
            val sourceRecord = state.sourceResponseId.takeIf { it.isNotBlank() }?.let(memory::get)
            if (sourceRecord?.transferStatus != TransferStatus.SENT) {
                store.save(state.copy(
                    phase = WorkflowPhase.UNKNOWN,
                    failureReason = "Destination response cannot complete the workflow until source delivery is verified."
                ))
                status.text = "Stopped safely: source delivery is not verified; destination response was not accepted."
                return
            }
        }
        try {
            val saved = memory.saveOrGet(
                workflowId = state.workflowId,
                executionId = state.executionId,
                sourceApp = if (action == ACTION_CAPTURE_SOURCE) state.sourcePackage else state.destinationPackage,
                exactText = text
            )
            val persisted = memory.get(saved.id)
                ?: throw IllegalStateException("Saved response could not be read back")
            if (!ResponseMemoryIntegrity.verify(persisted, text) ||
                persisted.workflowId != state.workflowId ||
                persisted.executionId != state.executionId) {
                throw IllegalStateException("Persisted response failed exact-text or metadata verification")
            }
            if (!persisted.transferStatus.permitsWorkflowUse) {
                throw IllegalStateException(
                    "Persisted response is quarantined (${persisted.transferStatus}); workflow continuation is refused"
                )
            }
            if (action == ACTION_CAPTURE_SOURCE) {
                store.save(state.copy(
                    phase = WorkflowPhase.WAITING_DESTINATION_COMPOSER,
                    clipboardBeforeCopyHash = hash,
                    scrollSteps = 0,
                    previousViewport = "",
                    failureReason = "",
                    sourceResponseId = saved.id
                ))
                val committed = store.load()
                if (committed == null ||
                    committed.workflowId != state.workflowId ||
                    committed.executionId != state.executionId ||
                    committed.phase != WorkflowPhase.WAITING_DESTINATION_COMPOSER ||
                    committed.sourceResponseId != saved.id) {
                    status.text = "Source response was saved, but workflow state changed before destination launch. Transfer remains stopped."
                    return
                }
                status.text = "Source response persisted and integrity-verified. Launching destination…"
                if (!store.runIfCurrent(committed) { launchEndpoint(state.destinationPackage) }) {
                    status.text = "Destination launch cancelled: workflow state changed after source capture."
                }
            } else {
                store.save(state.copy(
                    phase = WorkflowPhase.COMPLETED,
                    failureReason = "",
                    destinationResponseId = saved.id
                ))
                val committed = store.load()
                if (committed?.workflowId != state.workflowId ||
                    committed.executionId != state.executionId ||
                    committed.phase != WorkflowPhase.COMPLETED ||
                    committed.destinationResponseId != saved.id) {
                    status.text = "Destination response was saved, but completion could not be committed. Workflow remains unresolved."
                    return
                }
                status.text = "Destination response persisted and integrity-verified."
            }
        } catch (error: Exception) {
            fail("Response Memory write/read-back failed: ${error.message ?: "unknown error"}")
        }
    }

    private fun launchEndpoint(packageName: String) {
        try {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
                ?: throw IllegalStateException("No launch activity found for $packageName.")
            startActivity(launch)
            renderStatus()
        } catch (error: Exception) {
            fail("Could not launch $packageName (${error.javaClass.simpleName}): ${error.message ?: "unknown error"}")
        }
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun fail(message: String) {
        val persistence = runCatching {
            val store = WorkflowStore(this)
            store.load()?.let { state ->
                val uncertain = state.phase.isPostDispatchUnresolved
                if (state.sourceResponseId.isNotBlank()) {
                    runCatching {
                        val memory = ResponseMemoryStore(File(filesDir, "response-memory"))
                        if (memory.get(state.sourceResponseId) != null) {
                            memory.updateTransferStatus(
                                state.sourceResponseId,
                                if (uncertain) TransferStatus.UNKNOWN else TransferStatus.FAILED
                            )
                        }
                    }
                }
                store.save(state.copy(
                    phase = if (uncertain) WorkflowPhase.UNKNOWN else WorkflowPhase.FAILED,
                    failureReason = message
                ))
            }
        }
        status.text = if (persistence.isFailure) {
            "Stopped safely: $message (workflow state could not be persisted)"
        } else "Stopped safely: $message"
        Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
    }

    private fun showUiFailure(operation: String, error: Throwable) {
        val message = "$operation failed (${error.javaClass.simpleName}): ${error.message ?: "unknown error"}"
        status.text = message
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun renderStatus() {
        val state = WorkflowStore(this).load()
        status.text = when {
            state == null -> "Ready. Select source and destination, then start."
            state.phase == WorkflowPhase.COMPLETED -> "Workflow complete. Both responses are in Response Memory."
            state.phase == WorkflowPhase.FAILED || state.phase == WorkflowPhase.UNKNOWN ->
                "Workflow ${state.phase}: ${state.failureReason}"
            state.phase == WorkflowPhase.SUBMITTING_DESTINATION || state.phase == WorkflowPhase.VERIFYING_SUBMISSION ->
                "Submission is being verified. Hooker will not submit again automatically."
            else -> "Workflow: ${state.phase}"
        }
    }

    companion object {
        const val ACTION_CAPTURE_SOURCE = "com.hooker.action.CAPTURE_SOURCE"
        const val ACTION_CAPTURE_DESTINATION = "com.hooker.action.CAPTURE_DESTINATION"
    }
}
