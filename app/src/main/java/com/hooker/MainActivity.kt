package com.hooker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val preferences by lazy { getSharedPreferences("hooker", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val endpoint = EditText(this).apply {
            hint = "HTTPS endpoint (POST)"
            setSingleLine(true)
            setText(preferences.getString("endpoint", ""))
        }
        val status = TextView(this).apply {
            text = "Skeleton ready. Automatic sending is disabled pending verification."
        }
        val save = Button(this).apply {
            text = "Save endpoint"
            setOnClickListener {
                preferences.edit().putString("endpoint", endpoint.text.toString().trim()).apply()
                status.text = "Endpoint saved."
            }
        }
        val settings = Button(this).apply {
            text = "Open accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            addView(TextView(this@MainActivity).apply { text = "Hooker"; textSize = 24f })
            addView(endpoint, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(save)
            addView(settings)
            addView(status)
        }
        setContentView(layout)
    }
}
