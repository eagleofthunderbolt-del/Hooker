package com.hooker.diagnostics

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject

object WindowCollector {
    fun collect(service: AccessibilityService): JSONObject {
        val rows = JSONArray()
        val failures = JSONArray()
        try {
            service.windows.forEachIndexed { index, window ->
                var root: android.view.accessibility.AccessibilityNodeInfo? = null
                try {
                    val bounds = Rect()
                    window.getBoundsInScreen(bounds)
                    root = window.root
                    rows.put(JSONObject()
                        .put("index", index).put("windowId", window.id)
                        .put("type", window.type).put("layer", window.layer)
                        .put("active", window.isActive).put("focused", window.isFocused)
                        .put("bounds", JSONObject().put("left", bounds.left).put("top", bounds.top)
                            .put("right", bounds.right).put("bottom", bounds.bottom))
                        .put("rootAvailable", root != null))
                } catch (error: Exception) {
                    failures.put("window[$index]: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                } finally { runCatching { root?.recycle() } }
            }
        } catch (error: Exception) {
            failures.put("windows unavailable: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
        return JSONObject().put("capturedAtEpochMs", System.currentTimeMillis())
            .put("capturedAtElapsedRealtimeMs", android.os.SystemClock.elapsedRealtime())
            .put("windows", rows).put("errors", failures)
            .put("classification", if (failures.length() == 0) "OBSERVED" else "ERROR")
    }
}
