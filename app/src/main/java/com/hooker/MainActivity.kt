package com.hooker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    companion object {
        private const val THEME_PREFERENCES = "hooker_appearance"
        private const val KEY_DARK_MODE = "dark_mode"
    }

    private lateinit var status: TextView
    private lateinit var packages: TextView
    private var detectedTargets: Set<String> = emptySet()
    private var detectedChatGptPackage: String? = null
    private var displayedDump: String? = null

    private fun isDarkModeEnabled(): Boolean =
        getSharedPreferences(THEME_PREFERENCES, MODE_PRIVATE)
            .getBoolean(KEY_DARK_MODE, false)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(
            if (isDarkModeEnabled()) {
                android.R.style.Theme_Material_NoActionBar
            } else {
                android.R.style.Theme_Material_Light_NoActionBar
            }
        )
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Diagnostic mode. The DeepSeek test button sends a fixed test message."
        }
        packages = TextView(this)

        val settings = Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val enableNotifications = Button(this).apply {
            text = "Enable outcome notifications"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 226)
                } else {
                    HookerNotifications.ensureChannel(this@MainActivity)
                    status.text = "Outcome notifications are available on this device."
                }
            }
        }
        val toggleDarkMode = Button(this).apply {
            text = if (isDarkModeEnabled()) "Switch to light mode" else "Switch to dark mode"
            setOnClickListener {
                getSharedPreferences(THEME_PREFERENCES, MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DARK_MODE, !isDarkModeEnabled())
                    .apply()
                recreate()
            }
        }

        val testSend = Button(this).apply {
            text = "Test DeepSeek Send"
            setOnClickListener {
                if (HookerAccessibilityService.startDeepSeekTest()) {
                    status.text = "Transfer running. DeepSeek is being opened."
                } else {
                    status.text = HookerAccessibilityService.latestTransferStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                    LongToastNotifier.show(this@MainActivity, status.text)
                }
            }
        }
        val crossAppTransfer = Button(this).apply {
            text = "Extract & Prepare ChatGPT Transfer"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armDeepSeekToChatGPTTransfer()) {
                    status.text = "Armed. Switch to DeepSeek. Hooker extracts its latest text-bearing message, opens ChatGPT, and stops safely because ChatGPT controls are not verified yet."
                } else {
                    status.text = HookerAccessibilityService.latestCrossAppStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }
        val copyExtracted = Button(this).apply {
            text = "Copy Extracted Response"
            setOnClickListener { copyExtractedResponse() }
        }
        val diagnostics = Button(this).apply {
            text = "View Diagnostics"
            setOnClickListener { showDiagnostics() }
        }

        val dump = Button(this).apply {
            text = "Arm Dump Tree"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armTreeDump()) {
                    displayedDump = null
                    status.text = "Dump armed. Switch to ChatGPT or DeepSeek. The next accessibility update from a detected app will be captured once."
                } else {
                    status.text = "No detected target app or Accessibility Service disconnected. Refresh and enable Hooker in Accessibility settings."
                }
            }
        }
        val unfilteredDump = Button(this).apply {
            text = "Arm UNFILTERED Dump"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armUnfilteredTreeDump()) {
                    displayedDump = null
                    status.text =
                        "Unfiltered structural dump armed. Switch to ChatGPT full-screen. " +
                        "All visited nodes will be emitted within the 3000-node / 60-depth limits. " +
                        "Node text is never read and content descriptions remain redacted except safe control labels."
                } else {
                    status.text =
                        "Could not arm unfiltered dump. Refresh detected apps and confirm Hooker's Accessibility Service is enabled."
                }
            }
        }

        val dumpLastMessage = Button(this).apply {
            text = "Dump Last Message"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armLastMessageDump()) {
                    displayedDump = null
                    status.text = "Last-message dump armed. Switch to DeepSeek; only text inside the last three chat_message_list children will be captured."
                } else {
                    status.text = "Could not arm extraction. Confirm DeepSeek is installed and Hooker's Accessibility Service is enabled."
                }
            }
        }

        val armChatGptDump = Button(this).apply {
            text = "Arm ChatGPT Dump"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armChatGptTreeDump()) {
                    status.text = "Armed for ChatGPT. Switch to ChatGPT and tap its composer. Hooker polls every 500ms for up to 60 seconds. It captures when the ChatGPT composer is focused and visible, or immediately when a known context-limit banner is visible, even if the composer is not focused. The context scan reports only matched phrase and node metadata, not arbitrary chat text."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptCaptureStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }
        val dumpChatGptLastMessage = Button(this).apply {
            text = "Dump Last Message (ChatGPT)"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armChatGptLastMessageDump()) {
                    status.text = "Armed for ChatGPT. Tap its composer. Hooker polls for a focused, visible composer or a visible context-limit banner. A context-limit banner causes a structural-only capture; otherwise it tries chat_message_list. If that ID is absent, it saves a structural tree to discover the actual message container."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptCaptureStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }

        val testChatGptSafetyGate = Button(this).apply {
            text = "Test ChatGPT Safety Gate"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armChatGptSafetyGateTest()) {
                    status.text = "Launching ChatGPT. Hooker waits for its foreground window-change event, then runs a read-only structural check. No composer or Send actions are performed."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptSafetyGateStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }

        val testChatGptDiscovery = Button(this).apply {
            text = "TEST CHATGPT DISCOVERY"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.startChatGptDiscoveryTest()) {
                    status.text = "Launching ChatGPT for isolated read-only discovery. DeepSeek extraction is bypassed."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptDiscoveryStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }

        val testChatGptInsertion = Button(this).apply {
            text = "TEST CHATGPT INSERTION (NO SEND)"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.startChatGptInsertionDiagnostic()) {
                    status.text = "Launching ChatGPT. Hooker inserts a fixed diagnostic draft, verifies it, and clears it only if the composer still contains that exact text. It never taps Send or Stop."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptInsertionStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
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
            text = "Refresh installed-app check"
            setOnClickListener { refreshTargets() }
        }
        val buildInfo = TextView(this).apply {
            text = "Build ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\nCommit ${BuildConfig.GIT_COMMIT.take(12)}"
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            addView(TextView(this@MainActivity).apply {
                text = "Hooker"
                textSize = 24f
            })
            addView(packages)
            addView(settings)
            addView(enableNotifications)
            addView(toggleDarkMode)
            addView(testSend)
            addView(crossAppTransfer)
            addView(copyExtracted)
            addView(diagnostics)
            addView(dump)
            addView(unfilteredDump)
            addView(dumpLastMessage)
            addView(armChatGptDump)
            addView(dumpChatGptLastMessage)
            addView(testChatGptSafetyGate)
            addView(testChatGptDiscovery)
            addView(testChatGptInsertion)
            addView(copy)
            addView(save)
            addView(refresh)
            addView(status)
            addView(buildInfo)
        }
        setContentView(layout)
        refreshTargets()
    }

    override fun onResume() {
        super.onResume()
        HookerAccessibilityService.latestTransferStatus?.let { result ->
            if (result != "RUNNING") status.text = "DeepSeek test: " + result
        }
        HookerAccessibilityService.latestCrossAppStatus?.let { result ->
            status.text = "DeepSeek → ChatGPT: " + result
        }
        HookerAccessibilityService.latestChatGptCaptureStatus?.let { result ->
            status.text = "ChatGPT diagnostic: " + result
        }
        HookerAccessibilityService.latestChatGptSafetyGateStatus?.let { result ->
            status.text = "ChatGPT safety gate: " + result
        }
        HookerAccessibilityService.latestChatGptDiscoveryStatus?.let { result ->
            status.text = "ChatGPT discovery test: " + result
        }
        HookerAccessibilityService.latestChatGptInsertionStatus?.let { result ->
            status.text = "ChatGPT insertion diagnostic: " + result
        }
        val currentDump = HookerAccessibilityService.latestDump
        if (currentDump != null && currentDump !== displayedDump) {
            displayedDump = currentDump
            status.text = if (
                HookerAccessibilityService.latestChatGptCaptureStatus == "CAPTURED_CONTEXT_LIMIT_INDICATOR"
            ) {
                "Context-limit indicator detected. Structural diagnostic captured (" +
                    currentDump.length + " characters). Copy or save it from this screen."
            } else {
                "Diagnostic dump captured in memory (" + currentDump.length +
                    " characters). Copy or save it from this screen."
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 226) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            status.text = if (granted) {
                HookerNotifications.ensureChannel(this)
                "Outcome notifications enabled."
            } else {
                "Notification permission denied. Diagnostics remain available, but background outcome notifications are unavailable."
            }
        }
    }

    private fun copyExtractedResponse() {
        val message = HookerAccessibilityService.latestExtractedMessage
        if (message.isNullOrBlank()) {
            status.text = "No extracted response is available yet. Run Extract & Prepare ChatGPT Transfer first."
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("HookerExtractedResponse", message))
        status.text = "Extracted response copied (" + message.length + " characters)."
        Toast.makeText(this, "Extracted response copied", Toast.LENGTH_SHORT).show()
    }

    private fun showDiagnostics() {
        val logText = TextView(this).apply {
            text = DiagnosticLogger.snapshot()
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(
                logText,
                android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Diagnostics (last 160 entries)")
            .setView(scroll)
            .setPositiveButton("Copy Logs") { _, _ -> copyLogs() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun copyLogs() {
        val logs = DiagnosticLogger.snapshot()
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("HookerDiagnostics", logs))
        status.text = "Diagnostic logs copied to clipboard."
        Toast.makeText(this, "Hooker logs copied", Toast.LENGTH_SHORT).show()
    }

    private fun copyDump() {
        val dump = HookerAccessibilityService.latestDump
        if (dump.isNullOrEmpty()) {
            status.text = "No dump available. Use Arm Dump Tree or Dump Last Message, then switch to the target app."
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("HookerDump", dump))
        status.text = "Diagnostic dump copied to clipboard (" + dump.length + " characters)."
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
            status.text = "Diagnostic dump saved to: " + output.absolutePath
            Toast.makeText(this, "Saved: " + output.absolutePath, Toast.LENGTH_LONG).show()
            displayedDump = dump
        } catch (error: Exception) {
            status.text = "Could not save diagnostic dump: " + (error.message ?: "unknown error")
        }
    }

    private fun refreshTargets() {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val launchables: List<ResolveInfo> =
            packageManager.queryIntentActivities(launcherIntent, 0)

        val found = linkedMapOf<String, String>()
        for (info in launchables) {
            val activityInfo = info.activityInfo ?: continue
            val label = info.loadLabel(packageManager)?.toString() ?: continue
            if (label.contains("ChatGPT", ignoreCase = true) ||
                label.contains("DeepSeek", ignoreCase = true)) {
                found[activityInfo.packageName] = label
            }
        }
        detectedTargets = found.keys
        val chatGptMatches = found.entries.filter {
            it.value.contains("ChatGPT", ignoreCase = true)
        }
        // Never silently choose between multiple apps with a ChatGPT-like label.
        detectedChatGptPackage = chatGptMatches.singleOrNull()?.key
        packages.text = buildString {
            if (found.isEmpty()) {
                appendLine("No launchable apps named ChatGPT or DeepSeek were detected.")
            } else {
                appendLine("Detected target applications:")
                found.entries.forEach { (pkg, label) -> appendLine("$label ($pkg)") }
            }
            append("ChatGPT diagnostic target: ")
            append(
                when (chatGptMatches.size) {
                    0 -> "not detected"
                    1 -> chatGptMatches.single().key
                    else -> "ambiguous (" + chatGptMatches.size + " matching launchable apps); capture disabled"
                }
            )
        }
        HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
    }
}
