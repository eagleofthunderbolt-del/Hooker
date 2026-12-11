package com.hooker

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var packages: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Read-only diagnostic mode. Raw chat text is not logged."
        }
        packages = TextView(this).apply { text = installedTargetApps() }

        val settings = Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val dump = Button(this).apply {
            text = "Arm Dump Tree"
            setOnClickListener {
                if (HookerAccessibilityService.armTreeDump()) {
                    status.text = "Dump armed. Switch to ChatGPT or Gemini. The next accessibility update from that app will be captured once."
                } else {
                    status.text = "Accessibility service is not connected. Enable Hooker in Accessibility settings first."
                }
            }
        }
        val refresh = Button(this).apply {
            text = "Refresh installed-app check"
            setOnClickListener { packages.text = installedTargetApps() }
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
    }

    private fun installedTargetApps(): String {
        return "Installed target applications:\n" +
            "ChatGPT: ${installedLabel(HookerAccessibilityService.CHATGPT_PACKAGE)}\n" +
            "Gemini: ${installedLabel(HookerAccessibilityService.GEMINI_PACKAGE)}\n\n" +
            "Package IDs are checked at runtime. No app is launched."
    }

    @Suppress("DEPRECATION")
    private fun installedLabel(packageName: String): String {
        return try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            "${packageManager.getApplicationLabel(info)} ($packageName)"
        } catch (_: PackageManager.NameNotFoundException) {
            "Not installed / not visible ($packageName)"
        }
    }
}
