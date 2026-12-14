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
        val candidates = launchables.mapNotNull { info ->
            val activityInfo = info.activityInfo ?: return@mapNotNull null
            val label = info.loadLabel(packageManager)?.toString() ?: return@mapNotNull null
            val role = TargetAppClassifier.classify(activityInfo.packageName, label) ?: return@mapNotNull null
            TargetAppClassifier.Candidate(activityInfo.packageName, label, role)
        }
        val endpoints = TargetAppClassifier.uniqueEndpoints(candidates)
        detectedTargets = endpoints?.values?.map { it.packageName }?.toSet() ?: emptySet()
        packages.text = buildString {
            appendLine("Requested endpoints:")
            appendLine("Agogo browser: " + if (endpoints?.containsKey(TargetAppClassifier.Role.AGOGO_BROWSER) == true) "verified" else "NOT VERIFIED")
            appendLine("ChatGPT Android: " + if (endpoints?.containsKey(TargetAppClassifier.Role.CHATGPT_ANDROID) == true) "verified" else "NOT VERIFIED")
            candidates.forEach { appendLine("${it.label} — ${it.role} (${it.packageName})") }
            if (endpoints == null) append("Capture disabled: both exact package identities must resolve to one launcher entry each.")
            else append("Both exact package identities uniquely resolved from installed launcher activities.")
        }
        HookerAccessibilityService.configureTargetPackages(detectedTargets)
    }
}
