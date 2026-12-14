package com.hooker.diagnostics

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import org.json.JSONObject

object DeviceCollector {
    @Suppress("DEPRECATION")
    fun collect(context: Context): JSONObject {
        val metrics = DisplayMetrics()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm.defaultDisplay.getRealMetrics(metrics)
        val rotation = wm.defaultDisplay.rotation
        val orientation = when (context.resources.configuration.orientation) {
            android.content.res.Configuration.ORIENTATION_PORTRAIT -> "PORTRAIT"
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> "LANDSCAPE"
            android.content.res.Configuration.ORIENTATION_SQUARE -> "SQUARE"
            else -> "UNKNOWN"
        }
        val rotationName = when (rotation) {
            0 -> "ROTATION_0"
            1 -> "ROTATION_90"
            2 -> "ROTATION_180"
            3 -> "ROTATION_270"
            else -> "UNKNOWN"
        }
        return JSONObject()
            .put("classification", "OBSERVED")
            .put("capturedAtEpochMs", System.currentTimeMillis())
            .put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL)
            .put("device", Build.DEVICE)
            .put("androidRelease", Build.VERSION.RELEASE)
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("displayWidthPx", metrics.widthPixels)
            .put("displayHeightPx", metrics.heightPixels)
            .put("densityDpi", metrics.densityDpi)
            .put("density", metrics.density.toDouble())
            .put("rotation", rotation).put("rotationName", rotationName)
            .put("orientation", orientation)
    }
}
