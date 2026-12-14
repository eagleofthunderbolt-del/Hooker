package com.hooker

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.util.Collections

/**
 * Stores the previous uncaught crash without recording exception messages or app content.
 * The previous process handler is always invoked after the best-effort local write.
 */
class CrashDiagnostics(context: Context) {
    private val app = context.applicationContext
    private val crashFile = File(app.filesDir, FILE_NAME)

    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { persist(thread, error) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    fun report(): String = buildString {
        appendLine("Hooker crash diagnostics")
        appendLine("Manufacturer: ${Build.MANUFACTURER}")
        appendLine("Model: ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("App version: ${runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "unknown"}")
        appendLine()
        if (!crashFile.isFile) {
            appendLine("No uncaught crash has been recorded since crash reporting was installed.")
        } else {
            appendLine("Most recent uncaught crash (exception messages and app content are intentionally omitted):")
            append(crashFile.readText(Charsets.UTF_8))
        }
    }

    private fun persist(thread: Thread, error: Throwable) {
        val seen = Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        val report = buildString {
            appendLine("capturedAtEpochMs=${System.currentTimeMillis()}")
            appendLine("thread=${thread.name}")
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < MAX_CAUSE_DEPTH && seen.add(current)) {
                appendLine("cause[$depth]=${current.javaClass.name}")
                current.stackTrace.take(MAX_STACK_FRAMES).forEach { appendLine("  at $it") }
                current = current.cause
                depth++
            }
            if (current != null) appendLine("causeChainTruncated=true")
        }
        val temp = File(app.filesDir, "$FILE_NAME.tmp")
        FileOutputStream(temp).use { stream ->
            stream.write(report.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        if (crashFile.exists() && !crashFile.delete()) error("Could not replace previous crash report")
        check(temp.renameTo(crashFile)) { "Could not persist crash report" }
    }

    private companion object {
        const val FILE_NAME = "last-crash-diagnostics.txt"
        const val MAX_CAUSE_DEPTH = 8
        const val MAX_STACK_FRAMES = 80
    }
}
