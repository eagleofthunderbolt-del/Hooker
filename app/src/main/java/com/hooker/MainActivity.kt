package com.hooker

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var packages: TextView
    private var detectedTargets: Set<String> = emptySet()
    private var displayedDump: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Read-only diagnostic mode. Raw chat text is not accessed or stored."
        }
        packages = TextView(this)
        val settings = Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val dump = Button(this).apply {
            text = "Arm Dump Tree"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets)
                if (HookerAccessibilityService.armTreeDump()) {
                    displayedDump = null
                    status.text = "Dump armed. Switch to ChatGPT or DeepSeek. The next accessibility update from a detected app will be captured once."
                } else {
                    status.text = "No detected target app or Accessibility Service disconnected. Refresh and enable Hooker in Accessibility settings."
                }
            }
        }
        val copy = Button(this).apply { text = "Copy Dump"; setOnClickListener { copyDump() } }
        val save = Button(this).apply { text = "Save Dump to File"; setOnClickListener { saveDump() } }
        val refresh = Button(this).apply { text = "Refresh installed-app check"; setOnClickListener { refreshTargets() } }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            addView(TextView(this@MainActivity).apply { text = "Hooker diagnostics"; textSize = 24f })
            addView(packages)
            addView(settings)
            addView(dump)
            addView(copy)
            addView(save)
            addView(refresh)
            addView(status)
        }
        setContentView(layout)
        refreshTargets()
    }

    override fun onResume() {
        super.onResume()
        val currentDump = HookerAccessibilityService.latestDump
        if (currentDump != null && currentDump !== displayedDump) {
            displayedDump = currentDump
            status.text = if (HookerAccessibilityService.latestCaptureStatus == CaptureStatus.CAPTURED_PANE_UNVERIFIED) "Captured ${currentDump.length} characters from target windows. Pane identity is unverified; this is not proof of two distinct panes. Copy or save the diagnostic output." else "PARTIAL COVERAGE: one or more target windows were unavailable. Pane identity remains unverified. Output: ${currentDump.length} characters."
            return
        }
        when (HookerAccessibilityService.latestCaptureStatus) {
            CaptureStatus.FAILED_ROOT_VALIDATION ->
                status.text = "Capture stopped: no matching target-app accessibility root became available after 5 qualifying updates. Arm a new capture and retry."
            CaptureStatus.FAILED_CAPTURE ->
                status.text = "Capture failed while reading the target accessibility tree. No dump was retained. Arm a new capture to retry."
            CaptureStatus.FAILED_SERVICE_INTERRUPTED ->
                status.text = "Capture was cancelled because Android interrupted the Accessibility Service. Arm a new capture after the service resumes."
            CaptureStatus.CAPTURED_PANE_UNVERIFIED ->
                status.text = "Target windows captured, but semantic pane identity is UNKNOWN. Do not treat this as proof of two distinct panes."
            CaptureStatus.PARTIAL_COVERAGE ->
                status.text = "Partial target-window capture. Pane identity is UNKNOWN; do not treat this as a complete split-screen dump."
            CaptureStatus.FAILED_SERVICE_STOPPED ->
                status.text = "Capture was interrupted because the Accessibility Service stopped. Re-enable the service if needed, then arm a new capture."
            else -> Unit
        }
    }

    private fun copyDump() {
        val dump = HookerAccessibilityService.latestDump
        if (dump.isNullOrEmpty()) {
            status.text = "No dump available. Arm a capture and switch to ChatGPT or DeepSeek first."
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("HookerDump", dump))
        status.text = "Diagnostic dump copied to clipboard (${dump.length} characters)."
        displayedDump = dump
    }

    private fun saveDump() {
        val dump = HookerAccessibilityService.latestDump
        if (dump.isNullOrEmpty()) {
            status.text = "No dump available. Arm a capture and switch to ChatGPT or DeepSeek first."
            return
        }
        try {
            val directory = getExternalFilesDir(null) ?: filesDir
            val output = File(directory, "dump.txt")
            output.writeText(dump, Charsets.UTF_8)
            status.text = "Diagnostic dump saved to: ${output.absolutePath}"
            Toast.makeText(this, "Saved: ${output.absolutePath}", Toast.LENGTH_LONG).show()
            displayedDump = dump
        } catch (error: Exception) {
            status.text = "Could not save diagnostic dump: ${error.message ?: "unknown error"}"
        }
    }

    private fun refreshTargets() {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val launchables: List<ResolveInfo> = packageManager.queryIntentActivities(launcherIntent, 0)
        val found = linkedMapOf<String, String>()
        for (info in launchables) {
            val activityInfo = info.activityInfo ?: continue
            val label = info.loadLabel(packageManager)?.toString() ?: continue
            if (TargetApplications.isSupportedPackage(activityInfo.packageName)) {
                found[activityInfo.packageName] = label
            }
        }
        detectedTargets = found.keys
        packages.text = if (found.isEmpty()) {
            "No launchable apps named ChatGPT or DeepSeek were detected."
        } else {
            "Detected target applications:\n" + found.entries.joinToString("\n") { (pkg, label) -> "$label ($pkg)" }
        }
        HookerAccessibilityService.configureTargetPackages(detectedTargets)
    }
}
