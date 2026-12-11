package com.hooker

import android.app.Activity
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var packages: TextView
    private var detectedTargets: Set<String> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Read-only diagnostic mode. Raw chat text is not logged."
        }
        packages = TextView(this)

        val settings = Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val dump = Button(this).apply {
            text = "Arm Dump Tree"
            setOnClickListener {
                refreshTargets()
                HookerAccessibilityService.configureTargetPackages(detectedTargets)
                if (HookerAccessibilityService.armTreeDump()) {
                    status.text = "Dump armed. Switch to ChatGPT or DeepSeek. The next accessibility update from a detected app will be captured once."
                } else {
                    status.text = "No detected target app or Accessibility Service disconnected. Refresh and enable Hooker in Accessibility settings."
                }
            }
        }
        val refresh = Button(this).apply {
            text = "Refresh installed-app check"
            setOnClickListener { refreshTargets() }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            addView(TextView(this@MainActivity).apply {
                text = "Hooker diagnostics"
                textSize = 24f
            })
            addView(packages)
            addView(settings)
            addView(dump)
            addView(refresh)
            addView(status)
        }
        setContentView(layout)
        refreshTargets()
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
        packages.text = if (found.isEmpty()) {
            "No launchable apps named ChatGPT or DeepSeek were detected."
        } else {
            "Detected target applications:\n" +
                found.entries.joinToString("\n") { (pkg, label) -> "$label ($pkg)" }
        }
        HookerAccessibilityService.configureTargetPackages(detectedTargets)
    }
}
