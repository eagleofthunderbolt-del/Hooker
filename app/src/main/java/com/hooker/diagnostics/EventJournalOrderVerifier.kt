package com.hooker.diagnostics

object EventJournalOrderVerifier {
    private val sequencePattern = Regex("\\\"sequence\\\"\\s*:\\s*(\\d+)")
    private val elapsedPattern = Regex("\\\"capturedAtElapsedRealtimeMs\\\"\\s*:\\s*(\\d+)")
    private val originalTimePattern = Regex("\\\"eventTimeUptimeMs\\\"\\s*:\\s*(\\d+)")

    fun verify(jsonl: String): List<String> {
        val errors = mutableListOf<String>()
        var expectedSequence = 0L
        var previousElapsed = -1L
        jsonl.lineSequence().filter { it.isNotBlank() }.forEachIndexed { index, line ->
            val lineNumber = index + 1
            if (!line.trim().startsWith("{") || !line.trim().endsWith("}")) {
                errors += "Event line $lineNumber is not a complete JSON object."
            }
            val sequence = sequencePattern.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (sequence == null) errors += "Event line $lineNumber has no valid sequence."
            else {
                if (sequence != expectedSequence) errors += "Event line $lineNumber has sequence $sequence; expected $expectedSequence."
                expectedSequence = sequence + 1
            }
            val elapsed = elapsedPattern.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (elapsed == null) errors += "Event line $lineNumber has no capture timestamp."
            else {
                if (elapsed < previousElapsed) errors += "Event line $lineNumber has a non-monotonic capture timestamp."
                previousElapsed = elapsed
            }
            if (originalTimePattern.find(line) == null) errors += "Event line $lineNumber has no original accessibility event timestamp."
        }
        return errors
    }
}
