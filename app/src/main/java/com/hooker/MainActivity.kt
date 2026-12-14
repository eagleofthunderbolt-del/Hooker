package com.hooker

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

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
        val refresh = Button(this).apply { text = "Refresh status"; setOnClickListener { renderStatus() } }
        val reset = Button(this).apply {
            text = "Reset workflow"
            setOnClickListener {
                WorkflowStore(this@MainActivity).clear()
                status.text = "Workflow journal reset. Stored responses are retained."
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
            addView(enable); addView(start); addView(refresh); addView(reset); addView(status)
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

    private fun startWorkflow() {
        if (endpoints.size < 2) { status.text = "Agogo and ChatGPT are required."; return }
        val source = endpoints[sourceSpinner.selectedItemPosition]
        val destination = endpoints[destinationSpinner.selectedItemPosition]
        if (source.packageName == destination.packageName) {
            status.text = "Choose two different applications."; return
        }
        if (!HookerAccessibilityService.isConnected()) {
            status.text = "Enable Hooker's Accessibility Service first."; return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val oldText = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        WorkflowStore(this).save(WorkflowSnapshot(
            WorkflowPhase.FINDING_SOURCE_LATEST, source.packageName, destination.packageName,
            clipboardBeforeCopyHash = ResponseMemory.sha256(oldText)
        ))
        launchEndpoint(source.packageName)
    }

    private fun captureClipboard(action: String) {
        val store = WorkflowStore(this)
        val state = store.load() ?: return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        if (text.isNullOrEmpty()) { fail("Clipboard did not contain a text response."); return }
        val hash = ResponseMemory.sha256(text)
        if (hash == state.clipboardBeforeCopyHash) {
            fail("Copy action did not produce new clipboard content; refusing stale data."); return
        }
        try {
            if (action == ACTION_CAPTURE_SOURCE) {
                ResponseMemory(this).save("source", state.sourcePackage, text)
                store.save(state.copy(
                    phase = WorkflowPhase.WAITING_DESTINATION_COMPOSER,
                    clipboardBeforeCopyHash = hash, scrollSteps = 0, previousViewport = "", failureReason = ""
                ))
                status.text = "Source response saved (${text.toByteArray(Charsets.UTF_8).size} bytes). Launching destination…"
                launchEndpoint(state.destinationPackage)
            } else {
                ResponseMemory(this).save("destination", state.destinationPackage, text)
                store.save(state.copy(phase = WorkflowPhase.COMPLETED, failureReason = ""))
                status.text = "Workflow complete. Destination response saved (${text.toByteArray(Charsets.UTF_8).size} bytes)."
            }
        } catch (error: Exception) {
            fail("Response Memory write failed: ${error.message ?: "unknown error"}")
        }
    }

    private fun launchEndpoint(packageName: String) {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) { fail("No launch activity found for $packageName."); return }
        try { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); renderStatus() }
        catch (error: Exception) { fail("Could not launch $packageName: ${error.message ?: "unknown error"}") }
    }

    private fun fail(message: String) {
        val store = WorkflowStore(this)
        store.load()?.let { store.save(it.copy(phase = WorkflowPhase.FAILED, failureReason = message)) }
        status.text = "Stopped safely: $message"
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
