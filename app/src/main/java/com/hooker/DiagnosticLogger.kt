package com.hooker

import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

/**
 * Small in-memory diagnostic ring buffer. It deliberately stores only explicit log
 * messages supplied by Hooker; it does not inspect or collect accessibility node text.
 */
internal object DiagnosticLogger {
    private const val MAX_ENTRIES = 160
    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private val timestampFormat = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        .withZone(ZoneId.systemDefault())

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
        synchronized(lock) {
            while (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(line)
        }
    }
}
