package com.hooker.diagnostics

object EventJournalOrderVerifier {
    private val sequencePattern = Regex("\\\"sequence\\\"\\s*:\\s*(\\d+)")

    fun verify(jsonl: String): List<String> {
        val errors = mutableListOf<String>()
        var expected = 0L
        jsonl.lineSequence().filter { it.isNotBlank() }.forEachIndexed { index, line ->
            val sequence = sequencePattern.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (sequence == null) errors += "Event line ${index + 1} has no valid sequence."
            else {
                if (sequence != expected) errors += "Event line ${index + 1} has sequence $sequence; expected $expected."
                expected = sequence + 1
            }
        }
        return errors
    }
}
