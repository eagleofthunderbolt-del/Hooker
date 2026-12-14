package com.hooker.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

object ApplicationCollector {
    private val cache = ConcurrentHashMap<String, JSONObject>()

    @Suppress("DEPRECATION")
    fun collect(context: Context, packageName: String?): JSONObject {
        if (packageName.isNullOrBlank()) return JSONObject()
            .put("classification", "UNKNOWN").put("reason", "Accessibility event did not identify a package.")
        return cache[packageName]?.let { JSONObject(it.toString()) } ?: collectUncached(context, packageName).also {
            cache[packageName] = JSONObject(it.toString())
        }
    }

    @Suppress("DEPRECATION")
    private fun collectUncached(context: Context, packageName: String): JSONObject {
        return try {
            val info = context.packageManager.getPackageInfo(packageName, 0)
            val label = try { info.applicationInfo?.let { context.packageManager.getApplicationLabel(it).toString() } }
                catch (_: Exception) { null }
            JSONObject().put("classification", "OBSERVED")
                .put("packageName", packageName).put("applicationLabel", label ?: JSONObject.NULL)
                .put("versionName", info.versionName ?: JSONObject.NULL)
                .put("versionCode", if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong())
        } catch (error: PackageManager.NameNotFoundException) {
            JSONObject().put("classification", "UNKNOWN").put("packageName", packageName)
                .put("reason", "Package metadata unavailable: ${error.javaClass.simpleName}")
        } catch (error: Exception) {
            JSONObject().put("classification", "ERROR").put("packageName", packageName)
                .put("reason", "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
    }
}
