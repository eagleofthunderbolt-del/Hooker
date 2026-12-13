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
import android.os.Handler
import android.os.Looper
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
    private val countdownHandler = Handler(Looper.getMainLooper())
    private var countdownRunnable: Runnable? = null
    private var countdownRemaining = 0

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
        val runAutomationLoop = Button(this).apply {
            text = "START SAFE PROTOTYPE"
            textSize = 18f
            setOnClickListener { beginAutomationCountdown() }
        }
        val stopAutomationLoop = Button(this).apply {
            text = "STOP LOOP"
            textSize = 18f
            setOnClickListener {
                cancelAutomationCountdown("Countdown cancelled.")
                HookerAccessibilityService.stopAutomationLoop()
                status.text = HookerAccessibilityService.latestAutomationLoopStatus ?: "STOP_REQUESTED"
            }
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
                    status.text =
                        "Unfiltered structural dump armed. Switch to ChatGPT full-screen. " +
                        "All visited nodes are emitted within the 3000-node / 60-depth limits; " +
                        "node text is never read and content descriptions remain redacted except safe control labels."
                } else {
                    status.text = "No detected target app or Accessibility Service disconnected. Refresh and enable Hooker in Accessibility settings."
                }
            }
        }
        val armChatGptDump = Button(this).apply {
            text = "Arm ChatGPT Dump + Test123 Probe"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armChatGptTreeDump("Test123")) {
                    status.text = "Armed for ChatGPT. Keep Test123 visible in the existing split-screen conversation; do not tap the composer or change the split-screen layout. Hooker captures the structural tree and compares visible TextView.text values against Test123 (case-insensitive) inside the unique scrollable region, excluding the composer subtree. It records only the match result and counts; raw text is not logged or retained."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptCaptureStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }
        val armLastMessagesStructureDump = Button(this).apply {
            text = "Arm ChatGPT Last 3 Message Structure Dump"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.armChatGptLastMessagesStructureDump()) {
                    displayedDump = null
                    status.text = "Read-only metadata diagnostic armed. Keep ChatGPT visible. It reports all visible scrollable candidates, including nested candidates, and the last three direct children of each. It does not emit message text, infer sender identity, or send."
                } else {
                    status.text = HookerAccessibilityService.latestChatGptCaptureStatus
                        ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }
        val testBackgroundChatGptInspection = Button(this).apply {
            text = "INSPECT INACTIVE CHATGPT SPLIT-SCREEN WINDOW"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                if (HookerAccessibilityService.startBackgroundChatGptInspection()) {
                    status.text = "Passive inspection armed. Keep Hooker foreground and ChatGPT inactive in the other split-screen pane. Do not switch apps or interact with ChatGPT."
                } else {
                    status.text = HookerAccessibilityService.latestBackgroundChatGptInspectionStatus ?: "FAILED_SERVICE_DISCONNECTED"
                }
            }
        }
        val testChatGptInsertion = Button(this).apply {
            text = "TEST CHATGPT DISCOVERY + INSERTION (NO SEND)"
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
        val testChatGptSend = Button(this).apply {
            text = "SEND ONE CHATGPT TEST MESSAGE"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Send a test message?")
                    .setMessage("Hooker will send one clearly marked test message to the currently open ChatGPT conversation. It will not retry if delivery is uncertain. Continue?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Send once") { _, _ ->
                        refreshTargets()
                        HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                        if (HookerAccessibilityService.startChatGptSendTest()) {
                            status.text = "One-shot ChatGPT send test started. Do not tap Send manually while it runs."
                        } else {
                            status.text = HookerAccessibilityService.latestChatGptSendTestStatus
                                ?: "FAILED_SERVICE_DISCONNECTED"
                        }
                    }
                    .show()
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
            addView(runAutomationLoop)
            addView(stopAutomationLoop)
            addView(status)
            addView(settings)
            addView(enableNotifications)
            addView(toggleDarkMode)
            val developerDiagnostics = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = android.view.View.GONE
                addView(testSend)
                addView(crossAppTransfer)
                addView(copyExtracted)
                addView(diagnostics)
                addView(dump)
                addView(armChatGptDump)
                addView(armLastMessagesStructureDump)
                addView(testBackgroundChatGptInspection)
                addView(testChatGptInsertion)
                addView(testChatGptSend)
                addView(copy)
                addView(save)
                addView(refresh)
            }
            val diagnosticsToggle = Button(this@MainActivity).apply {
                text = "Developer Diagnostics  ▼"
                setOnClickListener {
                    val expanded = developerDiagnostics.visibility != android.view.View.VISIBLE
                    developerDiagnostics.visibility = if (expanded) android.view.View.VISIBLE else android.view.View.GONE
                    text = if (expanded) "Developer Diagnostics  ▲" else "Developer Diagnostics  ▼"
                }
            }
            addView(diagnosticsToggle)
            addView(developerDiagnostics)
            addView(buildInfo)
        }
        setContentView(layout)
        refreshTargets()
    }

    private fun beginAutomationCountdown() {
        cancelAutomationCountdown(null)
        refreshTargets()
        HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
        countdownRemaining = 5
        status.text = "Starting in 5 seconds. Switch to split-screen with DeepSeek and ChatGPT visible."
        Toast.makeText(this, "Hooker starts in 5 seconds. Switch to split-screen now.", Toast.LENGTH_LONG).show()
        val task = object : Runnable {
            override fun run() {
                if (countdownRemaining > 1) {
                    countdownRemaining--
                    status.text = "Starting in $countdownRemaining seconds. Keep both target apps visible."
                    countdownHandler.postDelayed(this, 1_000L)
                } else {
                    countdownRunnable = null
                    status.text = "Checking target windows and starting the loop…"
                    refreshTargets()
                    HookerAccessibilityService.configureTargetPackages(detectedTargets, detectedChatGptPackage)
                    if (HookerAccessibilityService.runAutomationLoop()) {
                        status.text = "Prototype started. Current coordinator is one-way; unverified source roles are rejected."
                    } else {
                        status.text = HookerAccessibilityService.latestAutomationLoopStatus ?: "FAILED_AUTOMATION_LOOP"
                    }
                }
            }
        }
        countdownRunnable = task
        countdownHandler.postDelayed(task, 1_000L)
    }

    private fun cancelAutomationCountdown(message: String?) {
        countdownRunnable?.let(countdownHandler::removeCallbacks)
        countdownRunnable = null
        countdownRemaining = 0
        if (message != null) status.text = message
    }

    override fun onDestroy() {
        cancelAutomationCountdown(null)
        super.onDestroy()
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
        HookerAccessibilityService.latestChatGptSendTestStatus?.let { result ->
            status.text = "ChatGPT send test: " + result
        }
        HookerAccessibilityService.latestBackgroundChatGptInspectionStatus?.let { result ->
            status.text = "Background ChatGPT inspection: " + result
        }
        HookerAccessibilityService.latestAutomationLoopStatus?.let { result ->
            status.text = "Automation loop: " + result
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
            status.text = "No dump available. Arm Dump Tree, then switch to ChatGPT or DeepSeek."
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
