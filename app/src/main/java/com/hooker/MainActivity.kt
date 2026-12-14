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
            text = "Discovery-only mode. No messages are read, typed, or sent."
        }
        packages = TextView(this)

        val settings = Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val dump = Button(this).apply {
            text = "Arm endpoint tree capture"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets)
                if (HookerAccessibilityService.armTreeDump()) {
                    displayedDump = null
                    status.text = "Capture armed. Open Agogo browser or ChatGPT Android. The next accessibility update from a detected endpoint is captured once."
                } else {
                    status.text = "Both endpoints must be detected and Hooker's Accessibility Service must be connected. Refresh and check Accessibility settings."
                }
            }
        }
        val copy = Button(this).apply {
            text = "Copy Dump"
            setOnClickListener { copyDump() }
        }
        val save = Button(this).apply {
            text = "Save Dump to File"
            setOnClickListener { saveDump() }
        }
        val refresh = Button(this).apply {
            text = "Refresh endpoint discovery"
            setOnClickListener { refreshTargets() }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            addView(TextView(this@MainActivity).apply {
                text = "Hooker — Agogo ↔ ChatGPT discovery"
                textSize = 22f
            })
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
            status.text = "Endpoint structure captured (${currentDump.length} characters). Copy or save it for selector review."
        }
    }

    private fun copyDump() {
        val dump = HookerAccessibilityService.latestDump
        if (dump.isNullOrEmpty()) {
            status.text = "No dump available. Arm a capture and switch to Agogo browser or ChatGPT Android first."
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("HookerEndpointTree", dump))
        status.text = "Endpoint tree copied (${dump.length} characters)."
        displayedDump = dump
    }

    private fun saveDump() {
        val dump = HookerAccessibilityService.latestDump
        if (dump.isNullOrEmpty()) {
            status.text = "No dump available. Arm a capture and switch to Agogo browser or ChatGPT Android first."
            return
        }
        try {
            val directory = getExternalFilesDir(null) ?: filesDir
            val output = File(directory, "endpoint-tree.txt")
            output.writeText(dump, Charsets.UTF_8)
            status.text = "Endpoint tree saved to: ${output.absolutePath}"
            Toast.makeText(this, "Saved: ${output.absolutePath}", Toast.LENGTH_LONG).show()
            displayedDump = dump
        } catch (error: Exception) {
            status.text = "Could not save endpoint tree: ${error.message ?: "unknown error"}"
        }
    }

    private fun refreshTargets() {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val launchables: List<ResolveInfo> = packageManager.queryIntentActivities(launcherIntent, 0)
        val found = linkedMapOf<String, Pair<String, TargetAppClassifier.Role>>()
        for (info in launchables) {
            val activityInfo = info.activityInfo ?: continue
            val label = info.loadLabel(packageManager)?.toString() ?: continue
            val role = TargetAppClassifier.classify(label) ?: continue
            found[activityInfo.packageName] = label to role
        }
        val rolesFound = found.values.map { it.second }.toSet()
        detectedTargets = if (rolesFound.size == 2) found.keys else emptySet()
        packages.text = buildString {
            appendLine("Requested endpoints:")
            appendLine("Agogo browser: " + if (TargetAppClassifier.Role.AGOGO_BROWSER in rolesFound) "detected" else "NOT DETECTED")
            appendLine("ChatGPT Android: " + if (TargetAppClassifier.Role.CHATGPT_ANDROID in rolesFound) "detected" else "NOT DETECTED")
            if (found.isNotEmpty()) {
                appendLine("Detected launcher entries:")
                found.forEach { (pkg, entry) -> appendLine("${entry.first} — ${entry.second} ($pkg)") }
            }
            if (rolesFound.size != 2) append("Capture remains disabled until both endpoint labels are detected.")
            else append("Both endpoint packages discovered. Package IDs are device-derived, not assumed.")
        }
        HookerAccessibilityService.configureTargetPackages(detectedTargets)
    }
}
