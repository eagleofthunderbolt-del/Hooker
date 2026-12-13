package com.hooker

import android.content.Context
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Bounded diagnostic ring buffer mirrored to app-private storage.
 * Only explicit Hooker messages are persisted; accessibility message contents
 * must never be passed to this logger.
 */
internal object DiagnosticLogger {
    private const val MAX_ENTRIES = 1_000
    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private val diskWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Hooker-Diagnostic-Writer").apply { isDaemon = true }
    }
    @Volatile private var logFile: File? = null
    private val timestampFormat = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        .withZone(ZoneId.systemDefault())

    fun initialize(context: Context) {
        val file = File(context.applicationContext.filesDir, "hooker-diagnostics.log")
        synchronized(lock) {
            if (logFile?.absolutePath == file.absolutePath) return
            logFile = file
            entries.clear()
            if (file.isFile) {
                try {
                    file.readLines(Charsets.UTF_8).takeLast(MAX_ENTRIES).forEach(entries::addLast)
                } catch (error: Exception) {
                    Log.w("HookerDiagnostics", "Could not load persisted diagnostics", error)
                }
            }
        }
    }

    fun i(tag: String, message: String) {
        append("I", tag, message)
        Log.i(tag, message)
    }

    fun w(tag: String, message: String) {
        append("W", tag, message)
        Log.w(tag, message)
    }

    fun e(tag: String, message: String) {
        append("E", tag, message)
        Log.e(tag, message)
    }

    fun snapshot(): String = synchronized(lock) {
        if (entries.isEmpty()) {
            "No diagnostic entries yet."
        } else {
            entries.joinToString(separator = "\n")
        }
    }

    private fun append(level: String, tag: String, message: String) {
        val line = "${timestampFormat.format(Instant.now())} $level/$tag: $message"
        val target: File?
        synchronized(lock) {
            while (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(line)
            target = logFile
        }
        target?.let { file ->
            try {
                diskWriter.execute {
                    try {
                        file.parentFile?.mkdirs()
                        file.appendText(line + "\n", Charsets.UTF_8)
                        val retained = file.readLines(Charsets.UTF_8).takeLast(MAX_ENTRIES)
                        file.writeText(retained.joinToString("\n", postfix = if (retained.isEmpty()) "" else "\n"), Charsets.UTF_8)
                    } catch (error: Exception) {
                        Log.w("HookerDiagnostics", "Could not persist diagnostic entry", error)
                    }
                }
            } catch (error: Exception) {
                Log.w("HookerDiagnostics", "Diagnostic writer unavailable", error)
            }
        }
    }
}
