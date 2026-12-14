package com.hooker.diagnostics

object SessionLifecycle {
    fun pause(state: SessionState): SessionState {
        require(state == SessionState.RECORDING) { "Only a recording session can be paused." }
        return SessionState.PAUSED
    }
    fun resume(state: SessionState): SessionState {
        require(state == SessionState.PAUSED) { "Only a paused session can be resumed." }
        return SessionState.RECORDING
    }
    fun stop(state: SessionState): SessionState {
        require(state == SessionState.RECORDING || state == SessionState.PAUSED) { "A terminal session is immutable." }
        return SessionState.STOPPED
    }
}

class EventFileBudget(private val maxBytes: Long) {
    var acceptedBytes: Long = 0
        private set
    var droppedRecords: Long = 0
        private set
    init { require(maxBytes >= 0) }
    fun accept(recordBytes: Long): Boolean {
        require(recordBytes >= 0)
        val remaining = maxBytes - acceptedBytes
        if (recordBytes > remaining) {
            droppedRecords++
            return false
        }
        acceptedBytes += recordBytes
        return true
    }
}

data class TextMetrics(val characterCount: Int, val utf8ByteCount: Int)
object TextMeasurement {
    fun measure(value: CharSequence?): TextMetrics {
        val text = value?.toString().orEmpty()
        return TextMetrics(text.length, text.toByteArray(Charsets.UTF_8).size)
    }
}
